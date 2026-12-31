package dev.bluesparksss.viavisuals.mechanics.spear;

import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.ComplexEntityPart;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Vehicle;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** The attack range of a spear (AttackRange of the vanilla spears), which clients without spears do not look for. */
final class SpearReach {

  private static final double MIN = 2.0;
  private static final double MAX = 4.5;
  private static final double MAX_CREATIVE = 6.5;
  private static final double MARGIN = 0.125;

  private SpearReach() {
  }

  /** What a client with spears would have under its crosshair. {@code moved}: the last step of the player. */
  static Entity target(Player player, Vector moved) {
    Location eye = player.getEyeLocation();
    Vector from = eye.toVector();
    Vector look = eye.getDirection();
    double max = (player.getGameMode() == GameMode.CREATIVE ? MAX_CREATIVE : MAX) + Math.max(0, moved.dot(look));
    RayTraceResult block = player.getWorld().rayTraceBlocks(eye, look, max, FluidCollisionMode.NEVER, false);
    if (block != null) {
      max = block.getHitPosition().distance(from);
    }
    if (max <= MIN) {
      return null;
    }
    Vector start = from.clone().add(look.clone().multiply(MIN));
    Vector end = from.clone().add(look.clone().multiply(max));
    Entity best = null;
    double nearest = Double.MAX_VALUE;
    for (Entity ent : player.getWorld().getNearbyEntities(BoundingBox.of(start, end).expand(1), ent -> attackable(player, ent))) {
      BoundingBox box = ent.getBoundingBox().expand(MARGIN);
      RayTraceResult hit = box.contains(start) ? null : box.rayTrace(start, look, max - MIN);
      double dist = box.contains(start) ? 0 : hit == null ? Double.MAX_VALUE : hit.getHitPosition().distance(start);
      if (dist < nearest) {
        nearest = dist;
        best = ent;
      }
    }
    return best;
  }

  private static boolean attackable(Player player, Entity ent) {
    if (ent == player || ent.isDead() || !player.canSee(ent) || ent.getPassengers().contains(player)
        || player.getPassengers().contains(ent)) {
      return false;
    }
    if (ent instanceof ArmorStand stand) {
      return !stand.isMarker();
    }
    if (ent instanceof Player other) {
      return other.getGameMode() != GameMode.SPECTATOR;
    }
    return ent instanceof LivingEntity || ent instanceof Vehicle || ent instanceof Hanging || ent instanceof EnderCrystal
        || ent instanceof ComplexEntityPart || ent instanceof LargeFireball || ent instanceof Interaction;
  }

  /** Is there something in the hotbar that is worth a change right after aiming with the spear? */
  static boolean weaponInHotbar(Player player) {
    for (int slot = 0; slot < 9; slot++) {
      ItemStack stk = player.getInventory().getItem(slot);
      if (stk == null) {
        continue;
      }
      String name = stk.getType().name();
      if (name.endsWith("_SWORD") || name.endsWith("_AXE") || name.equals("MACE") || stk.getType() == Material.TRIDENT
          || !name.endsWith("_SPEAR") && stk.hasItemMeta() && stk.getItemMeta().hasEnchants()) {
        return true;
      }
    }
    return false;
  }
}
