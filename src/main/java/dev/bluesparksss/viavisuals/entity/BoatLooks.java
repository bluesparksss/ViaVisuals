package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;

import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.display.ProxyEntities;

import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.netty.channel.Channel;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boats the client does not know. It gets a real jungle boat, whose texture the pack makes invisible, so clicks, rowing
 * and the dry inside are its own, and the visible hull and paddles travel with that boat. All of it runs on the network
 * thread of the viewer.
 */
final class BoatLooks {

  private static final String HIDDEN_WOOD = "jungle";
  private static final ProtocolVersion DISPLAYS = ProtocolVersion.v1_20_2;
  private static final ProtocolVersion CHEST_BOATS = ProtocolVersion.v1_19;
  /** Knows every boat; the pack gives it the real jungle texture back. */
  private static final ProtocolVersion ALL_BOATS = ProtocolVersion.v26_3;
  private static final boolean OLD_SERVER = RegistrySince.serverVersion().olderThan(ProtocolVersion.v1_21_2);
  private static final List<String> OLD_TYPES =
      List.of("oak", "spruce", "birch", "jungle", "acacia", "cherry", "dark_oak", "mangrove", "bamboo");
  private static final int HURT = 8;
  private static final int HURT_SIDE = 9;
  private static final int DAMAGE = 10;
  private static final int TYPE = 11;
  private static final int PADDLES = OLD_SERVER ? 12 : 11;
  private static final int MOB_FLAGS = 15;
  private static final int CARRIER_SIZE = RegistrySince.serverVersion().olderThan(ProtocolVersion.v26_2) ? 16 : 18;
  private static final int PHASES = 16;
  private static final float STEP = 8f;
  private static final double RIM = 0.375;

  private static final int ALONE = 0;
  private static final int BEHIND = 1;
  private static final int ON_ROWER = 2;
  private static final int ON_FRONT = 3;
  private static final int ON_BACK = 4;
  private static final double[][] SEATS = {{-0.1, 0}, {-0.1, -0.6}, {0.9, 0}, {0.9, 0.2}, {0.9, -0.6}};
  private static final double DISPLAY_UP = 0.1875;

  private static final class Look {
    final int id;
    final boolean chest;
    final ProtocolVersion client;
    String wood;
    boolean shown;
    int[] real = {};
    int seat = -1;
    int carrier;
    int dummy;
    final int[] parts = new int[3];
    float yaw;
    float sentYaw;
    boolean rower;
    float spin;
    final boolean[] rowing = new boolean[2];
    final int[] phase = new int[2];
    int hurt;
    int side = 1;
    float damage;
    boolean tilted;

    Look(int id, String wood, boolean chest, ProtocolVersion client, float yaw) {
      this.id = id;
      this.wood = wood;
      this.chest = chest;
      this.client = client;
      this.yaw = yaw;
    }

    boolean displays() {
      return !client.olderThan(DISPLAYS);
    }

    boolean moving() {
      return shown && (rowing[0] || rowing[1] || phase[0] != 0 || phase[1] != 0 || hurt > 0 || tilted);
    }

    String key() {
      return wood + (chest ? "_chest" : "") + ("bamboo".equals(wood) ? "_raft" : "_boat");
    }
  }

  private static final class View {
    final Map<Integer, Look> looks = new ConcurrentHashMap<>();
    int[] riders = {};
    volatile boolean busy;
  }

  private final BoatCatalog catalog;
  private final Map<UUID, View> views = new ConcurrentHashMap<>();
  private final Map<BoatCatalog.Model, ItemStack> items = new ConcurrentHashMap<>();
  private int tick;

  BoatLooks(BoatCatalog catalog) {
    this.catalog = catalog;
  }

  static boolean isBoat(String id) {
    return id.endsWith("boat") || id.endsWith("_raft");
  }

  boolean has(UUID viewer, int id) {
    View view = views.get(viewer);
    return view != null && view.looks.containsKey(id);
  }

  boolean onSpawn(PacketSendEvent event, WrapperPlayServerSpawnEntity pkt, Player player, ProtocolVersion client,
                  Map<Integer, double[]> known) {
    String id = pkt.getEntityType().getName().getKey();
    if (!isBoat(id)) {
      return false;
    }
    boolean chest = id.contains("chest");
    BoatCatalog.Hull hull = OLD_SERVER ? catalog.hull("oak_boat") : catalog.hull(id);
    if (hull == null) {
      return true;
    }
    Vector3d pos = pkt.getPosition();
    known.put(pkt.getEntityId(), new double[] {pos.getX(), pos.getY(), pos.getZ()});
    Look look = new Look(pkt.getEntityId(), hull.wood(), chest, client, pkt.getYaw());
    view(player).looks.put(look.id, look);
    look.shown = wants(look);
    if (!look.shown) {
      return true;
    }
    pkt.setEntityType(hiddenBoat(look));
    event.markForReEncode(true);
    User user = event.getUser();
    event.getTasksAfterSend().add(() -> {
      if (OLD_SERVER) {
        ProxyEntities.sendOne(user, hiddenType(look.id));
      }
      build(user, player, look, known);
    });
    return true;
  }

  private static EntityType hiddenBoat(Look look) {
    boolean chest = look.chest && !look.client.olderThan(CHEST_BOATS);
    if (OLD_SERVER) {
      return chest ? EntityTypes.CHEST_BOAT : EntityTypes.BOAT;
    }
    return EntityTypes.getByName("minecraft:" + HIDDEN_WOOD + (chest ? "_chest_boat" : "_boat"));
  }

  private static PacketWrapper<?> hiddenType(int id) {
    return new WrapperPlayServerEntityMetadata(id, List.of(
        new EntityData<>(TYPE, EntityDataTypes.INT, OLD_TYPES.indexOf(HIDDEN_WOOD))));
  }

  private boolean wants(Look look) {
    BoatCatalog.Hull hull = catalog.hull(look.key());
    return hull != null && look.client.olderThan(HIDDEN_WOOD.equals(look.wood) ? ALL_BOATS : hull.since());
  }

  boolean onMetadata(PacketSendEvent event, WrapperPlayServerEntityMetadata pkt, Player player, Map<Integer, double[]> known) {
    View view = view(player);
    Look look = view.looks.get(pkt.getEntityId());
    if (look == null) {
      return false;
    }
    boolean appear = false;
    List<EntityData<?>> list = pkt.getEntityMetadata();
    for (int i = 0; i < list.size(); i++) {
      EntityData<?> data = list.get(i);
      int idx = data.getIndex();
      if (OLD_SERVER && idx == TYPE && data.getValue() instanceof Integer type) {
        String wood = type >= 0 && type < OLD_TYPES.size() ? OLD_TYPES.get(type) : "oak";
        boolean other = !wood.equals(look.wood);
        look.wood = wood;
        if (look.shown || wants(look)) {
          appear = other || !look.shown;
          look.shown = true;
          list.set(i, new EntityData<>(TYPE, EntityDataTypes.INT, OLD_TYPES.indexOf(HIDDEN_WOOD)));
          event.markForReEncode(true);
        }
      } else if (idx == HURT && data.getValue() instanceof Integer hurt) {
        look.hurt = hurt;
      } else if (idx == HURT_SIDE && data.getValue() instanceof Integer side) {
        look.side = side;
      } else if (idx == DAMAGE && data.getValue() instanceof Float damage) {
        look.damage = damage;
      } else if ((idx == PADDLES || idx == PADDLES + 1) && data.getValue() instanceof Boolean on) {
        look.rowing[idx - PADDLES] = on;
      }
    }
    view.busy |= look.moving();
    if (appear) {
      User user = event.getUser();
      event.getTasksAfterSend().add(() -> build(user, player, look, known));
    }
    return true;
  }

  /** Adds the models to a boat, or keeps them on the viewer when another passenger of the viewer changes. */
  void onPassengers(PacketSendEvent event, WrapperPlayServerSetPassengers pkt, Player player, Map<Integer, double[]> known) {
    View view = views.get(player.getUniqueId());
    if (view == null) {
      return;
    }
    User user = event.getUser();
    if (pkt.getEntityId() == player.getEntityId()) {
      view.riders = pkt.getPassengers();
      for (Look look : view.looks.values()) {
        if (look.shown && look.seat >= ON_ROWER) {
          pkt.setPassengers(join(view.riders, look.parts));
          event.markForReEncode(true);
        }
      }
      return;
    }
    Look look = view.looks.get(pkt.getEntityId());
    if (look == null) {
      return;
    }
    look.real = pkt.getPassengers();
    if (!look.shown || look.parts[0] == 0) {
      return;
    }
    event.setCancelled(true);
    if (look.displays() && look.rower && Math.abs(look.spin) > 0.01f && indexOf(look.real, player.getEntityId()) != 0) {
      stopSpin(user, look, known);
      build(user, player, look, known);
    } else if (look.displays()) {
      seatDisplays(user, player, look);
    } else {
      build(user, player, look, known);
    }
  }

  void onDestroy(Player player, int id, List<Integer> drop) {
    View view = views.get(player.getUniqueId());
    Look look = view == null ? null : view.looks.remove(id);
    if (look != null) {
      ids(look).forEach(drop::add);
    }
  }

  void onTurn(User user, UUID viewer, int id, float yaw) {
    View view = views.get(viewer);
    Look look = view == null ? null : view.looks.get(id);
    if (look != null && !look.rower) {
      turn(user, look, yaw);
    }
  }

  void onSteer(UUID viewer, boolean left, boolean right) {
    View view = views.get(viewer);
    if (view == null) {
      return;
    }
    for (Look look : view.looks.values()) {
      if (look.shown && look.rower) {
        look.rowing[0] = left;
        look.rowing[1] = right;
        view.busy |= look.moving();
      }
    }
  }

  void onRowed(User user, UUID viewer, float yaw) {
    View view = views.get(viewer);
    if (view == null) {
      return;
    }
    for (Look look : view.looks.values()) {
      if (look.shown && look.rower) {
        look.spin = yaw - look.yaw;
        turn(user, look, yaw);
      }
    }
  }

  private static void turn(User user, Look look, float yaw) {
    look.yaw = yaw;
    if (!look.shown || look.parts[0] == 0) {
      return;
    }
    float off = Math.abs(yaw - look.sentYaw) % 360;
    // a stand copies the body of its living vehicle as long as its own head is less than 50 degrees away
    if (look.displays() ? look.rower || off == 0 : Math.min(off, 360 - off) < STEP) {
      return;
    }
    look.sentYaw = yaw;
    List<PacketWrapper<?>> out = new ArrayList<>();
    for (int part : look.parts) {
      out.add(look.displays() ? new WrapperPlayServerEntityRotation(part, yaw, 0f, false) : new WrapperPlayServerEntityHeadLook(part, yaw));
    }
    ProxyEntities.send(user, out);
  }

  void tick() {
    tick++;
    for (Map.Entry<UUID, View> ent : views.entrySet()) {
      View view = ent.getValue();
      if (!view.busy) {
        continue;
      }
      Player player = org.bukkit.Bukkit.getPlayer(ent.getKey());
      User user = player == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(player);
      if (user != null) {
        int now = tick;
        ((Channel) user.getChannel()).eventLoop().execute(() -> move(user, view, now));
      }
    }
  }

  private void move(User user, View view, int now) {
    boolean busy = false;
    List<PacketWrapper<?>> out = new ArrayList<>();
    for (Look look : view.looks.values()) {
      if (!look.moving()) {
        continue;
      }
      if (look.parts[0] != 0) {
        for (int side = 0; side < 2; side++) {
          int before = look.phase[side];
          look.phase[side] = look.rowing[side] ? (before + 1) % PHASES : 0;
          if (look.displays()) {
            if (look.phase[side] != before && ((now & 1) == 0 || look.phase[side] == 0)) {
              out.add(ProxyEntities.limbUpdate(look.parts[side + 1], look.rowing[side] ? 2 : 0, null, look(look, side + 1).turn(), null));
            }
          } else if (look.phase[side] != before) {
            out.add(ProxyEntities.setItem(look.parts[side + 1], ProtocolVersion.v1_19_3, item(look(look, side + 1).model())));
          }
        }
        tilt(look, out);
      }
      busy |= look.moving();
    }
    view.busy = busy;
    if (!out.isEmpty()) {
      ProxyEntities.send(user, out);
    }
  }

  private void tilt(Look look, List<PacketWrapper<?>> out) {
    if (look.hurt <= 0 && !look.tilted) {
      return;
    }
    look.hurt = Math.max(0, look.hurt - 1);
    look.damage = Math.max(0, look.damage - 1);
    look.tilted = look.hurt > 0;
    for (int i = 0; i < 3; i++) {
      if (look.displays()) {
        Part part = look(look, i);
        out.add(ProxyEntities.limbUpdate(look.parts[i], 1, part.at(), part.turn(), null));
      } else {
        out.add(ProxyEntities.headPose(look.parts[i], -lean(look), 0, 0));
      }
    }
  }

  private static float lean(Look look) {
    return look.hurt <= 0 ? 0 : (float) (Math.sin(look.hurt) * look.hurt * look.damage / 10 * look.side);
  }

  private record Part(BoatCatalog.Model model, Vector3f at, Quaternion4f turn) {
  }

  private Part look(Look look, int part) {
    int seat = Math.max(0, look.seat);
    BoatCatalog.Hull hull = catalog.hull(look.key());
    double[] at = hull.at();
    Quaternion4f turn = new Quaternion4f(0, 0, 0, 1);
    BoatCatalog.Model model = hull.models().get(look.displays() ? 0 : seat);
    if (part > 0) {
      BoatCatalog.Paddle paddle = catalog.paddle(look.wood, part - 1);
      int phase = look.phase[part - 1];
      at = paddle.at();
      turn = paddle.turns().get(phase);
      model = look.displays() || seat == ALONE ? paddle.models().get(0).get(0) : paddle.models().get(seat).get(phase);
    }
    double forward = look.real.length + part == 0 ? 0.2 : -0.6;
    double lean = Math.toRadians(-lean(look));
    double cos = Math.cos(lean);
    double sin = Math.sin(lean);
    double up = at[1] - RIM;
    Vector3f place = new Vector3f((float) at[0], (float) (RIM + up * cos - at[2] * sin - DISPLAY_UP),
        (float) (up * sin + at[2] * cos - forward));
    float hs = (float) Math.sin(lean / 2);
    float hc = (float) Math.cos(lean / 2);
    Quaternion4f leant = new Quaternion4f(hc * turn.getX() + hs * turn.getW(), hc * turn.getY() - hs * turn.getZ(),
        hc * turn.getZ() + hs * turn.getY(), hc * turn.getW() - hs * turn.getX());
    return new Part(model, place, leant);
  }

  private void seatDisplays(User user, Player player, Look look) {
    boolean before = look.rower;
    look.rower = look.real.length > 0 && look.real[0] == player.getEntityId();
    List<PacketWrapper<?>> out = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      Part part = look(look, i);
      out.add(ProxyEntities.limbUpdate(look.parts[i], 0, part.at(), part.turn(), null));
      if (before != look.rower) {
        out.add(new WrapperPlayServerEntityRotation(look.parts[i], look.yaw, 0f, false));
      }
    }
    look.sentYaw = look.yaw;
    out.add(ProxyEntities.passengers(look.id, join(look.real, look.parts)));
    ProxyEntities.send(user, out);
  }

  /** The client adds the last turn of a boat to its passengers for good once nobody steers it: only a new boat ends that. */
  private static void stopSpin(User user, Look look, Map<Integer, double[]> known) {
    double[] at = known.get(look.id);
    if (at == null) {
      return;
    }
    look.spin = 0;
    Vector3d pos;
    synchronized (at) {
      pos = new Vector3d(at[0], at[1], at[2]);
    }
    List<PacketWrapper<?>> out = new ArrayList<>();
    out.add(ProxyEntities.passengers(look.id, look.real));
    out.add(ProxyEntities.destroy(look.id));
    out.add(new WrapperPlayServerSpawnEntity(look.id, Optional.of(UUID.randomUUID()), hiddenBoat(look), pos, 0f, look.yaw, look.yaw, 0, Optional.empty()));
    if (OLD_SERVER) {
      out.add(hiddenType(look.id));
    }
    ProxyEntities.send(user, out);
  }

  private void build(User user, Player player, Look look, Map<Integer, double[]> known) {
    double[] at = known.get(look.id);
    View view = views.get(player.getUniqueId());
    if (at == null || view == null || view.looks.get(look.id) != look) {
      return;
    }
    Vector3d base;
    synchronized (at) {
      base = new Vector3d(at[0], at[1], at[2]);
    }
    List<PacketWrapper<?>> out = new ArrayList<>();
    List<Integer> old = ids(look);
    look.sentYaw = look.yaw;
    for (int i = 0; i < 3; i++) {
      look.parts[i] = ProxyEntities.nextId();
    }
    int me = indexOf(look.real, player.getEntityId());
    look.rower = me == 0;
    if (look.displays()) {
      for (int i = 0; i < 3; i++) {
        Part part = look(look, i);
        out.addAll(ProxyEntities.spawnRider(look.parts[i], base, look.yaw, item(part.model()), part.at(), part.turn()));
      }
      out.add(ProxyEntities.passengers(look.id, join(look.real, look.parts)));
    } else {
      boolean chestSeat = look.chest && !look.client.olderThan(CHEST_BOATS);
      boolean pair = look.real.length == (me >= 0 ? 1 : 0) && chestSeat;
      look.seat = me > 0 ? ON_BACK : me == 0 ? look.real.length > 1 || pair ? ON_FRONT : ON_ROWER
          : look.real.length > 0 || pair ? BEHIND : ALONE;
      look.dummy = pair ? ProxyEntities.nextId() : 0;
      look.carrier = me < 0 ? ProxyEntities.nextId() : 0;
      double[] seat = SEATS[look.seat];
      double rad = Math.toRadians(look.yaw);
      Vector3d feet = new Vector3d(base.getX() - Math.sin(rad) * seat[1], base.getY() + seat[0], base.getZ() + Math.cos(rad) * seat[1]);
      if (look.dummy != 0) {
        carrier(out, look.dummy, base, look.yaw);
      }
      if (look.carrier != 0) {
        carrier(out, look.carrier, feet, look.yaw);
      }
      for (int i = 0; i < 3; i++) {
        out.addAll(ProxyEntities.spawn(look.parts[i], ProtocolVersion.v1_19_3, feet, look.yaw, item(look(look, i).model()), 1f,
            new Vector3f(0, 0, 0), 0));
      }
      out.add(ProxyEntities.passengers(look.id, join(join(look.real, look.dummy), look.carrier)));
      out.add(look.carrier != 0 ? ProxyEntities.passengers(look.carrier, look.parts)
          : ProxyEntities.passengers(player.getEntityId(), join(view.riders, look.parts)));
    }
    if (!old.isEmpty()) {
      out.add(ProxyEntities.destroy(old.stream().mapToInt(Integer::intValue).toArray()));
    }
    ProxyEntities.send(user, out);
    view.busy |= look.moving();
  }

  /** A slime of size 0 has no hitbox and turns smoothly with the boat, which an armor stand alone does not. */
  private static void carrier(List<PacketWrapper<?>> out, int id, Vector3d pos, float yaw) {
    out.add(new WrapperPlayServerSpawnEntity(id, Optional.of(UUID.randomUUID()), EntityTypes.SLIME, pos, 0f, yaw, yaw, 0, Optional.empty()));
    out.add(new WrapperPlayServerEntityMetadata(id, List.of(
        new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),
        new EntityData<>(4, EntityDataTypes.BOOLEAN, true),
        new EntityData<>(5, EntityDataTypes.BOOLEAN, true),
        new EntityData<>(MOB_FLAGS, EntityDataTypes.BYTE, (byte) 1),
        new EntityData<>(CARRIER_SIZE, EntityDataTypes.INT, 0))));
  }

  void forget(UUID viewer, User user) {
    View view = views.remove(viewer);
    if (view == null || user == null) {
      return;
    }
    ((Channel) user.getChannel()).eventLoop().execute(() -> {
      int[] ids = view.looks.values().stream().flatMap(look -> ids(look).stream()).mapToInt(Integer::intValue).toArray();
      if (ids.length > 0) {
        ProxyEntities.sendOne(user, ProxyEntities.destroy(ids));
      }
    });
  }

  private View view(Player player) {
    return views.computeIfAbsent(player.getUniqueId(), k -> new View());
  }

  private static List<Integer> ids(Look look) {
    List<Integer> out = new ArrayList<>();
    for (int id : new int[] {look.parts[0], look.parts[1], look.parts[2], look.carrier, look.dummy}) {
      if (id != 0) {
        out.add(id);
      }
    }
    return out;
  }

  private static int indexOf(int[] list, int id) {
    for (int i = 0; i < list.length; i++) {
      if (list[i] == id) {
        return i;
      }
    }
    return -1;
  }

  private static int[] join(int[] first, int... more) {
    if (more.length == 1 && more[0] == 0) {
      return first;
    }
    int[] out = java.util.Arrays.copyOf(first, first.length + more.length);
    System.arraycopy(more, 0, out, first.length, more.length);
    return out;
  }

  private ItemStack item(BoatCatalog.Model model) {
    return items.computeIfAbsent(model, k -> {
      org.bukkit.inventory.ItemStack stack = new org.bukkit.inventory.ItemStack(Material.valueOf(k.item()));
      ItemMeta meta = stack.getItemMeta();
      meta.setCustomModelData(k.cmd());
      stack.setItemMeta(meta);
      return SpigotConversionUtil.fromBukkitItemStack(stack);
    });
  }
}
