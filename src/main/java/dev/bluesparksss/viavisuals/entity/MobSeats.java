package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetExperience;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerVehicleMove;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

final class MobSeats extends PacketListenerAbstract {

  private static final ProtocolVersion NEW_SEATS = ProtocolVersion.v1_20_2;
  private static final ProtocolVersion LOWER_LLAMA = ProtocolVersion.v1_18;
  private static final ProtocolVersion SERVER = RegistrySince.serverVersion();
  private static final boolean SADDLE_SLOT = !SERVER.olderThan(ProtocolVersion.v1_21_5);
  private static final int FLAGS = 0;
  private static final int SILENT = 4;
  private static final int NO_GRAVITY = 5;
  private static final int HEALTH = 9;
  static final int HORSE_FLAGS = SERVER.olderThan(ProtocolVersion.v26_1) ? 17 : 18;
  private static final byte SADDLED = 4;
  private static final byte INVISIBLE = 0x20;
  private static final double LLAMA_BACK = 0.3;
  private static final double MOVE_EPS = 1.0E-4;
  private static final float TURN_EPS = 0.05f;
  private static final int JUMP_REST = -10;

  private static final class Seat {
    final int id = ProxyEntities.nextId();
    final int rider;
    final boolean llama;
    final double lift;
    double[] at;
    float yaw;
    boolean turnsRider;

    Seat(int rider, boolean llama, double lift) {
      this.rider = rider;
      this.llama = llama;
      this.lift = lift;
    }
  }

  private static final class Ride {
    final UUID mob;
    final Map<Integer, Seat> seats = new HashMap<>();
    final java.util.Set<Integer> carried = new java.util.HashSet<>();
    final Map<Integer, Offset> offsets = new HashMap<>();
    Seat own;
    RideSim sim;
    double[] at;
    float maxHealth;
    float health;
    boolean wasJumping;
    int jumpTicks;
    float charge;

    Ride(UUID mob) {
      this.mob = mob;
    }
  }

  private record Own(int mob, int seat) {
  }

  private record Offset(double x, double y, double z, float yaw) {

    static Offset between(Entity mob, Entity rider) {
      Location base = mob.getLocation();
      Location at = rider.getLocation();
      return new Offset(at.getX() - base.getX(), at.getY() - base.getY(), at.getZ() - base.getZ(), base.getYaw());
    }

    double[] from(double[] base, float yaw) {
      double turn = Math.toRadians(yaw - this.yaw);
      double cos = Math.cos(turn);
      double sin = Math.sin(turn);
      return new double[] {base[0] + x * cos - z * sin, base[1] + y, base[2] + z * cos + x * sin};
    }
  }

  private final JavaPlugin plugin;
  private final EntityProxies proxies;
  private final Map<UUID, Map<Integer, Ride>> rides = new HashMap<>();
  private final Map<UUID, Own> own = new ConcurrentHashMap<>();
  private final Map<UUID, RideSim> drivers = new ConcurrentHashMap<>();
  private final Map<UUID, RideKeys> keys = new ConcurrentHashMap<>();
  private volatile BiConsumer<UUID, Boolean> dashBar = (viewer, shown) -> {
  };

  MobSeats(JavaPlugin plugin, EntityProxies proxies) {
    super(PacketListenerPriority.LOW);
    this.plugin = plugin;
    this.proxies = proxies;
  }

  void onDashBar(BiConsumer<UUID, Boolean> listener) {
    dashBar = listener;
  }

  /** At the end of a tick: a movement packet puts the vehicle and its rider at the same point until the next tick. */
  void measure() {
    for (Map<Integer, Ride> mine : rides.values()) {
      mine.forEach((mobId, ride) -> {
        Entity mob = proxies.entity(mobId);
        if (mob != null && mob.isValid()) {
          mob.getPassengers().forEach(rider -> ride.offsets.put(rider.getEntityId(), Offset.between(mob, rider)));
        }
      });
    }
  }

  /** A 1.16 client leaves its vehicle at every position packet. */
  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() != PacketType.Play.Server.PLAYER_POSITION_AND_LOOK || !(event.getPlayer() instanceof Player player)) {
      return;
    }
    Own mine = own.get(player.getUniqueId());
    ProtocolVersion client = mine == null ? null : proxies.client(player);
    if (client != null && client.olderThan(ProtocolVersion.v1_17)) {
      User user = event.getUser();
      event.getTasksAfterSend().add(() -> ProxyEntities.sendOne(user, ProxyEntities.passengers(mine.seat(), player.getEntityId())));
    }
  }

  void onPassengers(PacketSendEvent event, WrapperPlayServerSetPassengers pkt, Player player) {
    UUID viewer = player.getUniqueId();
    int mobId = pkt.getEntityId();
    Own mine = own.get(viewer);
    boolean aboard = false;
    for (int pid : pkt.getPassengers()) {
      aboard |= pid == player.getEntityId();
    }
    if (mine != null && mine.mob() == mobId && !aboard) {
      own.remove(viewer, mine);
      pkt.setEntityId(mine.seat());
      pkt.setPassengers(new int[0]);
      event.markForReEncode(true);
    } else {
      event.setCancelled(true);
    }
    Bukkit.getScheduler().runTask(plugin, () -> refresh(viewer, mobId, true));
  }

  void onVehicleMove(PacketSendEvent event, Player player) {
    RideSim sim = drivers.get(player.getUniqueId());
    if (sim == null) {
      return;
    }
    Vector3d pos = new WrapperPlayServerVehicleMove(event).getPosition();
    sim.correction = new double[] {pos.getX(), pos.getY(), pos.getZ()};
    event.setCancelled(true);
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    var type = event.getPacketType();
    UUID viewer = event.getUser().getUUID();
    if (viewer == null) {
      return;
    }
    if (type == PacketType.Play.Client.PLAYER_INPUT) {
      WrapperPlayClientPlayerInput pkt = new WrapperPlayClientPlayerInput(event);
      keys.put(viewer, new RideKeys(pkt.isForward(), pkt.isBackward(), pkt.isLeft(), pkt.isRight(), pkt.isJump(), pkt.isSprint()));
    } else if (type == PacketType.Play.Client.STEER_VEHICLE) {
      WrapperPlayClientSteerVehicle pkt = new WrapperPlayClientSteerVehicle(event);
      keys.put(viewer, new RideKeys(pkt.getForward() > 0, pkt.getForward() < 0, pkt.getSideways() > 0, pkt.getSideways() < 0,
          pkt.isJump(), false));
    } else if (type == PacketType.Play.Client.ENTITY_ACTION && own.containsKey(viewer)) {
      WrapperPlayClientEntityAction pkt = new WrapperPlayClientEntityAction(event);
      if (pkt.getAction() != WrapperPlayClientEntityAction.Action.START_JUMPING_WITH_HORSE) {
        return;
      }
      RideSim sim = drivers.get(viewer);
      if (sim == null || !sim.canDash()) {
        event.setCancelled(true);
      } else {
        sim.jump = pkt.getJumpBoost();
      }
    }
  }

  double[] position(UUID viewer, int mobId) {
    Map<Integer, Ride> mine = rides.get(viewer);
    Ride ride = mine == null ? null : mine.get(mobId);
    return ride == null ? null : ride.at;
  }

  void refresh(UUID viewer, int mobId, boolean remount) {
    Player player = Bukkit.getPlayer(viewer);
    User user = player == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(player);
    Entity mob = proxies.entity(mobId);
    Map<Integer, Ride> mine = rides.get(viewer);
    Ride ride = mine == null ? null : mine.get(mobId);
    if (user == null || mob == null || !mob.isValid() || mob.isEmpty() || !proxies.lacksType(viewer, mobId)) {
      if (ride != null) {
        drop(player, user, viewer, mobId, ride);
      }
      return;
    }
    if (ride == null) {
      ride = new Ride(mob.getUniqueId());
      rides.computeIfAbsent(viewer, k -> new HashMap<>()).put(mobId, ride);
    }
    sync(player, user, mobId, mob, ride, remount);
  }

  private void sync(Player player, User user, int mobId, Entity mob, Ride ride, boolean remount) {
    ProtocolVersion client = proxies.client(player);
    if (client == null) {
      return;
    }
    List<Entity> riders = mob.getPassengers();
    for (Iterator<Seat> it = ride.seats.values().iterator(); it.hasNext(); ) {
      Seat seat = it.next();
      if (riders.stream().noneMatch(rider -> rider.getEntityId() == seat.rider && !carries(player, rider))) {
        it.remove();
        ProxyEntities.sendOne(user, ProxyEntities.destroy(seat.id));
        if (seat == ride.own) {
          leave(player, user, mobId, ride);
        }
      }
    }
    ride.carried.removeIf(id -> {
      boolean gone = riders.stream().noneMatch(rider -> rider.getEntityId() == id && carries(player, rider));
      if (gone) {
        proxies.release(player, user, id);
      }
      return gone;
    });
    if (ride.at == null) {
      Location live = mob.getLocation();
      ride.at = new double[] {live.getX(), live.getY(), live.getZ()};
    }
    for (Entity rider : riders) {
      int id = rider.getEntityId();
      Seat seat = ride.seats.get(id);
      if (seat != null) {
        if (remount) {
          ProxyEntities.sendOne(user, ProxyEntities.passengers(seat.id, id));
        }
        continue;
      }
      if (carries(player, rider)) {
        ride.carried.add(id);
        continue;
      }
      boolean mine = rider.equals(player);
      boolean llama = mine && llamaSeat(mobId);
      seat = new Seat(id, llama, lift(client, rider, llama));
      seat.turnsRider = llama && client.newerThan(ProtocolVersion.v1_21_4) && RideSim.Kind.of(proxies.type(mobId)) != RideSim.Kind.CAMEL;
      ride.seats.put(id, seat);
      if (mine) {
        ride.own = seat;
        own.put(player.getUniqueId(), new Own(mobId, seat.id));
        proxies.park(player, user, mobId, true);
      }
      place(user, seat, ride, mob, rider, mob.getLocation().getYaw(), true);
      if (llama && client.olderThan(MobBoxes.MIN_CLIENT) && rider.equals(riders.get(0))) {
        saddle(user, seat);
      }
      ProxyEntities.sendOne(user, ProxyEntities.passengers(seat.id, id));
      if (mine) {
        ride.maxHealth = -1;
        health(user, ride, mob);
      }
    }
  }

  private boolean carries(Player player, Entity rider) {
    return !rider.equals(player) && proxies.hasProxy(player, rider.getEntityId());
  }

  private boolean llamaSeat(int mobId) {
    String id = proxies.type(mobId);
    RideSim.Kind kind = id == null ? null : RideSim.Kind.of(id);
    return kind != null && kind != RideSim.Kind.GHAST;
  }

  private void leave(Player player, User user, int mobId, Ride ride) {
    ride.own = null;
    ride.sim = null;
    own.remove(player.getUniqueId());
    drivers.remove(player.getUniqueId());
    if (ride.charge > 0) {
      ride.charge = 0;
      showExperience(user, player, player.getExp());
    }
    dashBar.accept(player.getUniqueId(), false);
    proxies.park(player, user, mobId, false);
  }

  private void drop(Player player, User user, UUID viewer, int mobId, Ride ride) {
    rides.get(viewer).remove(mobId);
    if (player == null || user == null) {
      own.remove(viewer);
      drivers.remove(viewer);
      return;
    }
    if (!ride.seats.isEmpty()) {
      ProxyEntities.sendOne(user, ProxyEntities.destroy(ride.seats.values().stream().mapToInt(seat -> seat.id).toArray()));
    }
    if (ride.own != null) {
      leave(player, user, mobId, ride);
    }
    ride.carried.forEach(id -> proxies.release(player, user, id));
    proxies.release(player, user, mobId);
  }

  void tick(int mobId, Entity mob, boolean steerable, Iterable<UUID> viewers) {
    for (UUID viewer : viewers) {
      Map<Integer, Ride> mine = rides.get(viewer);
      Ride ride = mine == null ? null : mine.get(mobId);
      if (ride == null) {
        continue;
      }
      Player player = Bukkit.getPlayer(viewer);
      User user = player == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(player);
      if (user == null) {
        continue;
      }
      if (changed(player, ride, mob)) {
        refresh(viewer, mobId, false);
        if (mine.get(mobId) != ride) {
          continue;
        }
      }
      step(player, user, mobId, mob, ride, steerable);
    }
  }

  private boolean changed(Player player, Ride ride, Entity mob) {
    List<Entity> riders = mob.getPassengers();
    return riders.size() != ride.seats.size() + ride.carried.size() || riders.stream().anyMatch(
        rider -> !(carries(player, rider) ? ride.carried : ride.seats.keySet()).contains(rider.getEntityId()));
  }

  private void step(Player player, User user, int mobId, Entity mob, Ride ride, boolean steerable) {
    Location live = mob.getLocation();
    float yaw = live.getYaw();
    ride.at = new double[] {live.getX(), live.getY(), live.getZ()};
    if (ride.own != null) {
      drive(player, user, mobId, mob, ride, steerable);
      health(user, ride, mob);
      if (ride.sim != null) {
        ride.at = new double[] {ride.sim.x, ride.sim.y, ride.sim.z};
        yaw = ride.sim.yaw;
      }
    }
    proxies.drive(player, user, mobId, ride.at, yaw);
    for (Entity rider : mob.getPassengers()) {
      Seat seat = ride.seats.get(rider.getEntityId());
      if (seat != null) {
        place(user, seat, ride, mob, rider, yaw, false);
      } else if (ride.carried.contains(rider.getEntityId())) {
        double[] at = seatAt(ride, mob, rider, yaw);
        if (proxies.drive(player, user, rider.getEntityId(), at, rider.getLocation().getYaw())) {
          ProxyEntities.sendOne(user, EntityProxies.absolute(rider.getEntityId(), at[0], at[1], at[2], rider.getLocation().getYaw()));
        }
      }
    }
  }

  private void drive(Player player, User user, int mobId, Entity mob, Ride ride, boolean steerable) {
    RideSim.Kind kind = RideSim.Kind.of(proxies.type(mobId));
    boolean first = player.equals(mob.getPassengers().isEmpty() ? null : mob.getPassengers().get(0));
    if (kind == null || !steerable || !first || mob.isInsideVehicle() || !(mob instanceof LivingEntity living) || living.isDead()
        || kind == RideSim.Kind.GHAST && proxies.staysStill(mobId)) {
      ride.sim = null;
      drivers.remove(player.getUniqueId());
      return;
    }
    if (ride.sim == null) {
      ride.sim = new RideSim(kind, living);
      drivers.put(player.getUniqueId(), ride.sim);
    }
    RideKeys held = keys.getOrDefault(player.getUniqueId(), RideKeys.NONE);
    ProtocolVersion client = proxies.client(player);
    if (ride.sim.dashes()) {
      dashBar.accept(player.getUniqueId(), held.jump());
    }
    if (client != null && !client.olderThan(MobBoxes.MIN_CLIENT) && ride.sim.dashes()) {
      chargeJump(player, user, ride, held.jump());
    }
    ride.sim.tick(player, held);
    user.receivePacketSilently(new WrapperPlayClientVehicleMove(new Vector3d(ride.sim.x, ride.sim.y, ride.sim.z), ride.sim.yaw,
        ride.sim.pitch, ride.sim.ground));
  }

  // LocalPlayer.aiStep; these clients only have a jump bar for a mob they move themselves
  private void chargeJump(Player player, User user, Ride ride, boolean jumping) {
    float charge = 0;
    if (ride.sim.cooldown <= 0) {
      charge = ride.charge;
      if (ride.jumpTicks < 0 && ++ride.jumpTicks == 0) {
        charge = 0;
      }
      if (ride.wasJumping && !jumping) {
        ride.jumpTicks = JUMP_REST;
        int power = (int) (charge * 100);
        charge = 0;
        if (power > 0 && ride.sim.canDash()) {
          ride.sim.jump = power;
          user.receivePacketSilently(new WrapperPlayClientEntityAction(player.getEntityId(),
              WrapperPlayClientEntityAction.Action.START_JUMPING_WITH_HORSE, power));
        }
      } else if (!ride.wasJumping && jumping) {
        ride.jumpTicks = 0;
        charge = 0;
      } else if (ride.wasJumping) {
        ride.jumpTicks++;
        charge = ride.jumpTicks < 10 ? ride.jumpTicks * 0.1f : 0.8f + 2f / (ride.jumpTicks - 9) * 0.1f;
      }
    }
    ride.wasJumping = jumping;
    if (charge != ride.charge) {
      ride.charge = charge;
      showExperience(user, player, charge > 0 ? charge : player.getExp());
    }
  }

  private static void showExperience(User user, Player player, float bar) {
    user.sendPacketSilently(new WrapperPlayServerSetExperience(bar, player.getLevel(), player.getTotalExperience()));
  }

  private static void health(User user, Ride ride, Entity mob) {
    if (!(mob instanceof LivingEntity living)) {
      return;
    }
    var inst = living.getAttribute(RideSim.attributeOf("max_health"));
    float max = inst == null ? 1f : (float) inst.getValue();
    float now = (float) living.getHealth();
    if (max != ride.maxHealth) {
      ProxyEntities.sendOne(user, maxHealth(ride.own.id, max));
      ride.health = -1;
    }
    if (now != ride.health) {
      ProxyEntities.sendOne(user, new WrapperPlayServerEntityMetadata(ride.own.id,
          List.of(new EntityData<>(HEALTH, EntityDataTypes.FLOAT, now))));
    }
    ride.maxHealth = max;
    ride.health = now;
  }

  static PacketWrapper<?> maxHealth(int id, double max) {
    return new WrapperPlayServerUpdateAttributes(id, List.of(
        new WrapperPlayServerUpdateAttributes.Property(Attributes.MAX_HEALTH, max, new ArrayList<>())));
  }

  private static double lift(ProtocolVersion client, Entity rider, boolean llama) {
    boolean modern = !client.olderThan(NEW_SEATS);
    double off = switch (rider.getType().getKey().getKey()) {
      case "player" -> modern ? 0.6 : 0.35;
      case "zombie", "husk", "drowned", "zombie_villager", "zombified_piglin", "piglin", "piglin_brute" -> modern ? 0.7 : 0.45;
      case "skeleton", "stray", "bogged", "parched", "wither_skeleton" -> modern ? 0.7 : 0.6;
      default -> 0;
    };
    if (!llama) {
      return off;
    }
    return off - (modern ? 1.37 : 1.87 * (client.olderThan(LOWER_LLAMA) ? 0.67 : 0.6));
  }

  private static double[] seatAt(Ride ride, Entity mob, Entity rider, float yaw) {
    Offset known = ride.offsets.get(rider.getEntityId());
    return (known == null ? Offset.between(mob, rider) : known).from(ride.at, yaw);
  }

  private static void place(User user, Seat seat, Ride ride, Entity mob, Entity rider, float yaw, boolean spawn) {
    double[] at = seatAt(ride, mob, rider, yaw);
    at[1] += seat.lift;
    if (seat.llama) {
      at[0] -= Math.sin(Math.toRadians(yaw)) * LLAMA_BACK;
      at[2] += Math.cos(Math.toRadians(yaw)) * LLAMA_BACK;
    }
    if (spawn) {
      Vector3d pos = new Vector3d(at[0], at[1], at[2]);
      if (seat.turnsRider) {
        // newer clients take over the direction of a horse they get on, but not that of a nautilus
        yaw = rider.getLocation().getYaw();
      }
      if (seat.llama) {
        ProxyEntities.sendOne(user, new WrapperPlayServerSpawnEntity(seat.id, Optional.of(UUID.randomUUID()), EntityTypes.LLAMA, pos,
            seat.turnsRider ? rider.getLocation().getPitch() : 0f, yaw, yaw, 0, Optional.empty()));
        ProxyEntities.sendOne(user, new WrapperPlayServerEntityMetadata(seat.id, List.of(
            new EntityData<>(FLAGS, EntityDataTypes.BYTE, INVISIBLE),
            new EntityData<>(SILENT, EntityDataTypes.BOOLEAN, true),
            new EntityData<>(NO_GRAVITY, EntityDataTypes.BOOLEAN, true))));
      } else {
        ProxyEntities.send(user, ProxyEntities.spawnRoot(seat.id, pos, true, 0f));
        ProxyEntities.sendOne(user, EntityProxies.absolute(seat.id, at[0], at[1], at[2], yaw));
      }
    } else if (seat.at == null || Math.abs(at[0] - seat.at[0]) > MOVE_EPS || Math.abs(at[1] - seat.at[1]) > MOVE_EPS
        || Math.abs(at[2] - seat.at[2]) > MOVE_EPS || Math.abs(yaw - seat.yaw) > TURN_EPS) {
      ProxyEntities.sendOne(user, EntityProxies.absolute(seat.id, at[0], at[1], at[2], yaw));
      if (seat.llama && yaw != seat.yaw) {
        ProxyEntities.sendOne(user, new WrapperPlayServerEntityHeadLook(seat.id, yaw));
      }
    } else {
      return;
    }
    seat.at = at;
    seat.yaw = yaw;
  }

  private static void saddle(User user, Seat seat) {
    ProxyEntities.sendOne(user, new WrapperPlayServerEntityMetadata(seat.id,
        List.of(new EntityData<>(HORSE_FLAGS, EntityDataTypes.BYTE, SADDLED))));
    if (SADDLE_SLOT) {
      ProxyEntities.sendOne(user, new WrapperPlayServerEntityEquipment(seat.id, List.of(new Equipment(EquipmentSlot.SADDLE,
          com.github.retrooper.packetevents.protocol.item.ItemStack.builder().type(ItemTypes.SADDLE).amount(1).build()))));
    }
  }

  void forget(UUID viewer, Player player, User user) {
    Map<Integer, Ride> mine = rides.remove(viewer);
    own.remove(viewer);
    drivers.remove(viewer);
    if (mine == null || user == null) {
      return;
    }
    for (Ride ride : mine.values()) {
      if (!ride.seats.isEmpty()) {
        ProxyEntities.sendOne(user, ProxyEntities.destroy(ride.seats.values().stream().mapToInt(seat -> seat.id).toArray()));
      }
      if (ride.charge > 0) {
        showExperience(user, player, player.getExp());
      }
    }
  }

  void quit(UUID viewer) {
    forget(viewer, null, null);
    keys.remove(viewer);
  }

  void removeAll() {
    for (UUID viewer : List.copyOf(rides.keySet())) {
      Player player = Bukkit.getPlayer(viewer);
      forget(viewer, player, player == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(player));
    }
  }
}
