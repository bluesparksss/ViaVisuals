package dev.bluesparksss.viavisuals.block;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import dev.bluesparksss.viavisuals.version.VersionManager;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

public final class BlockDisplays {

  private static final float COVER_SCALE = 1.0f;
  private static final double PARITY_SHIFT = 0.001;
  private static final double MAX_SIDE_SHIFT = 0.125;
  private static final int CULL_INTERVAL = 10;
  private static final double HYSTERESIS = 8.0;
  private static final int MAX_SPAWNS_PER_PASS = 400;
  private static final int MAX_GRIDS_PER_PASS = 2;
  private static final int CHECKS_PER_PASS = 1200;
  private static final long WORKER_IDLE_SECONDS = 10;
  private static final double STRANGE_RANGE = 16;

  private record Shown(int entityId, int cmd, float yaw) {
  }

  private static final class Known {
    private final int x;
    private final int y;
    private final int z;
    private final BlockCatalog.Mapping map;
    private int hidden;

    private Known(int x, int y, int z, BlockCatalog.Mapping map) {
      this.x = x;
      this.y = y;
      this.z = z;
      this.map = map;
    }

    int x() {
      return x;
    }

    int y() {
      return y;
    }

    int z() {
      return z;
    }

    BlockCatalog.Mapping map() {
      return map;
    }
  }

  /** Guarded by its own monitor, except where a field says otherwise. */
  static final class View {
    final Map<Long, Known> known = new HashMap<>();
    final Map<Long, Shown> shown = new HashMap<>();
    final Map<Long, Set<Long>> byChunk = new HashMap<>();
    final Set<Long> resent = new HashSet<>();
    final Set<Long> shifted = new HashSet<>();
    double px = Double.NaN;
    double py;
    double pz;
    volatile boolean winOn;
    volatile int winLo;
    // in the order of the changes to shown; only write() sends them, so a destroy never overtakes its spawn
    List<PacketWrapper<?>> out = new ArrayList<>();
    User user;
    boolean dead;
    // network thread of the viewer
    boolean writing;
    volatile int wait;
    // main thread
    int cursor;
    CullPass pass;

    View(int wait) {
      this.wait = wait;
    }
  }

  private final Map<UUID, View> views = new ConcurrentHashMap<>();
  private final AtomicInteger made = new AtomicInteger();
  private final Map<Long, ItemStack> items = new ConcurrentHashMap<>();
  private final ConcurrentLinkedQueue<CullPass> finished = new ConcurrentLinkedQueue<>();
  private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, WORKER_IDLE_SECONDS, TimeUnit.SECONDS,
      new LinkedBlockingQueue<>(), job -> {
        Thread thread = new Thread(job, "ViaVisuals culling");
        thread.setDaemon(true);
        return thread;
      });
  private JavaPlugin plugin;
  private volatile double range = 48;
  private volatile DisplayOcclusion occlusion;
  private volatile boolean occlude = true;
  private volatile ShelfDisplays shelves;

  public BlockDisplays() {
    worker.allowCoreThreadTimeOut(true);
  }

  public void setRange(double blocks) {
    this.range = blocks;
  }

  public void setWindow(UUID viewer, boolean on, int lo) {
    if (!on) {
      View view = views.get(viewer);
      if (view != null) {
        view.winOn = false;
      }
      return;
    }
    View view = viewOf(viewer);
    synchronized (view) {
      if (!view.winOn || view.winLo != lo) {
        view.shifted.addAll(view.byChunk.keySet());
      }
      view.winLo = lo;
      view.winOn = true;
    }
  }

  public void setOcclusion(DisplayOcclusion occlusion, boolean enabled) {
    this.occlusion = occlusion;
    this.occlude = enabled;
  }

  public void setShelves(ShelfDisplays shelves) {
    this.shelves = shelves;
  }

  public DisplayOcclusion occlusion() {
    return occlusion;
  }

  public void start(JavaPlugin plugin) {
    this.plugin = plugin;
    Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
  }

  private View viewOf(UUID viewer) {
    View view = views.get(viewer);
    return view != null ? view : views.computeIfAbsent(viewer, k ->
        new View(1 + Math.floorMod(made.getAndIncrement(), CULL_INTERVAL)));
  }

  /** Sends what the last changes of this viewer need; null when that is nothing. Run it on the network thread. */
  public Runnable queued(User user) {
    View view = views.get(user.getUUID());
    if (view == null) {
      return null;
    }
    synchronized (view) {
      return view.out.isEmpty() ? null : () -> write(user, view);
    }
  }

  private static void send(User user, View view) {
    if (user != null && ChannelHelper.isOpen(user.getChannel())) {
      ChannelHelper.runInEventLoop(user.getChannel(), () -> write(user, view));
    }
  }

  private static void write(User user, View view) {
    if (view.writing || !ChannelHelper.isOpen(user.getChannel())) {
      return;
    }
    view.writing = true;
    try {
      List<PacketWrapper<?>> batch = take(view);
      if (batch.isEmpty()) {
        return;
      }
      for (; !batch.isEmpty(); batch = take(view)) {
        ProxyEntities.write(user, batch);
      }
      user.flushPackets();
    } finally {
      view.writing = false;
    }
  }

  private static List<PacketWrapper<?>> take(View view) {
    synchronized (view) {
      List<PacketWrapper<?>> batch = view.out;
      if (batch.isEmpty()) {
        return List.of();
      }
      view.out = new ArrayList<>();
      if (view.dead) {
        batch.removeIf(pkt -> !(pkt instanceof WrapperPlayServerDestroyEntities));
      }
      return batch;
    }
  }

  public void show(User user, ProtocolVersion client, int x, int y, int z, BlockCatalog.Mapping map, boolean bulk) {
    View view = viewOf(user.getUUID());
    long key = pack(x, y, z);
    if (shelves != null && ShelfDisplays.isShelf(map.blockId())) {
      shelves.track(user, x, y, z);
    }
    synchronized (view) {
      if (view.dead) {
        return;
      }
      view.user = user;
      view.known.put(key, new Known(x, y, z, map));
      view.byChunk.computeIfAbsent(chunkKey(x >> 4, z >> 4), k -> new HashSet<>()).add(key);
      Shown cur = view.shown.get(key);
      if (cur != null && cur.yaw() != map.yaw()) {
        view.shown.remove(key);
        view.out.add(ProxyEntities.destroy(cur.entityId()));
        spawn(view, client, key, x, y, z, map);
        return;
      }
      if (cur != null) {
        if (cur.cmd() != map.displayCmd()) {
          view.out.add(ProxyEntities.setItem(cur.entityId(), client, displayItem(map)));
          view.shown.put(key, new Shown(cur.entityId(), map.displayCmd(), map.yaw()));
        }
        return;
      }
      if (bulk && occlude && occlusion != null) {
        return;
      }
      if (inRange(view, x, y, z, map, 0)) {
        spawn(view, client, key, x, y, z, map);
      }
    }
  }

  public void remove(User user, int x, int y, int z) {
    if (shelves != null) {
      shelves.untrack(user, x, y, z);
    }
    View view = views.get(user.getUUID());
    if (view == null) {
      return;
    }
    long key = pack(x, y, z);
    synchronized (view) {
      if (view.known.remove(key) != null) {
        Set<Long> chunk = view.byChunk.get(chunkKey(x >> 4, z >> 4));
        if (chunk != null) {
          chunk.remove(key);
        }
      }
      Shown cur = view.shown.remove(key);
      if (cur != null) {
        view.out.add(ProxyEntities.destroy(cur.entityId()));
      }
    }
  }

  /** Displays stay in place while their chunk is sent again; endChunk removes those whose block is gone. */
  public void beginChunk(User user, int cx, int cz) {
    View view = views.get(user.getUUID());
    if (view == null) {
      return;
    }
    long chunk = chunkKey(cx, cz);
    boolean moved;
    synchronized (view) {
      moved = view.shifted.remove(chunk);
      view.resent.clear();
      Set<Long> keys = moved ? null : view.byChunk.remove(chunk);
      if (keys != null) {
        for (long key : keys) {
          view.known.remove(key);
          view.resent.add(key);
        }
      }
    }
    if (moved) {
      clearChunk(user, cx, cz);
    }
  }

  public void endChunk(User user, int cx, int cz) {
    View view = views.get(user.getUUID());
    if (view == null) {
      return;
    }
    Set<Long> keep;
    synchronized (view) {
      keep = new HashSet<>(view.byChunk.getOrDefault(chunkKey(cx, cz), Set.of()));
      List<Integer> ids = new ArrayList<>();
      for (long key : view.resent) {
        Shown cur = view.known.containsKey(key) ? null : view.shown.remove(key);
        if (cur != null) {
          ids.add(cur.entityId());
        }
      }
      view.resent.clear();
      destroy(view, ids);
      if (!keep.isEmpty() && Math.abs(cx * 16 + 8 - view.px) < 40 && Math.abs(cz * 16 + 8 - view.pz) < 40) {
        view.wait = 1;
      }
    }
    if (shelves != null) {
      shelves.keepInChunk(user, cx, cz, keep);
    }
  }

  public void clearChunk(User user, int cx, int cz) {
    if (shelves != null) {
      shelves.clearChunk(user, cx, cz);
    }
    View view = views.get(user.getUUID());
    if (view == null) {
      return;
    }
    synchronized (view) {
      Set<Long> keys = view.byChunk.remove(chunkKey(cx, cz));
      if (keys != null) {
        List<Integer> ids = new ArrayList<>();
        for (long key : keys) {
          view.known.remove(key);
          Shown cur = view.shown.remove(key);
          if (cur != null) {
            ids.add(cur.entityId());
          }
        }
        destroy(view, ids);
      }
    }
  }

  private static void destroy(View view, Collection<Integer> ids) {
    if (!ids.isEmpty()) {
      view.out.add(ProxyEntities.destroy(ids.stream().mapToInt(Integer::intValue).toArray()));
    }
  }

  public void forget(UUID viewer) {
    if (shelves != null) {
      shelves.forget(viewer);
    }
    retire(viewer);
  }

  public void destroyAll(User user) {
    if (shelves != null) {
      shelves.destroyAll(user);
    }
    retire(user.getUUID());
  }

  private void retire(UUID viewer) {
    if (occlusion != null) {
      occlusion.forgetViewer(viewer);
    }
    View view = views.remove(viewer);
    if (view == null) {
      return;
    }
    User user;
    synchronized (view) {
      view.dead = true;
      destroy(view, view.shown.values().stream().map(Shown::entityId).toList());
      view.shown.clear();
      user = view.user;
    }
    send(user, view);
  }

  public Map<Integer, Integer> shownByCmd(UUID viewer) {
    Map<Integer, Integer> out = new HashMap<>();
    View view = views.get(viewer);
    if (view != null) {
      synchronized (view) {
        for (Shown shown : view.shown.values()) {
          out.merge(shown.cmd(), 1, Integer::sum);
        }
      }
    }
    return out;
  }

  public int[] sampleOf(UUID viewer, int cmd) {
    View view = views.get(viewer);
    if (view == null) {
      return null;
    }
    synchronized (view) {
      for (Map.Entry<Long, Shown> ent : view.shown.entrySet()) {
        if (ent.getValue().cmd() == cmd) {
          long key = ent.getKey();
          return new int[] {keyX(key), keyY(key), keyZ(key)};
        }
      }
    }
    return null;
  }

  public int knownCount(UUID viewer) {
    View view = views.get(viewer);
    if (view == null) {
      return 0;
    }
    synchronized (view) {
      return view.known.size();
    }
  }

  private void spawn(View view, ProtocolVersion client, long key, int x, int y, int z, BlockCatalog.Mapping map) {
    int id = ProxyEntities.nextId();
    view.shown.put(key, new Shown(id, map.displayCmd(), map.yaw()));
    view.out.addAll(ProxyEntities.spawn(id, client, centre(x, y, z, map.shifted()), map.yaw(), displayItem(map),
        COVER_SCALE, new Vector3f(0f, 0f, 0f), 0, true));
  }

  private static Vector3d centre(int x, int y, int z, boolean shifted) {
    // neighbours overlap a little: half of them stand a hair further, so their faces never share a plane
    double hair = (x + y + z & 1) == 0 ? 0 : PARITY_SHIFT;
    double dx = 0;
    double dz = 0;
    if (shifted) {
      // BlockState.getOffset, Mth.getSeed
      long seed = x * 3129871 ^ z * 116129781L;
      seed = seed * seed * 42317861L + seed * 11L >> 16;
      dx = sideShift(seed);
      dz = sideShift(seed >> 8);
    }
    return new Vector3d(x + 0.5 + hair + dx, y + 0.5 + hair, z + 0.5 + hair + dz);
  }

  private static double sideShift(long bits) {
    return Math.max(-MAX_SIDE_SHIFT, Math.min(MAX_SIDE_SHIFT, ((bits & 15L) / 15.0F - 0.5) * 0.5));
  }

  private boolean inRange(View view, int x, int y, int z, BlockCatalog.Mapping map, double extra) {
    if (view.winOn && (y < view.winLo || y > view.winLo + 255)) {
      return false;
    }
    double limit = range;
    if (limit <= 0 || !map.cullable() || Double.isNaN(view.px)) {
      return true;
    }
    limit += extra;
    double dx = x + 0.5 - view.px;
    double dy = y + 0.5 - view.py;
    double dz = z + 0.5 - view.pz;
    return dx * dx + dy * dy + dz * dz <= limit * limit;
  }

  private void tick() {
    for (CullPass done = finished.poll(); done != null; done = finished.poll()) {
      apply(done);
    }
    for (Map.Entry<UUID, View> ent : views.entrySet()) {
      View view = ent.getValue();
      if (view.wait > 1) {
        view.wait--;
        continue;
      }
      if (view.pass != null) {
        continue;
      }
      view.wait = CULL_INTERVAL;
      Player player = Bukkit.getPlayer(ent.getKey());
      if (player == null) {
        retire(ent.getKey());
      } else {
        cull(player, view);
      }
    }
  }

  private void cull(Player player, View view) {
    DisplayOcclusion occ = occlude ? occlusion : null;
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    if (user == null || proto.isEmpty()) {
      return;
    }
    Location loc = player.getLocation();
    Location eye = player.getEyeLocation();
    World world = player.getWorld();
    CullPass pass;
    boolean waiting;
    synchronized (view) {
      view.px = loc.getX();
      view.py = loc.getY();
      view.pz = loc.getZ();
      if (view.dead || range <= 0 && !view.winOn && occ == null) {
        return;
      }
      pass = new CullPass(view, world.getUID(), eye.getX(), eye.getY(), eye.getZ());
      List<Long> chunks = nearChunks(view, loc);
      if (occ != null) {
        claimGrids(occ, world, player.getUniqueId(), chunks, pass);
      }
      List<Long> drop = new ArrayList<>();
      for (Long key : view.shown.keySet()) {
        Known kn = view.known.get(key);
        if (kn == null) {
          continue;
        }
        if (!inRange(view, kn.x(), kn.y(), kn.z(), kn.map(), HYSTERESIS)) {
          drop.add(key);
        } else if (occ != null && pass.shown.size < CHECKS_PER_PASS / 2) {
          pass.shownExposed.set(pass.shown.size, strange(view, kn));
          pass.shown.add(key);
        }
      }
      hide(view, drop);
      collectWanted(view, chunks, pass, occ == null ? MAX_SPAWNS_PER_PASS : CHECKS_PER_PASS - pass.shown.size);
      if (occ == null) {
        for (int i = 0; i < pass.wanted.size; i++) {
          long key = pass.wanted.get(i);
          show(view, proto.get(), key, view.known.get(key));
        }
      }
      if (occ == null || pass.idle()) {
        view.cursor = pass.cursor;
      } else {
        view.pass = pass;
      }
      waiting = !view.out.isEmpty();
    }
    if (waiting) {
      send(user, view);
    }
    if (view.pass != null) {
      capture(occ, world, pass);
      worker.execute(() -> run(occ, pass));
    }
  }

  private static void claimGrids(DisplayOcclusion occ, World world, UUID viewer, List<Long> chunks, CullPass pass) {
    for (long ck : chunks) {
      int cx = (int) (ck >> 32);
      int cz = (int) ck;
      if (occ.join(world, viewer, cx, cz) || pass.builds.size() >= MAX_GRIDS_PER_PASS) {
        continue;
      }
      DisplayOcclusion.Build build = occ.claim(world, viewer, cx, cz);
      if (build != null) {
        pass.builds.add(build);
      }
    }
  }

  private void collectWanted(View view, List<Long> chunks, CullPass pass, int limit) {
    int n = chunks.size();
    int start = n == 0 ? 0 : Math.floorMod(view.cursor, n);
    int visited = 0;
    for (; visited < n && pass.wanted.size < limit; visited++) {
      Set<Long> keys = view.byChunk.get(chunks.get((start + visited) % n));
      if (keys == null) {
        continue;
      }
      for (long key : keys) {
        if (pass.wanted.size >= limit) {
          break;
        }
        Known val = view.known.get(key);
        if (val != null && !view.shown.containsKey(key) && inRange(view, val.x(), val.y(), val.z(), val.map(), 0)) {
          pass.wantedExposed.set(pass.wanted.size, strange(view, val));
          pass.want(key, start + visited + 1);
        }
      }
    }
    pass.cursor = start + visited;
  }

  private static void capture(DisplayOcclusion occ, World world, CullPass pass) {
    for (Iterator<DisplayOcclusion.Build> it = pass.builds.iterator(); it.hasNext(); ) {
      DisplayOcclusion.Build build = it.next();
      try {
        build.capture(world);
      } catch (RuntimeException ex) {
        occ.drop(build);
        it.remove();
      }
    }
  }

  private void run(DisplayOcclusion occ, CullPass pass) {
    try {
      pass.run(occ, MAX_SPAWNS_PER_PASS);
    } catch (Throwable ex) {
      pass.failure = ex;
      pass.builds.forEach(occ::drop);
    }
    finished.add(pass);
  }

  private void apply(CullPass pass) {
    View view = pass.view;
    view.pass = null;
    if (pass.failure != null) {
      plugin.getLogger().log(Level.WARNING, "Display culling failed", pass.failure);
      return;
    }
    User user;
    synchronized (view) {
      user = view.user;
    }
    Player player = user == null || !occlude ? null : Bukkit.getPlayer(user.getUUID());
    if (player == null || !player.getWorld().getUID().equals(pass.world)) {
      return;
    }
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    boolean waiting;
    synchronized (view) {
      if (view.dead || proto.isEmpty() || view.winOn != pass.winOn || view.winLo != pass.winLo) {
        return;
      }
      List<Long> drop = new ArrayList<>();
      for (int i = 0; i < pass.shown.size; i++) {
        long key = pass.shown.get(i);
        Known kn = view.known.get(key);
        if (kn == null || !view.shown.containsKey(key)) {
          continue;
        }
        if (pass.shownSeen.get(i)) {
          kn.hidden = 0;
        } else if (++kn.hidden >= 2) {
          drop.add(key);
        }
      }
      hide(view, drop);
      for (int i = 0; i < pass.tested; i++) {
        long key = pass.wanted.get(i);
        Known val = view.known.get(key);
        if (val == null || view.shown.containsKey(key)) {
          continue;
        }
        if (!pass.wantedSeen.get(i)) {
          val.hidden = 2;
        } else if (inRange(view, val.x(), val.y(), val.z(), val.map(), 0)) {
          show(view, proto.get(), key, val);
        }
      }
      view.cursor = pass.cursor;
      waiting = !view.out.isEmpty();
    }
    if (waiting) {
      send(user, view);
    }
  }

  /** Without its display this block shows a wrong block instead of nothing. */
  private static boolean strange(View view, Known val) {
    double dx = val.x() + 0.5 - view.px;
    double dy = val.y() + 0.5 - view.py;
    double dz = val.z() + 0.5 - view.pz;
    return !val.map().cullable() && dx * dx + dy * dy + dz * dz < STRANGE_RANGE * STRANGE_RANGE;
  }

  private static void hide(View view, List<Long> keys) {
    destroy(view, keys.stream().map(key -> view.shown.remove(key).entityId()).toList());
  }

  private void show(View view, ProtocolVersion client, long key, Known val) {
    val.hidden = 0;
    spawn(view, client, key, val.x(), val.y(), val.z(), val.map());
  }

  private List<Long> nearChunks(View view, Location loc) {
    List<Long> chunks = new ArrayList<>();
    double reach = range > 0 ? range + HYSTERESIS + 16 : Double.MAX_VALUE;
    double reachSq = reach * reach;
    for (Long ck : view.byChunk.keySet()) {
      double dx = ((int) (ck >> 32) << 4) + 8 - loc.getX();
      double dz = ((int) ck.longValue() << 4) + 8 - loc.getZ();
      if (dx * dx + dz * dz <= reachSq) {
        chunks.add(ck);
      }
    }
    chunks.sort((a, b) -> Double.compare(chunkDistSq(a, loc), chunkDistSq(b, loc)));
    return chunks;
  }

  private static double chunkDistSq(long ck, Location loc) {
    double dx = ((int) (ck >> 32) << 4) + 8 - loc.getX();
    double dz = ((int) ck << 4) + 8 - loc.getZ();
    return dx * dx + dz * dz;
  }

  public int notShown(UUID viewer) {
    View view = views.get(viewer);
    if (view == null) {
      return 0;
    }
    synchronized (view) {
      return view.known.size() - view.shown.size();
    }
  }

  public int hiddenCount(UUID viewer) {
    View view = views.get(viewer);
    if (view == null) {
      return 0;
    }
    synchronized (view) {
      int count = 0;
      for (Map.Entry<Long, Known> ent : view.known.entrySet()) {
        if (ent.getValue().hidden >= 2 && !view.shown.containsKey(ent.getKey())) {
          count++;
        }
      }
      return count;
    }
  }

  private ItemStack displayItem(BlockCatalog.Mapping map) {
    long key = (long) map.displayProxy().ordinal() << 32 | map.displayCmd();
    ItemStack item = items.get(key);
    return item != null ? item : items.computeIfAbsent(key, k -> makeItem(map.displayProxy(), map.displayCmd()));
  }

  private static ItemStack makeItem(Material proxy, int cmd) {
    org.bukkit.inventory.ItemStack stack = new org.bukkit.inventory.ItemStack(proxy);
    ItemMeta meta = stack.getItemMeta();
    meta.setCustomModelData(cmd);
    stack.setItemMeta(meta);
    return SpigotConversionUtil.fromBukkitItemStack(stack);
  }

  private static long chunkKey(int cx, int cz) {
    return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
  }

  static int keyX(long key) {
    return (int) (key >> 38);
  }

  static int keyY(long key) {
    return (int) (key << 52 >> 52);
  }

  static int keyZ(long key) {
    return (int) (key << 26 >> 38);
  }

  static long pack(int x, int y, int z) {
    return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
  }
}
