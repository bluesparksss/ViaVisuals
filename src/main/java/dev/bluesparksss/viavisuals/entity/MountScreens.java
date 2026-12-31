package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenHorseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import net.kyori.adventure.text.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// the client opens a mount screen only for an entity that is a horse to it
final class MountScreens extends PacketListenerAbstract {

  private static final byte INVISIBLE = 0x20;
  private static final byte TAMED = 2;
  private static final double DEPTH = 8.0;
  private static final int FLAGS = 0;
  private static final int NAME = 2;
  private static final int SILENT = 4;
  private static final int NO_GRAVITY = 5;

  private final Map<UUID, Integer> open = new ConcurrentHashMap<>();

  MountScreens() {
    super(PacketListenerPriority.LOW);
  }

  void open(PacketSendEvent event, String type, Component title, double[] at) {
    User user = event.getUser();
    close(user);
    WrapperPlayServerOpenHorseWindow pkt = new WrapperPlayServerOpenHorseWindow(event);
    int id = ProxyEntities.nextId();
    boolean armor = RideSim.Kind.of(type) == RideSim.Kind.NAUTILUS;
    ProxyEntities.sendOne(user, new WrapperPlayServerSpawnEntity(id, Optional.of(UUID.randomUUID()),
        armor ? EntityTypes.HORSE : EntityTypes.DONKEY, new Vector3d(at[0], at[1] - DEPTH, at[2]), 0f, 0f, 0f, 0, Optional.empty()));
    ProxyEntities.sendOne(user, new WrapperPlayServerEntityMetadata(id, List.of(
        new EntityData<>(FLAGS, EntityDataTypes.BYTE, INVISIBLE),
        new EntityData<>(NAME, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.of(title)),
        new EntityData<>(SILENT, EntityDataTypes.BOOLEAN, true),
        new EntityData<>(NO_GRAVITY, EntityDataTypes.BOOLEAN, true),
        new EntityData<>(MobSeats.HORSE_FLAGS, EntityDataTypes.BYTE, TAMED))));
    open.put(user.getUUID(), id);
    pkt.setEntityId(id);
    event.markForReEncode(true);
  }

  private void close(User user) {
    Integer id = user.getUUID() == null ? null : open.remove(user.getUUID());
    if (id != null) {
      ProxyEntities.sendOne(user, ProxyEntities.destroy(id));
    }
  }

  void forget(UUID viewer, User user) {
    if (user == null) {
      open.remove(viewer);
    } else {
      close(user);
    }
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if ((event.getPacketType() == PacketType.Play.Server.CLOSE_WINDOW || event.getPacketType() == PacketType.Play.Server.OPEN_WINDOW)
        && event.getUser().getUUID() != null && open.containsKey(event.getUser().getUUID())) {
      event.getTasksAfterSend().add(() -> close(event.getUser()));
    }
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    if (event.getPacketType() == PacketType.Play.Client.CLOSE_WINDOW) {
      close(event.getUser());
    }
  }
}
