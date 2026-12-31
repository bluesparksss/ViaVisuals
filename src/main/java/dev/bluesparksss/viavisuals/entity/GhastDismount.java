package dev.bluesparksss.viavisuals.entity;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;

public final class GhastDismount implements Listener {

  private final EntityProxies proxies;

  public GhastDismount(EntityProxies proxies) {
    this.proxies = proxies;
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDismount(EntityDismountEvent event) {
    if (event.getEntity() instanceof Player player) {
      proxies.landing(player, event.getDismounted());
    }
  }
}
