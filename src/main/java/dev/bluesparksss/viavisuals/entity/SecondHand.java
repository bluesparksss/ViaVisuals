package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A client that does not know a mob never sees that its click worked. It goes on with the same click: it uses the item
 * and then tries the other hand. These packets wait here until the server handled the first one.
 */
public final class SecondHand extends PacketListenerAbstract implements Listener {

  private static final long SAME_CLICK_MS = 100;
  private static final int MAX_WAIT_TICKS = 3;

  private static final class Click {
    final int mob;
    final long at = System.currentTimeMillis();
    final List<PacketWrapper<?>> held = new ArrayList<>();
    boolean closed;
    boolean usedItem;
    volatile Entity target;
    volatile MobUse.Snapshot before;

    Click(int mob) {
      this.mob = mob;
    }
  }

  private final JavaPlugin plugin;
  private final EntityProxies proxies;
  private final MobUse use;
  private final Map<UUID, Click> clicks = new ConcurrentHashMap<>();

  public SecondHand(JavaPlugin plugin, EntityProxies proxies, MobUse use) {
    super(PacketListenerPriority.LOWEST);
    this.plugin = plugin;
    this.proxies = proxies;
    this.use = use;
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    var type = event.getPacketType();
    UUID viewer = event.getUser().getUUID();
    if (viewer == null) {
      return;
    }
    if (type == PacketType.Play.Client.HELD_ITEM_CHANGE || type == PacketType.Play.Client.PLAYER_DIGGING) {
      Click click = clicks.get(viewer);
      if (click != null) {
        follow(event, click);
      }
      return;
    }
    if (type != PacketType.Play.Client.INTERACT_ENTITY && type != PacketType.Play.Client.USE_ITEM) {
      return;
    }
    if (type == PacketType.Play.Client.USE_ITEM) {
      Click click = clicks.get(viewer);
      if (click != null) {
        WrapperPlayClientUseItem used = new WrapperPlayClientUseItem(event);
        hold(event, click, new WrapperPlayClientUseItem(used.getHand(), used.getSequence(), used.getYaw(), used.getPitch()));
      }
      return;
    }
    WrapperPlayClientInteractEntity pkt = new WrapperPlayClientInteractEntity(event);
    if (pkt.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
      return;
    }
    int mob = pkt.getEntityId();
    Click click = clicks.get(viewer);
    if (pkt.getHand() == InteractionHand.OFF_HAND) {
      if (click != null && click.mob == mob) {
        WrapperPlayClientInteractEntity again = new WrapperPlayClientInteractEntity(mob, InteractionHand.OFF_HAND, Vector3d.zero(), false);
        again.copy(pkt);
        hold(event, click, again);
      }
      return;
    }
    boolean same = click != null && click.mob == mob && !click.closed && System.currentTimeMillis() - click.at <= SAME_CLICK_MS;
    if (same || !(event.getPlayer() instanceof Player player) || !proxies.lacksType(viewer, mob)
        || proxies.boxes().isBoxed(viewer, mob)) {
      return;
    }
    Click fresh = new Click(mob);
    clicks.put(viewer, fresh);
    Bukkit.getScheduler().runTaskLater(plugin, () -> decide(player, fresh, 1), 1L);
  }

  /** A slot change or a release may not overtake the use before it. */
  private static void follow(PacketReceiveEvent event, Click click) {
    PacketWrapper<?> packet;
    if (event.getPacketType() == PacketType.Play.Client.HELD_ITEM_CHANGE) {
      packet = new WrapperPlayClientHeldItemChange(new WrapperPlayClientHeldItemChange(event).getSlot());
    } else {
      WrapperPlayClientPlayerDigging pkt = new WrapperPlayClientPlayerDigging(event);
      if (pkt.getAction() != DiggingAction.RELEASE_USE_ITEM && pkt.getAction() != DiggingAction.SWAP_ITEM_WITH_OFFHAND) {
        return;
      }
      packet = new WrapperPlayClientPlayerDigging(pkt.getAction(), Vector3i.zero(), pkt.getBlockFace(), pkt.getSequence());
    }
    synchronized (click) {
      if (!click.closed && !click.held.isEmpty()) {
        click.held.add(packet);
        event.setCancelled(true);
      }
    }
  }

  private static void hold(PacketReceiveEvent event, Click click, PacketWrapper<?> packet) {
    synchronized (click) {
      if (click.closed || System.currentTimeMillis() - click.at > SAME_CLICK_MS) {
        return;
      }
      click.held.add(packet);
      click.usedItem |= packet instanceof WrapperPlayClientUseItem;
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onInteract(PlayerInteractEntityEvent event) {
    Click click = clicks.get(event.getPlayer().getUniqueId());
    if (click != null && click.before == null && event.getHand() == EquipmentSlot.HAND
        && event.getRightClicked().getEntityId() == click.mob) {
      click.target = event.getRightClicked();
      click.before = MobUse.snapshot(event.getPlayer(), click.target, EquipmentSlot.HAND);
    }
  }

  private void decide(Player player, Click click, int waited) {
    if (click.before == null && waited < MAX_WAIT_TICKS && player.isOnline()) {
      Bukkit.getScheduler().runTaskLater(plugin, () -> decide(player, click, waited + 1), 1L);
      return;
    }
    List<PacketWrapper<?>> held;
    synchronized (click) {
      click.closed = true;
      held = List.copyOf(click.held);
      click.held.clear();
    }
    clicks.remove(player.getUniqueId(), click);
    User user = player.isOnline() ? PacketEvents.getAPI().getPlayerManager().getUser(player) : null;
    boolean worked = click.before != null && (use.justOpened(player)
        || !click.before.sameAs(MobUse.snapshot(player, click.target, EquipmentSlot.HAND)));
    List<PacketWrapper<?>> again = held.stream().filter(pkt -> !worked || !isUse(pkt)).toList();
    if (user != null && !again.isEmpty()) {
      ChannelHelper.runInEventLoop(user.getChannel(), () -> again.forEach(user::receivePacket));
    }
    if (user != null && worked) {
      MobUse.swing(player, EquipmentSlot.HAND);
      if (click.usedItem) {
        player.updateInventory();
      }
    }
  }

  private static boolean isUse(PacketWrapper<?> packet) {
    return packet instanceof WrapperPlayClientUseItem || packet instanceof WrapperPlayClientInteractEntity;
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    clicks.remove(event.getPlayer().getUniqueId());
  }
}
