package dev.bluesparksss.viavisuals.item;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.version.VersionManager;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class ThrownItems extends PacketListenerAbstract {

  private static final Set<String> THROWN = Set.of("ice_ball");
  private static final int ITEM_INDEX = 8;

  private final ItemTranslator xlat;

  public ThrownItems(ItemTranslator xlat) {
    this.xlat = xlat;
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() != PacketType.Play.Server.SPAWN_ENTITY) {
      return;
    }
    Player player = event.getPlayer();
    if (player == null) {
      return;
    }
    Optional<ProtocolVersion> client = VersionManager.tryGetVisualVersion(player);
    if (client.isEmpty()) {
      return;
    }
    WrapperPlayServerSpawnEntity pkt = new WrapperPlayServerSpawnEntity(event);
    String id = pkt.getEntityType().getName().getKey();
    if (!THROWN.contains(id) || RegistrySince.get().isNative(RegistrySince.Kind.ENTITY, id, client.get())) {
      return;
    }
    Material mat = Material.matchMaterial(id);
    ItemStack shown = mat == null ? null : xlat.toClient(new ItemStack(mat), client.get());
    if (shown == null) {
      return;
    }
    int entId = pkt.getEntityId();
    User user = event.getUser();
    event.getTasksAfterSend().add(() -> user.sendPacket(new WrapperPlayServerEntityMetadata(entId, List.of(
        new EntityData<>(ITEM_INDEX, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(shown))))));
  }
}
