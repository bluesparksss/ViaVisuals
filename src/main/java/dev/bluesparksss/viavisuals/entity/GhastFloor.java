package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import dev.bluesparksss.viavisuals.version.VersionManager;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The back of a happy ghast as a floor of jungle boats, which the pack draws as nothing. A shulker is solid too, but clients
 * up to 1.21 draw its head even when it is invisible.
 */
final class GhastFloor extends PacketListenerAbstract {

  private static final String ID = "happy_ghast";
  private static final double BOAT_WIDTH = 1.375;
  private static final double BOAT_HEIGHT = 0.5625;
  private static final double FEET_SLACK = 0.1;
  private static final double SIDE_RANGE = 3.0;
  private static final double FALL_RANGE = 24.0;
  private static final double MOVE_EPS = 1.0E-4;
  private static final int MAX_SIDE = 8;
  private static final int SILENT = 4;

  private static final class Floor {
    final int side;
    final int[] roots;
    final int[] boats;
    final double width;
    double x;
    double y;
    double z;

    Floor(int side, double width) {
      this.side = side;
      this.width = width;
      this.roots = new int[side * side];
      this.boats = new int[side * side];
      for (int i = 0; i < roots.length; i++) {
        roots[i] = ProxyEntities.nextId();
        boats[i] = ProxyEntities.nextId();
      }
    }

    Vector3d at(int i) {
      double step = side == 1 ? 0 : (width - BOAT_WIDTH) / (side - 1);
      double first = side == 1 ? 0 : -(width - BOAT_WIDTH) / 2;
      return new Vector3d(x + first + step * (i % side), y - BOAT_HEIGHT, z + first + step * (i / side));
    }

    int[] ids() {
      int[] out = new int[roots.length * 2];
      System.arraycopy(boats, 0, out, 0, boats.length);
      System.arraycopy(roots, 0, out, boats.length, roots.length);
      return out;
    }
  }

  private final Map<UUID, Map<Integer, Floor>> floors = new ConcurrentHashMap<>();
  private final Map<UUID, Map<Integer, Integer>> owners = new ConcurrentHashMap<>();

  GhastFloor() {
    super(PacketListenerPriority.LOWEST);
  }

  static boolean handles(EntityCatalog.Def def) {
    return ID.equals(def.id());
  }

  void tick(int entId, Entity ghast, Set<UUID> viewers) {
    boolean solid = !(ghast instanceof Ageable age) || age.isAdult();
    BoundingBox box = ghast.getBoundingBox();
    for (UUID viewer : viewers) {
      Player player = Bukkit.getPlayer(viewer);
      if (player == null) {
        continue;
      }
      Map<Integer, Floor> mine = floors.get(viewer);
      Floor cur = mine == null ? null : mine.get(entId);
      if (!solid || !above(player, ghast, box)) {
        if (cur != null) {
          remove(player, entId);
        }
        continue;
      }
      User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
      if (user == null) {
        continue;
      }
      double width = Math.max(BOAT_WIDTH, box.getWidthX());
      if (cur != null && Math.abs(cur.width - width) > MOVE_EPS) {
        remove(player, entId);
        cur = null;
      }
      if (cur == null) {
        spawn(user, viewer, entId, width, box);
      } else if (Math.abs(cur.x - box.getCenterX()) > MOVE_EPS || Math.abs(cur.y - box.getMaxY()) > MOVE_EPS
          || Math.abs(cur.z - box.getCenterZ()) > MOVE_EPS) {
        place(cur, box);
        for (int i = 0; i < cur.roots.length; i++) {
          ProxyEntities.sendOne(user, new WrapperPlayServerEntityTeleport(cur.roots[i], cur.at(i), 0f, 0f, false));
        }
      }
    }
  }

  void land(Player player, int entId, Entity ghast) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    Optional<com.viaversion.viaversion.api.protocol.version.ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    Map<Integer, Floor> mine = floors.get(player.getUniqueId());
    if (user == null || proto.isEmpty() || RegistrySince.get().isNative(RegistrySince.Kind.ENTITY, ID, proto.get())
        || ghast.isDead() || ghast instanceof Ageable age && !age.isAdult() || mine != null && mine.containsKey(entId)) {
      return;
    }
    BoundingBox box = ghast.getBoundingBox();
    spawn(user, player.getUniqueId(), entId, Math.max(BOAT_WIDTH, box.getWidthX()), box);
  }

  private static boolean above(Player player, Entity ghast, BoundingBox box) {
    Optional<com.viaversion.viaversion.api.protocol.version.ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    if (proto.isEmpty() || RegistrySince.get().isNative(RegistrySince.Kind.ENTITY, ID, proto.get())
        || player.getGameMode() == GameMode.SPECTATOR || player.isDead() || ghast.isDead() || player.isInsideVehicle()
        || player.getWorld() != ghast.getWorld()) {
      return false;
    }
    Location feet = player.getLocation();
    double reach = box.getWidthX() / 2 + SIDE_RANGE;
    return feet.getY() >= box.getMaxY() - FEET_SLACK && feet.getY() <= box.getMaxY() + FALL_RANGE
        && Math.abs(feet.getX() - box.getCenterX()) <= reach && Math.abs(feet.getZ() - box.getCenterZ()) <= reach;
  }

  private static void place(Floor floor, BoundingBox box) {
    floor.x = box.getCenterX();
    floor.y = box.getMaxY();
    floor.z = box.getCenterZ();
  }

  private void spawn(User user, UUID viewer, int entId, double width, BoundingBox box) {
    Floor floor = new Floor(Math.min(MAX_SIDE, (int) Math.ceil(width / BOAT_WIDTH - MOVE_EPS)), width);
    place(floor, box);
    floors.computeIfAbsent(viewer, k -> new ConcurrentHashMap<>()).put(entId, floor);
    Map<Integer, Integer> own = owners.computeIfAbsent(viewer, k -> new ConcurrentHashMap<>());
    for (int i = 0; i < floor.roots.length; i++) {
      Vector3d at = floor.at(i);
      own.put(floor.boats[i], entId);
      ProxyEntities.send(user, ProxyEntities.spawnRoot(floor.roots[i], at, true, 0f));
      ProxyEntities.sendOne(user, new WrapperPlayServerSpawnEntity(floor.boats[i], Optional.of(UUID.randomUUID()),
          EntityTypes.JUNGLE_BOAT, at, 0f, 0f, 0f, 0, Optional.empty()));
      ProxyEntities.sendOne(user, new WrapperPlayServerEntityMetadata(floor.boats[i],
          List.of(new EntityData<>(SILENT, EntityDataTypes.BOOLEAN, true))));
      ProxyEntities.sendOne(user, ProxyEntities.passengers(floor.roots[i], floor.boats[i]));
    }
  }

  // main thread only: a removal sent from the network thread can overtake the floor's own spawn packets
  void remove(Player player, int entId) {
    Map<Integer, Floor> mine = floors.get(player.getUniqueId());
    Floor floor = mine == null ? null : mine.remove(entId);
    if (floor == null) {
      return;
    }
    Map<Integer, Integer> own = owners.get(player.getUniqueId());
    if (own != null) {
      own.values().removeIf(id -> id == entId);
    }
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user != null) {
      ProxyEntities.sendOne(user, ProxyEntities.destroy(floor.ids()));
    }
  }

  void removeAll(Player player) {
    Map<Integer, Floor> mine = floors.get(player.getUniqueId());
    if (mine != null) {
      List.copyOf(mine.keySet()).forEach(id -> remove(player, id));
    }
  }

  void forget(UUID viewer) {
    floors.remove(viewer);
    owners.remove(viewer);
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    boolean attack = event.getPacketType() == PacketType.Play.Client.ATTACK;
    if (!attack && event.getPacketType() != PacketType.Play.Client.INTERACT_ENTITY || event.getUser().getUUID() == null) {
      return;
    }
    Map<Integer, Integer> own = owners.get(event.getUser().getUUID());
    if (own == null || own.isEmpty()) {
      return;
    }
    if (attack) {
      WrapperPlayClientAttack pkt = new WrapperPlayClientAttack(event);
      Integer ghast = own.get(pkt.getEntityId());
      if (ghast != null) {
        pkt.setEntityId(ghast);
        event.markForReEncode(true);
      }
    } else {
      WrapperPlayClientInteractEntity pkt = new WrapperPlayClientInteractEntity(event);
      Integer ghast = own.get(pkt.getEntityId());
      if (ghast != null) {
        pkt.setEntityId(ghast);
        event.markForReEncode(true);
      }
    }
  }
}
