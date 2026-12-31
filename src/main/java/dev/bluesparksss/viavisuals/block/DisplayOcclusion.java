package dev.bluesparksss.viavisuals.block;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

public final class DisplayOcclusion {

  record Area(int min, int max, Map<Long, Grid> grids) {

    AtomicLongArray bits(long key) {
      Grid grid = grids.get(key);
      return grid == null ? null : grid.bits;
    }
  }

  /** Lives as long as one of its viewers has the chunk, because only their packets keep it up to date. */
  static final class Grid {
    private final Set<UUID> viewers = new HashSet<>();
    private final List<Integer> late = new ArrayList<>();
    private volatile AtomicLongArray bits;
  }

  /** A grid that still needs its blocks: capture on the main thread, fill on any thread. */
  static final class Build {
    private final Area area;
    private final Grid grid;
    private final int cx;
    private final int cz;
    private ChunkSnapshot snap;

    private Build(Area area, Grid grid, int cx, int cz) {
      this.area = area;
      this.grid = grid;
      this.cx = cx;
      this.cz = cz;
    }

    void capture(World world) {
      snap = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
    }
  }

  private final ClientVersion version;
  private final Map<UUID, Area> areas = new ConcurrentHashMap<>();
  private volatile byte[] stateOpacity = new byte[32768];
  private final byte[] matOpacity = new byte[Material.values().length];

  public DisplayOcclusion(ClientVersion version) {
    this.version = version;
  }

  boolean join(World world, UUID viewer, int cx, int cz) {
    Area area = areas.get(world.getUID());
    return area != null && area.grids().computeIfPresent(chunkKey(cx, cz), (key, grid) -> {
      grid.viewers.add(viewer);
      return grid;
    }) != null;
  }

  Build claim(World world, UUID viewer, int cx, int cz) {
    if (!world.isChunkLoaded(cx, cz)) {
      return null;
    }
    Area area = areas.compute(world.getUID(), (id, old) ->
        old != null && old.min() == world.getMinHeight() && old.max() == world.getMaxHeight() ? old
            : new Area(world.getMinHeight(), world.getMaxHeight(), new ConcurrentHashMap<>()));
    Grid grid = new Grid();
    grid.viewers.add(viewer);
    area.grids().put(chunkKey(cx, cz), grid);
    return new Build(area, grid, cx, cz);
  }

  void drop(Build build) {
    build.area.grids().remove(chunkKey(build.cx, build.cz), build.grid);
  }

  void fill(Build build) {
    Area area = build.area;
    Grid grid = build.grid;
    if (area.grids().get(chunkKey(build.cx, build.cz)) != grid) {
      return;
    }
    int height = area.max() - area.min();
    long[] words = new long[(height * 256 + 63) / 64];
    for (int y = 0; y < height; y++) {
      for (int z = 0; z < 16; z++) {
        for (int x = 0; x < 16; x++) {
          if (opaqueMaterial(build.snap.getBlockType(x, y + area.min(), z))) {
            int idx = index(x, y, z);
            words[idx >> 6] |= 1L << (idx & 63);
          }
        }
      }
    }
    AtomicLongArray bits = new AtomicLongArray(words);
    synchronized (grid) {
      for (int change : grid.late) {
        put(bits, change >> 1, (change & 1) != 0);
      }
      grid.late.clear();
      grid.bits = bits;
    }
  }

  public void onBlock(World world, int x, int y, int z, int serverState) {
    Area area = areas.get(world.getUID());
    if (area == null || y < area.min() || y >= area.max()) {
      return;
    }
    Grid grid = area.grids().get(chunkKey(x >> 4, z >> 4));
    if (grid == null) {
      return;
    }
    int idx = index(x, y - area.min(), z);
    boolean opaque = opaqueState(serverState);
    AtomicLongArray bits = grid.bits;
    if (bits == null) {
      synchronized (grid) {
        bits = grid.bits;
        if (bits == null) {
          grid.late.add(idx << 1 | (opaque ? 1 : 0));
          return;
        }
      }
    }
    put(bits, idx, opaque);
  }

  private static void put(AtomicLongArray bits, int idx, boolean opaque) {
    long mask = 1L << (idx & 63);
    if (opaque) {
      bits.getAndUpdate(idx >> 6, old -> old | mask);
    } else {
      bits.getAndUpdate(idx >> 6, old -> old & ~mask);
    }
  }

  /** A chunk that arrives again at somebody who has it can hold changes that were never sent as block changes. */
  public void resent(World world, UUID viewer, int cx, int cz) {
    Area area = areas.get(world.getUID());
    if (area != null) {
      area.grids().computeIfPresent(chunkKey(cx, cz), (key, grid) -> grid.viewers.contains(viewer) ? null : grid);
    }
  }

  public void unloadChunk(World world, UUID viewer, int cx, int cz) {
    Area area = areas.get(world.getUID());
    if (area != null) {
      area.grids().computeIfPresent(chunkKey(cx, cz), (key, grid) -> without(grid, viewer));
    }
  }

  public void forgetViewer(UUID viewer) {
    for (Area area : areas.values()) {
      for (Long key : area.grids().keySet()) {
        area.grids().computeIfPresent(key, (k, grid) -> without(grid, viewer));
      }
    }
  }

  private static Grid without(Grid grid, UUID viewer) {
    grid.viewers.remove(viewer);
    return grid.viewers.isEmpty() ? null : grid;
  }

  public void forgetWorld(UUID world) {
    areas.remove(world);
  }

  private static boolean hidesDisplays(Material mat) {
    return mat.isOccluding() && mat != Material.BARRIER;
  }

  private boolean opaqueMaterial(Material mat) {
    int id = mat.ordinal();
    if (matOpacity[id] == 0) {
      matOpacity[id] = (byte) (hidesDisplays(mat) ? 2 : 1);
    }
    return matOpacity[id] == 2;
  }

  private boolean opaqueState(int id) {
    byte[] table = stateOpacity;
    if (id < 0) {
      return false;
    }
    if (id >= table.length) {
      table = java.util.Arrays.copyOf(table, Math.max(id + 1, table.length * 2));
      stateOpacity = table;
    }
    byte val = table[id];
    if (val == 0) {
      boolean opaque = false;
      try {
        Material mat = SpigotConversionUtil.toBukkitBlockData(WrappedBlockState.getByGlobalId(version, id, false))
            .getMaterial();
        opaque = hidesDisplays(mat);
      } catch (RuntimeException ex) {
        opaque = false;
      }
      val = (byte) (opaque ? 2 : 1);
      table[id] = val;
    }
    return val == 2;
  }

  public boolean isOpaque(UUID world, int x, int y, int z) {
    Area area = areas.get(world);
    AtomicLongArray bits = area == null || y < area.min() || y >= area.max() ? null : area.bits(chunkKey(x >> 4, z >> 4));
    if (bits == null) {
      return false;
    }
    int idx = index(x, y - area.min(), z);
    return (bits.get(idx >> 6) & (1L << (idx & 63))) != 0;
  }

  EyeRays rays(UUID world, double ex, double ey, double ez) {
    return new EyeRays(areas.getOrDefault(world, new Area(0, 0, Map.of())), ex, ey, ez);
  }

  public boolean visible(UUID world, double ex, double ey, double ez, int x, int y, int z) {
    return rays(world, ex, ey, ez).visible(x, y, z, false);
  }

  static int index(int x, int up, int z) {
    return up << 8 | (z & 15) << 4 | x & 15;
  }

  static long chunkKey(int cx, int cz) {
    return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
  }
}
