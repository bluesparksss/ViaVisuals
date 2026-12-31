package dev.bluesparksss.viavisuals.mechanics;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import dev.bluesparksss.viavisuals.item.ItemCatalog;
import dev.bluesparksss.viavisuals.item.ItemTranslator;
import dev.bluesparksss.viavisuals.version.VersionManager;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The sweep of a brush for clients without one: a cooldown on its proxy for the holder, a model per sweep for others. */
public final class BrushPoses {

  private static final Material BRUSH = Material.matchMaterial("brush");
  private static final double RANGE_SQUARED = 64 * 64;

  private record Stroke(boolean offHand, int since, int sweep) {
  }

  private final ItemTranslator xlat;
  private final ItemCatalog.ItemEntry brush;
  private final Map<UUID, Stroke> strokes = new HashMap<>();
  private int now;

  public BrushPoses(JavaPlugin plugin, ItemTranslator xlat, ItemCatalog catalog) {
    this.xlat = xlat;
    this.brush = BRUSH == null ? null : catalog.entry(BRUSH).filter(ent -> ent.brush() != null).orElse(null);
    if (brush != null) {
      Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }
  }

  private void tick() {
    now++;
    for (Player player : Bukkit.getOnlinePlayers()) {
      if (player.isHandRaised() && player.getActiveItem().getType() == BRUSH) {
        sweep(player);
      }
    }
    for (Iterator<Map.Entry<UUID, Stroke>> it = strokes.entrySet().iterator(); it.hasNext(); ) {
      Map.Entry<UUID, Stroke> ent = it.next();
      Player player = Bukkit.getPlayer(ent.getKey());
      if (player != null && player.isHandRaised() && player.getActiveItem().getType() == BRUSH) {
        continue;
      }
      it.remove();
      if (player != null) {
        cool(player, 0);
        show(player, ent.getValue().offHand(), -1);
      }
    }
  }

  private void sweep(Player player) {
    ItemCatalog.BrushSpec spec = brush.brush();
    boolean offHand = player.getHandRaised() == org.bukkit.inventory.EquipmentSlot.OFF_HAND;
    Stroke prev = strokes.get(player.getUniqueId());
    boolean fresh = prev == null || prev.offHand() != offHand || now - prev.since() >= spec.ticks();
    int since = fresh ? now : prev.since();
    if (fresh) {
      cool(player, spec.ticks());
      if (prev != null && prev.offHand() != offHand) {
        show(player, prev.offHand(), -1);
      }
    }
    int sweep = spec.sweepAt(spec.ticks() - (now - since));
    if (fresh || prev.sweep() != sweep) {
      show(player, offHand, spec.seenCmd() + sweep);
      strokes.put(player.getUniqueId(), new Stroke(offHand, since, sweep));
    }
  }

  private boolean needsPoses(Player player) {
    return VersionManager.tryGetVisualVersion(player).filter(version -> !ItemCatalog.isNative(brush, version)).isPresent();
  }

  private void cool(Player player, int ticks) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user != null && needsPoses(player)) {
      user.sendPacketSilently(new WrapperPlayServerSetCooldown(ItemTypes.WARPED_FUNGUS_ON_A_STICK, ticks));
    }
  }

  /** @param cmd the model of the sweep, or -1 for the brush at rest */
  private void show(Player player, boolean offHand, int cmd) {
    ItemStack held = offHand ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
    if (held.getType() != BRUSH) {
      return;
    }
    WrapperPlayServerEntityEquipment pkt = null;
    for (Player viewer : player.getWorld().getPlayers()) {
      if (viewer == player || viewer.getLocation().distanceSquared(player.getLocation()) > RANGE_SQUARED || !needsPoses(viewer)) {
        continue;
      }
      User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
      if (user == null) {
        continue;
      }
      if (pkt == null) {
        ItemStack stk = xlat.toClient(held, VersionManager.tryGetVisualVersion(viewer).orElseThrow(), ItemTranslator.Context.HELD);
        if (cmd > 0) {
          var meta = stk.getItemMeta();
          meta.setCustomModelData(cmd);
          stk.setItemMeta(meta);
        }
        pkt = new WrapperPlayServerEntityEquipment(player.getEntityId(), List.of(new Equipment(
            offHand ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(stk))));
      }
      user.sendPacketSilently(pkt);
    }
  }
}
