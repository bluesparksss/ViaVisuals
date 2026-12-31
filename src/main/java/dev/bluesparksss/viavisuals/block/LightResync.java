package dev.bluesparksss.viavisuals.block;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.LightData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateLight;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class LightResync {

  private static final long DELAY_TICKS = 3L;
  private static final long PAUSE_TICKS = 10L;
  private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

  private record Area(World world, int cx, int cz) {
  }

  private static final class Wanted {
    final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
    int low = Integer.MAX_VALUE;
    int high = Integer.MIN_VALUE;
  }

  private final JavaPlugin plugin;
  private final Map<UUID, Map<Long, Map<Long, Integer>>> emitters = new ConcurrentHashMap<>();
  private final Map<UUID, Map<Long, Map<Long, Integer>>> beside = new ConcurrentHashMap<>();
  private final Map<Area, Wanted> pending = new ConcurrentHashMap<>();
  private final Map<Area, Long> sent = new ConcurrentHashMap<>();

  public LightResync(JavaPlugin plugin) {
    this.plugin = plugin;
  }

  public void seen(UUID viewer, int x, int y, int z, int level, boolean bulk) {
    long chunk = chunkKey(x >> 4, z >> 4);
    long pos = pack(x, y, z);
    if (level > 0) {
      Integer old = emitters.computeIfAbsent(viewer, k -> new ConcurrentHashMap<>())
          .computeIfAbsent(chunk, k -> new ConcurrentHashMap<>()).put(pos, level);
      if (!bulk && (old == null || old != level)) {
        request(viewer, x, y, z, Math.max(level, old == null ? 0 : old));
      }
      return;
    }
    if (bulk) {
      return;
    }
    Map<Long, Map<Long, Integer>> mine = emitters.get(viewer);
    Map<Long, Integer> inChunk = mine == null ? null : mine.get(chunk);
    Integer gone = inChunk == null ? null : inChunk.remove(pos);
    if (gone != null) {
      request(viewer, x, y, z, gone);
    }
  }

  /**
   * Clients before 1.20 calculate the light of all neighbours of a changed block again, with the carrier of a lamp,
   * which is dark. Blocks sent again without a change must not count.
   */
  public void changed(UUID viewer, int x, int y, int z, int state) {
    int level = besideLamp(viewer, x, y, z);
    if (level == 0) {
      return;
    }
    Integer old = beside.computeIfAbsent(viewer, k -> new ConcurrentHashMap<>())
        .computeIfAbsent(chunkKey(x >> 4, z >> 4), k -> new ConcurrentHashMap<>()).put(pack(x, y, z), state);
    if (old == null || old != state) {
      request(viewer, x, y, z, level);
    }
  }

  /** The client changed this block by itself, also when the server refuses it. */
  public void predicted(UUID viewer, int x, int y, int z) {
    int level = besideLamp(viewer, x, y, z);
    if (level > 0) {
      request(viewer, x, y, z, level);
    }
  }

  private int besideLamp(UUID viewer, int x, int y, int z) {
    Map<Long, Map<Long, Integer>> lamps = emitters.get(viewer);
    if (lamps == null) {
      return 0;
    }
    int level = 0;
    for (int[] side : SIDES) {
      Map<Long, Integer> inChunk = lamps.get(chunkKey(x + side[0] >> 4, z + side[2] >> 4));
      Integer lamp = inChunk == null ? null : inChunk.get(pack(x + side[0], y + side[1], z + side[2]));
      level = Math.max(level, lamp == null ? 0 : lamp);
    }
    return level;
  }

  public void unload(UUID viewer, int cx, int cz) {
    for (Map<UUID, Map<Long, Map<Long, Integer>>> all : List.of(emitters, beside)) {
      Map<Long, Map<Long, Integer>> mine = all.get(viewer);
      if (mine != null) {
        mine.remove(chunkKey(cx, cz));
      }
    }
  }

  public void forget(UUID viewer) {
    emitters.remove(viewer);
    beside.remove(viewer);
  }

  private void request(UUID viewer, int x, int y, int z, int level) {
    Player player = Bukkit.getPlayer(viewer);
    if (player == null) {
      return;
    }
    World world = player.getWorld();
    int reach = Math.min(15, level);
    for (int cx = x - reach >> 4; cx <= x + reach >> 4; cx++) {
      for (int cz = z - reach >> 4; cz <= z + reach >> 4; cz++) {
        Area area = new Area(world, cx, cz);
        pending.compute(area, (key, old) -> {
          Wanted want = old;
          if (want == null) {
            want = new Wanted();
            long wait = sent.getOrDefault(key, ticks() - PAUSE_TICKS) + PAUSE_TICKS - ticks();
            Bukkit.getScheduler().runTaskLater(plugin, () -> capture(key), Math.max(DELAY_TICKS, wait));
          }
          want.viewers.add(viewer);
          want.low = Math.min(want.low, y - reach);
          want.high = Math.max(want.high, y + reach);
          return want;
        });
      }
    }
  }

  private void capture(Area area) {
    Wanted want = pending.remove(area);
    long now = ticks();
    sent.values().removeIf(at -> now - at > PAUSE_TICKS);
    World world = area.world();
    if (want == null || !world.isChunkLoaded(area.cx(), area.cz())) {
      return;
    }
    sent.put(area, now);
    ChunkSnapshot snap = world.getChunkAt(area.cx(), area.cz()).getChunkSnapshot(false, false, false);
    int bottom = world.getMinHeight() >> 4;
    int low = Math.max(bottom, want.low >> 4);
    int high = Math.min((world.getMaxHeight() >> 4) - 1, want.high >> 4);
    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> send(world, want.viewers, snap, bottom, low, high));
  }

  private static void send(World world, Set<UUID> viewers, ChunkSnapshot snap, int bottom, int low, int high) {
    BitSet lit = new BitSet();
    BitSet dark = new BitSet();
    List<byte[]> arrays = new ArrayList<>();
    for (int sec = low; sec <= high; sec++) {
      byte[] nibbles = new byte[2048];
      boolean any = false;
      for (int i = 0; i < 4096; i++) {
        int level = snap.getBlockEmittedLight(i & 15, (sec << 4) + (i >> 8), i >> 4 & 15);
        if (level > 0) {
          nibbles[i >> 1] |= (byte) (level << ((i & 1) << 2));
          any = true;
        }
      }
      (any ? lit : dark).set(sec - bottom + 1);
      if (any) {
        arrays.add(nibbles);
      }
    }
    for (UUID id : viewers) {
      Player player = Bukkit.getPlayer(id);
      User user = player == null || player.getWorld() != world ? null : PacketEvents.getAPI().getPlayerManager().getUser(player);
      if (user != null) {
        ProxyEntities.sendOne(user, new WrapperPlayServerUpdateLight(snap.getX(), snap.getZ(), data(lit, dark, arrays)));
      }
    }
  }

  private static LightData data(BitSet lit, BitSet dark, List<byte[]> arrays) {
    LightData data = new LightData();
    data.setTrustEdges(true);
    data.setSkyLightMask(new BitSet());
    data.setEmptySkyLightMask(new BitSet());
    data.setSkyLightArray(new byte[0][]);
    data.setSkyLightCount(0);
    data.setBlockLightMask((BitSet) lit.clone());
    data.setEmptyBlockLightMask((BitSet) dark.clone());
    data.setBlockLightArray(arrays.toArray(new byte[0][]));
    data.setBlockLightCount(arrays.size());
    return data;
  }

  private static long ticks() {
    return System.nanoTime() / 50_000_000L;
  }

  private static long chunkKey(int cx, int cz) {
    return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
  }

  private static long pack(int x, int y, int z) {
    return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
  }
}
