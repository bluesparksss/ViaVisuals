package dev.bluesparksss.viavisuals.mechanics.spear;

import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.protocol.sound.SoundCategory;
import com.github.retrooper.packetevents.protocol.sound.StaticSound;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAnimation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPunch;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSwingAnimation;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.hud.AttackIndicator;
import dev.bluesparksss.viavisuals.item.ItemCatalog;
import dev.bluesparksss.viavisuals.item.ItemTranslator;
import dev.bluesparksss.viavisuals.listener.ItemPacketListener;
import dev.bluesparksss.viavisuals.mechanics.UseHoldSupport;
import dev.bluesparksss.viavisuals.version.VersionManager;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;

public final class SpearSupport extends PacketListenerAbstract implements ItemPacketListener.HandContext, org.bukkit.event.Listener {

  public static final ProtocolVersion NATIVE_SPEARS = ProtocolVersion.v1_21_11;
  private static final int SWITCH_ANIMATION_TICKS = 6;
  private static final int JAB_SETTLED_TICKS = 2;
  private static final int MAX_PING_TICKS = 3;
  private static final long CHARGE_CLICK_MS = 250;
  private static final int WEAR_IDLE_TICKS = 30;
  private static final int WEAR_BAR_STEPS = 13;
  private static final int AFTER_SPEAR_TICKS = 200;
  private static final int CHARGE_HIT = 2;
  private static final int CHARGE_HIT_TICKS = 10;
  /** Height of the held item per tick after a charge hit, for clients that cannot swap the pose. */
  private static final float[] HIT_HEIGHT = {1, 1, 0.62f, 0.6f, 0.62f, 0.68f, 0.76f, 0.85f, 0.93f, 0.98f};
  private static final int LIVING_FLAGS = 8;
  private static final int USING_ITEM = 0x01;
  private static final int USING_OFF_HAND = 0x02;
  private static final long USE_SWING_MS = 120;
  private static final long LATE_SLOT_MS = 80;
  /** One client tick and a little for the connection. */
  private static final long HELD_JAB_MS = 65;
  private static final long SAME_CLICK_NANOS = 25_000_000L;
  private static final long SWING_STREAK_TICKS = 3;
  private static final long DIG_SWING_TICKS = 4;
  private static final long TICK_NANOS = 50_000_000L;
  private static final long BEAT_SLACK_NANOS = 300_000L;
  private static final long TICK_NEAR_NANOS = 46_000_000L;
  private static final long TICK_LATE_NANOS = 58_000_000L;
  private static final int OFF_HAND_SLOT = 40;
  private static final int OFF_HAND_WINDOW_SLOT = 45;

  private final JavaPlugin plugin;
  private final ItemTranslator xlat;
  private final UseHoldSupport useHold;
  private final Map<UUID, Integer> lastSpear = new ConcurrentHashMap<>();
  private final Predicate<UUID> packLoaded;

  private record Shown(int windowSlot, ItemStack stack) {
  }

  /** start: server tick of the click. The animation follows only the click, the server alone decides about the hit. */
  private record Jab(int start, int length, ItemCatalog.SpearSpec spec, Material type, int slot) {
  }

  /** early: the spear is still recharging, so only a change to another item makes something of the click. */
  private record HeldJab(PacketWrapper<?> swing, boolean early) {
  }

  private record Playing(boolean jab, int start, boolean offHand, Material type) {
  }

  private record Charge(int frame, boolean offHand, Material type, boolean armUp) {
  }

  private final Map<UUID, Charge> charging = new ConcurrentHashMap<>();
  private final Map<Integer, UUID> byEntityId = new ConcurrentHashMap<>();
  private final Map<UUID, long[]> swapped = new ConcurrentHashMap<>();
  private final Map<UUID, Long> handSwap = new ConcurrentHashMap<>();
  private final Map<UUID, Long> clicked = new ConcurrentHashMap<>();
  private volatile long tickStart;
  private volatile long tickBeat;
  private final Map<UUID, Long> hit = new ConcurrentHashMap<>();
  private final java.util.Set<UUID> tooEarly = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Long> digging = new ConcurrentHashMap<>();
  private final Map<UUID, PacketWrapper<?>> heldSwing = new ConcurrentHashMap<>();
  private final Map<UUID, HeldJab> heldJab = new ConcurrentHashMap<>();
  private final java.util.Set<UUID> farTarget = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Long> fromSpear = new ConcurrentHashMap<>();
  private final java.util.Set<UUID> reaching = ConcurrentHashMap.newKeySet();
  private final Map<UUID, org.bukkit.util.Vector> lastPlace = new ConcurrentHashMap<>();
  private final Map<UUID, Long> lastSwing = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> switched = new ConcurrentHashMap<>();
  private final Map<UUID, Jab> jabs = new ConcurrentHashMap<>();
  private final Map<UUID, Playing> playing = new ConcurrentHashMap<>();
  private final Map<UUID, Double> attackDelay = new ConcurrentHashMap<>();
  private final SpearHand hand = new SpearHand();
  private final AttackIndicator indicator;
  private final java.util.Set<UUID> indicated = ConcurrentHashMap.newKeySet();
  private final java.util.Set<UUID> cooled = ConcurrentHashMap.newKeySet();
  private final java.util.Set<UUID> posing = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Integer> realCooldown = new ConcurrentHashMap<>();
  private final java.util.Set<UUID> twoSpears = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Integer> acted = new ConcurrentHashMap<>();
  private final Map<Integer, Integer> chargeHits = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> clientAttack = new ConcurrentHashMap<>();
  private final Map<UUID, Shown> mainShown = new ConcurrentHashMap<>();
  private final Map<UUID, Shown> offShown = new ConcurrentHashMap<>();

  public SpearSupport(JavaPlugin plugin, ItemTranslator xlat, UseHoldSupport useHold, Predicate<UUID> packLoaded) {
    super(PacketListenerPriority.HIGH);
    this.plugin = plugin;
    this.xlat = xlat;
    this.useHold = useHold;
    this.packLoaded = packLoaded;
    this.indicator = new AttackIndicator(() -> plugin.getConfig().getBoolean("spears.attack-indicator", true));
    Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
  }

  private static boolean isSpear(ItemStack stk) {
    return stk != null && stk.getType().name().endsWith("_SPEAR");
  }

  private static boolean legacy(Player player) {
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    return proto.isPresent() && proto.get().olderThan(NATIVE_SPEARS);
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    Player player = event.getPlayer();
    if (player == null) {
      return;
    }
    var type = event.getPacketType();
    if (type == PacketType.Play.Client.HELD_ITEM_CHANGE || type == PacketType.Play.Client.ANIMATION
        || type == PacketType.Play.Client.PUNCH || type == PacketType.Play.Client.ATTACK) {
      clientAttack.put(player.getUniqueId(), Bukkit.getCurrentTick());
      trace(player, type.getName());
    }
    if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
      if (legacy(player)) {
        int slot = new WrapperPlayClientHeldItemChange(event).getSlot();
        ItemStack before = held(player);
        ItemStack next = slot >= 0 && slot < 9 ? player.getInventory().getItem(slot) : null;
        swapped.put(player.getUniqueId(), new long[] {slot, System.currentTimeMillis() / 50L});
        digging.remove(player.getUniqueId());
        if (isSpear(before) != isSpear(next)) {
          passTick(player);
        }
        if (isSpear(before) && !isSpear(next)) {
          fromSpear.put(player.getUniqueId(), System.nanoTime());
        }
        lateSlot(player, isSpear(next));
      }
      return;
    }
    boolean candidate = type == PacketType.Play.Client.INTERACT_ENTITY || type == PacketType.Play.Client.ANIMATION
        || type == PacketType.Play.Client.PUNCH || type == PacketType.Play.Client.PLAYER_DIGGING
        || type == PacketType.Play.Client.ATTACK;
    if (!candidate) {
      return;
    }
    if (!legacy(player)) {
      if (type == PacketType.Play.Client.PLAYER_DIGGING
          && new WrapperPlayClientPlayerDigging(event).getAction() == DiggingAction.STAB) {
        startJab(player);
      }
      return;
    }
    UUID id = player.getUniqueId();
    long now = System.currentTimeMillis() / 50L;
    releaseSwing(player);
    releaseJab(player);
    Long left = fromSpear.remove(id);
    if (type == PacketType.Play.Client.ATTACK) {
      hit.put(id, now);
    } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
      WrapperPlayClientInteractEntity pkt = new WrapperPlayClientInteractEntity(event);
      if (pkt.getAction() != WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
        return;
      }
      hit.put(id, now);
      if (maySpear(player)) {
        if (isSpear(held(player)) && (!swapInFlight(id, now) || RegistrySince.serverVersion().olderThan(ProtocolVersion.v26_1))) {
          event.setCancelled(true);
        }
        clicked.put(id, now);
        stab(player);
      }
    } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
      WrapperPlayClientPlayerDigging pkt = new WrapperPlayClientPlayerDigging(event);
      DiggingAction action = pkt.getAction();
      if (action == DiggingAction.SWAP_ITEM_WITH_OFFHAND) {
        handSwap.put(id, now);
        digging.remove(id);
        return;
      }
      if (action != DiggingAction.START_DIGGING && action != DiggingAction.FINISHED_DIGGING
          && action != DiggingAction.CANCELLED_DIGGING) {
        return;
      }
      digging.remove(id);
      if (!isSpear(held(player))) {
        if (action == DiggingAction.START_DIGGING && left != null && System.nanoTime() - left < SAME_CLICK_NANOS) {
          reaching.add(id);
        }
        return;
      }
      event.setCancelled(true);
      if (action == DiggingAction.START_DIGGING) {
        clicked.put(id, now);
        digging.put(id, now);
        stab(player);
      }
      if (action != DiggingAction.CANCELLED_DIGGING) {
        restore(player, pkt.getBlockPosition(), pkt.getSequence());
      }
    } else {
      Long prev = lastSwing.put(id, now);
      Long click = clicked.remove(id);
      Long struck = hit.remove(id);
      if (click != null && now - click <= 1) {
        if (tooEarly.contains(id)) {
          event.setCancelled(true);
        }
        return;
      }
      // a held button keeps swinging, but nobody tells when a block that broke at once ends the dig
      Long dig = digging.get(id);
      if (dig != null && now - dig <= DIG_SWING_TICKS) {
        digging.replace(id, dig, now);
        event.setCancelled(true);
        return;
      }
      if (!maySpear(player)) {
        if ((struck == null || now - struck > 1) && (prev == null || now - prev > SWING_STREAK_TICKS)
            && spearInHotbar(player)) {
          holdSwing(event, player);
        }
        return;
      }
      if (!player.isHandRaised() && !useHold.usedWithin(id, USE_SWING_MS)) {
        if (farTarget.contains(id) && isSpear(held(player)) && !swapInFlight(id, now) && holdJab(event, player)) {
          return;
        }
        stab(player);
        if (tooEarly.contains(id)) {
          event.setCancelled(true);
        }
      }
    }
  }

  private static boolean spearInHotbar(Player player) {
    for (int slot = 0; slot < 9; slot++) {
      if (isSpear(player.getInventory().getItem(slot))) {
        return true;
      }
    }
    return false;
  }

  private static PacketWrapper<?> mainSwing(PacketReceiveEvent event) {
    if (event.getPacketType() == PacketType.Play.Client.PUNCH) {
      return new WrapperPlayClientPunch();
    }
    InteractionHand hand = new WrapperPlayClientAnimation(event).getHand();
    return hand == InteractionHand.MAIN_HAND ? new WrapperPlayClientAnimation(hand) : null;
  }

  /**
   * Clients before 1.20.5 look for a target up to three blocks away, and send the slot of a click into the air one tick
   * after it. When something stands in the reach of the spear, the jab waits for that slot: a client with spears would hit
   * the target with the new item.
   */
  private boolean holdJab(PacketReceiveEvent event, Player player) {
    PacketWrapper<?> swing = !SWAP_RESETS_ATTACK && SpearReach.weaponInHotbar(player) ? mainSwing(event) : null;
    if (swing == null) {
      return false;
    }
    UUID id = player.getUniqueId();
    HeldJab jab = new HeldJab(swing, tooEarly(player, 0));
    event.setCancelled(true);
    if (!jab.early()) {
      startJab(player);
    }
    heldJab.put(id, jab);
    Object channel = event.getChannel();
    CompletableFuture.delayedExecutor(HELD_JAB_MS, TimeUnit.MILLISECONDS)
        .execute(() -> ChannelHelper.runInEventLoop(channel, () -> {
          if (heldJab.get(id) == jab && player.isOnline()) {
            releaseJab(player);
          }
        }));
    return true;
  }

  private void releaseJab(Player player) {
    HeldJab jab = heldJab.remove(player.getUniqueId());
    if (jab != null && !jab.early()) {
      sendStab(player);
      PacketEvents.getAPI().getPlayerManager().receivePacketSilently(player, jab.swing());
    }
  }

  private void holdSwing(PacketReceiveEvent event, Player player) {
    PacketWrapper<?> swing = mainSwing(event);
    if (swing == null) {
      return;
    }
    event.setCancelled(true);
    UUID id = player.getUniqueId();
    heldSwing.put(id, swing);
    Object channel = event.getChannel();
    CompletableFuture.delayedExecutor(LATE_SLOT_MS, TimeUnit.MILLISECONDS)
        .execute(() -> ChannelHelper.runInEventLoop(channel, () -> {
          if (heldSwing.remove(id, swing) && player.isOnline()) {
            PacketEvents.getAPI().getPlayerManager().receivePacketSilently(player, swing);
          }
        }));
  }

  private void releaseSwing(Player player) {
    PacketWrapper<?> swing = heldSwing.remove(player.getUniqueId());
    if (swing != null) {
      PacketEvents.getAPI().getPlayerManager().receivePacketSilently(player, swing);
    }
  }

  @EventHandler
  public void onTickStart(ServerTickStartEvent ev) {
    long now = System.nanoTime();
    long due = tickBeat + TICK_NANOS + BEAT_SLACK_NANOS;
    tickBeat = now < due || now - due > TICK_NANOS ? now : due;
    tickStart = now;
  }

  /**
   * The server resets the attack when a tick starts between a slot change and the click behind it. A tick can start late
   * without moving the ones after it, so the next one is expected from the beat and not from the last start.
   */
  private void passTick(Player player) {
    long tick = tickStart;
    long beat = tickBeat;
    long since = System.nanoTime() - beat;
    if (SWAP_RESETS_ATTACK || since < TICK_NEAR_NANOS || since > TICK_LATE_NANOS) {
      return;
    }
    while (tickStart == tick && System.nanoTime() - beat < TICK_LATE_NANOS) {
      LockSupport.parkNanos(100_000L);
    }
    if (plugin.getConfig().getBoolean("debug.spear", false)) {
      plugin.getLogger().info("spear slot of " + player.getName() + " waited for the tick" + (tickStart == tick ? ", too late" : ""));
    }
  }

  private void lateSlot(Player player, boolean spear) {
    UUID id = player.getUniqueId();
    Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(player);
    HeldJab jab = heldJab.remove(id);
    if (!spear) {
      releaseSwing(player);
      if (jab != null) {
        fromSpear.remove(id);
        ChannelHelper.runInEventLoop(channel, () -> {
          reaching.add(id);
          PacketEvents.getAPI().getPlayerManager().receivePacketSilently(player, jab.swing());
        });
      }
    } else if (heldSwing.remove(id) != null || jab != null) {
      ChannelHelper.runInEventLoop(channel, () -> stab(player, 1));
    }
  }

  /** The hit of a client with spears that aimed with the spear and changed to another item in the tick of the click. */
  private boolean reach(Player player) {
    if (!reaching.remove(player.getUniqueId()) || SWAP_RESETS_ATTACK || isSpear(player.getInventory().getItemInMainHand())) {
      return false;
    }
    org.bukkit.entity.Entity target = SpearReach.target(player, lastStep(player));
    if (plugin.getConfig().getBoolean("debug.spear", false)) {
      plugin.getLogger().info("spear reach of " + player.getName() + " hits " + (target == null ? "nothing" : target.getType()));
    }
    if (target == null) {
      return false;
    }
    player.attack(target);
    return true;
  }

  private org.bukkit.util.Vector lastStep(Player player) {
    org.bukkit.util.Vector prev = lastPlace.get(player.getUniqueId());
    org.bukkit.util.Vector step = prev == null ? new org.bukkit.util.Vector() : player.getLocation().toVector().subtract(prev);
    return step.lengthSquared() > 4 ? new org.bukkit.util.Vector() : step;
  }

  private static boolean looksOnlyNear(Player player) {
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    return proto.isPresent() && proto.get().olderThan(SpearHand.RANGE_ATTRIBUTE);
  }

  @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
  public void onSwing(org.bukkit.event.player.PlayerAnimationEvent event) {
    reach(event.getPlayer());
  }

  private boolean maySpear(Player player) {
    if (isSpear(player.getInventory().getItemInMainHand()) || isSpear(held(player))) {
      return true;
    }
    Long swap = handSwap.get(player.getUniqueId());
    return swap != null && System.currentTimeMillis() / 50L - swap <= 2
        && isSpear(player.getInventory().getItemInOffHand());
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() == PacketType.Play.Server.ENTITY_ANIMATION
        || event.getPacketType() == PacketType.Play.Server.SWING_ANIMATION) {
      hideArmSwing(event);
      return;
    }
    if (event.getPacketType() == PacketType.Play.Server.ENTITY_STATUS) {
      chargeHit(event);
      return;
    }
    if (event.getPacketType() != PacketType.Play.Server.ENTITY_METADATA) {
      return;
    }
    Player player = event.getPlayer();
    if (player == null || !legacy(player)) {
      return;
    }
    WrapperPlayServerEntityMetadata pkt = new WrapperPlayServerEntityMetadata(event);
    if (pkt.getEntityId() != player.getEntityId()) {
      return;
    }
    List<EntityData<?>> meta = pkt.getEntityMetadata();
    for (int i = 0; i < meta.size(); i++) {
      EntityData<?> data = meta.get(i);
      if (data.getIndex() != LIVING_FLAGS || !(data.getValue() instanceof Byte flags) || (flags & USING_ITEM) == 0) {
        continue;
      }
      ItemStack used = (flags & USING_OFF_HAND) != 0
          ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
      if (isSpear(used)) {
        meta.set(i, new EntityData<>(LIVING_FLAGS, EntityDataTypes.BYTE, (byte) (flags & ~(USING_ITEM | USING_OFF_HAND))));
        event.markForReEncode(true);
      }
    }
  }

  private boolean swapInFlight(UUID id, long now) {
    long[] swap = swapped.get(id);
    Long hand = handSwap.get(id);
    return swap != null && now - swap[1] <= 2 || hand != null && now - hand <= 2;
  }

  private ItemStack held(Player player) {
    UUID id = player.getUniqueId();
    long now = System.currentTimeMillis() / 50L;
    long[] swap = swapped.get(id);
    if (swap != null && now - swap[1] > 2) {
      swapped.remove(id);
      swap = null;
    }
    Long hand = handSwap.get(id);
    if (hand != null && now - hand > 2) {
      handSwap.remove(id);
      hand = null;
    }
    if (swap != null && swap[0] >= 0 && swap[0] <= 8 && (hand == null || hand < swap[1])) {
      return player.getInventory().getItem((int) swap[0]);
    }
    return hand != null ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
  }

  private void restore(Player player, Vector3i pos, int seq) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user != null && seq > 0) {
      user.sendPacket(new WrapperPlayServerAcknowledgeBlockChanges(seq));
    }
    Bukkit.getScheduler().runTask(plugin, () -> {
      if (player.isOnline() && player.getWorld().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
        Block block = player.getWorld().getBlockAt(pos.getX(), pos.getY(), pos.getZ());
        player.sendBlockChange(block.getLocation(), block.getBlockData());
      }
    });
  }

  @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
  public void onClickBlock(org.bukkit.event.player.PlayerInteractEvent event) {
    if (event.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK && reach(event.getPlayer())) {
      event.setCancelled(true);
      return;
    }
    if (event.getAction() == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK && legacy(event.getPlayer())
        && isSpear(event.getPlayer().getInventory().getItemInMainHand())) {
      event.setCancelled(true);
    }
  }

  @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
  public void onBreak(org.bukkit.event.block.BlockBreakEvent event) {
    if (legacy(event.getPlayer()) && isSpear(event.getPlayer().getInventory().getItemInMainHand())) {
      event.setCancelled(true);
    }
  }

  /** Clients with spears push the spear back and play the sound themselves; before 1.19.4 the same status means "hurt". */
  private void chargeHit(PacketSendEvent event) {
    if (RegistrySince.serverVersion().olderThan(NATIVE_SPEARS)) {
      return;
    }
    WrapperPlayServerEntityStatus pkt = new WrapperPlayServerEntityStatus(event);
    if (pkt.getStatus() != CHARGE_HIT) {
      return;
    }
    int now = Bukkit.getCurrentTick();
    int entityId = pkt.getEntityId();
    int since = chargeHits.merge(entityId, now, (prev, tick) -> tick - prev > CHARGE_HIT_TICKS ? tick : prev);
    Player viewer = event.getPlayer();
    if (viewer == null || !legacy(viewer)) {
      return;
    }
    event.setCancelled(true);
    if (since == now) {
      UUID id = byEntityId.get(entityId);
      Charge charge = id == null ? null : charging.get(id);
      Bukkit.getScheduler().runTask(plugin, () -> {
        var entity = viewer.isOnline() ? SpigotConversionUtil.getEntityById(viewer.getWorld(), entityId) : null;
        if (entity != null) {
          play(viewer, entity.getLocation(), "hit", charge == null ? null : charge.type(), entity instanceof Player);
        }
      });
    }
  }

  /** Sounds that clients with spears play by themselves. */
  private static void play(Player viewer, org.bukkit.Location at, String kind, Material spear, boolean byPlayer) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
    if (user != null) {
      String key = (spear != null && spear.name().startsWith("WOODEN") ? "item.spear_wood." : "item.spear.") + kind;
      user.sendPacket(new WrapperPlayServerSoundEffect(new StaticSound(ResourceLocation.minecraft(key), null),
          byPlayer ? SoundCategory.PLAYER : SoundCategory.HOSTILE,
          new Vector3d(at.getX(), at.getY(), at.getZ()), 1, 1));
    }
  }

  /** Old clients only know the sideways swing; the moving spear alone looks closer to the thrust. */
  private void hideArmSwing(PacketSendEvent event) {
    int entityId;
    if (event.getPacketType() == PacketType.Play.Server.SWING_ANIMATION) {
      entityId = new WrapperPlayServerSwingAnimation(event).getEntityId();
    } else {
      WrapperPlayServerEntityAnimation pkt = new WrapperPlayServerEntityAnimation(event);
      if (pkt.getType() != WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM) {
        return;
      }
      entityId = pkt.getEntityId();
    }
    UUID id = byEntityId.get(entityId);
    Player viewer = event.getPlayer();
    if (id != null && jabs.containsKey(id) && viewer != null && legacy(viewer)
        && !oldArmSwing()) {
      event.setCancelled(true);
    }
  }

  private void startJab(Player player) {
    ItemStack spear = held(player);
    if (!isSpear(spear)) {
      return;
    }
    UUID id = player.getUniqueId();
    if (player.isHandRaised() && useHold.usedWithin(id, CHARGE_CLICK_MS)) {
      return;
    }
    ItemCatalog.SpearSpec spec = xlat.catalog().entry(spear.getType()).map(ItemCatalog.ItemEntry::spear).orElse(null);
    boolean swap = swapInFlight(id, System.currentTimeMillis() / 50L);
    if (spec == null || !readyToJab(player, spec, swap)) {
      return;
    }
    int length = spec.jabTicks(spec.attackDurationTicks() - Math.min(MAX_PING_TICKS, Math.round(player.getPing() / 50f)));
    long[] slot = swapped.get(id);
    jabs.put(id, new Jab(Bukkit.getCurrentTick(), length, spec, spear.getType(),
        slot != null && slot[0] >= 0 && slot[0] <= 8 ? (int) slot[0] : player.getInventory().getHeldItemSlot()));
    if (posesByCooldown(player)) {
      sendCooldown(player, length);
    }
  }

  private boolean readyToJab(Player player, ItemCatalog.SpearSpec spec, boolean swap) {
    if (swap) {
      return !SWAP_RESETS_ATTACK;
    }
    return recharged(player, spec);
  }

  private boolean recharged(Player player, ItemCatalog.SpearSpec spec) {
    double delay = attackDelay.getOrDefault(player.getUniqueId(), (double) spec.attackDurationTicks());
    return sinceAttack(player, delay) >= delay;
  }

  /**
   * Clients with spears do not send such a click at all; the server would take the last five ticks of it as a hit. Right
   * after a slot change the item before still sets the pace. {@code late}: ticks between the click and now.
   */
  private boolean tooEarly(Player player, int late) {
    ItemStack spear = held(player);
    if (isSpear(spear) && swapInFlight(player.getUniqueId(), System.currentTimeMillis() / 50L)) {
      return player.getCooledAttackStrength(-late) < 1;
    }
    ItemCatalog.SpearSpec spec = !isSpear(spear) ? null
        : xlat.catalog().entry(spear.getType()).map(ItemCatalog.ItemEntry::spear).orElse(null);
    return spec != null && !recharged(player, spec);
  }

  private static double sinceAttack(Player player, double delay) {
    float scale = player.getAttackCooldown();
    return scale >= 1 ? delay : scale * delay - 0.5;
  }

  /** Paper's default resets the attack at every slot change, so the server refuses a jab right behind one. */
  private static final boolean SWAP_RESETS_ATTACK = swapResetsAttack();

  private static boolean swapResetsAttack() {
    try {
      Class<?> type = Class.forName("io.papermc.paper.configuration.GlobalConfiguration");
      Object unsupported = type.getField("unsupportedSettings").get(type.getMethod("get").invoke(null));
      return unsupported.getClass().getField("updateEquipmentOnPlayerActions").getBoolean(unsupported);
    } catch (ReflectiveOperationException | RuntimeException ex) {
      return false;
    }
  }

  private Jab currentJab(Player player, int now) {
    UUID id = player.getUniqueId();
    Jab jab = jabs.get(id);
    if (jab == null) {
      return null;
    }
    int age = now - jab.start();
    boolean over = age >= jab.length();
    double delay = attackDelay.getOrDefault(id, (double) jab.spec().attackDurationTicks());
    boolean refused = age >= JAB_SETTLED_TICKS && (player.getInventory().getItemInMainHand().getType() != jab.type()
        || player.getInventory().getHeldItemSlot() != jab.slot() || sinceAttack(player, delay) > age + 2);
    if (!over && !refused) {
      return jab;
    }
    if (jabs.remove(id, jab)) {
      if (refused && !over) {
        endCooldown(player);
      }
      if (plugin.getConfig().getBoolean("debug.spear", false)) {
        plugin.getLogger().info("spear jab of " + player.getName() + (over ? " played " : " refused after ") + age + " ticks");
      }
      return null;
    }
    return jabs.get(id);
  }

  private void endCooldown(Player player) {
    Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(player);
    if (channel != null && cooled.contains(player.getUniqueId())) {
      ChannelHelper.runInEventLoop(channel, () -> {
        if (!jabs.containsKey(player.getUniqueId())) {
          sendCooldown(player, 0);
        }
      });
    }
  }

  private void stab(Player player) {
    stab(player, 0);
  }

  private void stab(Player player, int late) {
    if (tooEarly(player, late)) {
      tooEarly.add(player.getUniqueId());
      return;
    }
    tooEarly.remove(player.getUniqueId());
    startJab(player);
    sendStab(player);
  }

  private void trace(Player player, String what) {
    if (plugin.getConfig().getBoolean("debug.spear", false) && lastSpear.containsKey(player.getUniqueId())) {
      plugin.getLogger().info(String.format(java.util.Locale.ROOT, "spear packet %s of %s, tick %d + %.1f ms", what, player.getName(),
          Bukkit.getCurrentTick(), (System.nanoTime() - tickStart) / 1e6));
    }
  }

  private void sendStab(Player player) {
    trace(player, "STAB");
    acted.put(player.getUniqueId(), Bukkit.getCurrentTick());
    if (plugin.getConfig().getBoolean("debug.spear", false)) {
      plugin.getLogger().info("spear stab by " + player.getName() + " cooldown " + player.getAttackCooldown());
    }
    PacketEvents.getAPI().getPlayerManager().receivePacket(player,
        new WrapperPlayClientPlayerDigging(DiggingAction.STAB, new Vector3i(0, 0, 0), BlockFace.DOWN, 0));
  }

  private void tick() {
    int now = Bukkit.getCurrentTick();
    chargeHits.values().removeIf(at -> now - at > CHARGE_HIT_TICKS);
    for (Player player : Bukkit.getOnlinePlayers()) {
      UUID id = player.getUniqueId();
      byEntityId.put(player.getEntityId(), id);
      if (isSpear(player.getInventory().getItemInMainHand()) || isSpear(player.getInventory().getItemInOffHand())) {
        lastSpear.put(id, now);
      } else if (now - lastSpear.getOrDefault(id, now - AFTER_SPEAR_TICKS) >= AFTER_SPEAR_TICKS) {
        lastSpear.remove(id);
        farTarget.remove(id);
        lastPlace.remove(id);
        continue;
      }
      boolean spear = isSpear(player.getInventory().getItemInMainHand()) && !player.isDead()
          && player.getGameMode() != org.bukkit.GameMode.SPECTATOR;
      boolean disguised = spear && legacy(player);
      if (disguised && looksOnlyNear(player) && player.getGameMode() != org.bukkit.GameMode.CREATIVE
          && SpearReach.target(player, lastStep(player)) != null) {
        farTarget.add(id);
      } else {
        farTarget.remove(id);
      }
      lastPlace.put(id, player.getLocation().toVector());
      hand.update(player, disguised);
      keepRealCooldown(player, now);
      if (spear) {
        attackDelay.put(id, 20.0 / player.getAttribute(org.bukkit.attribute.Attribute.ATTACK_SPEED).getValue());
      } else {
        attackDelay.remove(id);
      }
      showRecharge(player, disguised);
      if (spearInBoth(player) ? twoSpears.add(id) : twoSpears.remove(id)) {
        resend(player, OFF_HAND_SLOT);
      }
      Playing prevAnim = playing.get(id);
      Jab jab = currentJab(player, now);
      Charge pose = chargePose(player, now);
      if (disguised && posesByCooldown(player)) {
        int hitTicks = pose == null || pose.offHand() ? 0 : now - chargeHits.getOrDefault(player.getEntityId(), now);
        hand.lower(player, HIT_HEIGHT[hitTicks < HIT_HEIGHT.length ? hitTicks : 0],
            now - clientAttack.getOrDefault(id, now - player.getTicksLived()));
      }
      Playing anim = null;
      if (pose != null) {
        boolean same = prevAnim != null && !prevAnim.jab() && prevAnim.offHand() == pose.offHand() && prevAnim.type() == pose.type();
        int since = now - player.getActiveItemUsedTime();
        if (jab != null && since > jab.start() && jabs.remove(id, jab)) {
          jab = null;
        }
        anim = new Playing(false, same ? prevAnim.start() : now, pose.offHand(), pose.type());
        switched.remove(id);
      }
      if (jab != null) {
        pose = new Charge(jab.spec().jabCmdAt(jab.length(), now - jab.start()), false, jab.type(),
            !oldArmSwing() && jab.spec().armUp(jab.length(), now - jab.start()));
        anim = new Playing(true, jab.start(), false, jab.type());
      }
      if (anim != null) {
        acted.put(id, now);
      }
      Integer last = acted.get(id);
      if (anim == null && last != null && now - last > WEAR_IDLE_TICKS) {
        acted.remove(id);
        showWear(player, false);
        showWear(player, true);
      }
      if (!java.util.Objects.equals(anim, prevAnim)) {
        animationChanged(player, prevAnim, anim);
      }
      Charge prev = pose == null ? charging.remove(id) : charging.put(id, pose);
      if (java.util.Objects.equals(prev, pose)) {
        continue;
      }
      if (prev != null && (pose == null || prev.offHand() != pose.offHand())) {
        pushFrame(player, prev.offHand(), posesByCooldown(player));
      }
      if (pose != null) {
        pushFrame(player, pose.offHand(), posesByCooldown(player));
      }
      boolean up = pose != null && pose.armUp();
      if (up != (prev != null && prev.armUp())) {
        raiseArm(player, up);
      }
    }
  }

  private boolean oldArmSwing() {
    return plugin.getConfig().getBoolean("debug.spear-arm-swing", false);
  }

  /** The using flag of a player with a shield (see heldBy) raises the arm on old clients, like the thrust does. */
  private void raiseArm(Player player, boolean up) {
    int flags = up || player.isHandRaised() ? USING_ITEM : 0;
    if (!up && flags != 0 && player.getHandRaised() == org.bukkit.inventory.EquipmentSlot.OFF_HAND) {
      flags |= USING_OFF_HAND;
    }
    sendToViewers(player, new WrapperPlayServerEntityMetadata(player.getEntityId(),
        List.of(new EntityData<>(LIVING_FLAGS, EntityDataTypes.BYTE, (byte) flags))));
  }

  private static void sendToViewers(Player player, PacketWrapper<?> pkt) {
    forViewers(player, (viewer, user) -> user.sendPacket(pkt));
  }

  private static void forViewers(Player player, java.util.function.BiConsumer<Player, User> action) {
    for (Player viewer : player.getWorld().getPlayers()) {
      if (viewer == player || !legacy(viewer) || viewer.getLocation().distanceSquared(player.getLocation()) > 64 * 64) {
        continue;
      }
      User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
      if (user != null) {
        action.accept(viewer, user);
      }
    }
  }

  private void showRecharge(Player player, boolean disguised) {
    UUID id = player.getUniqueId();
    double delay = attackDelay.getOrDefault(id, 0.0);
    double early = Math.min(MAX_PING_TICKS, Math.round(player.getPing() / 50f));
    float recharged = disguised && delay > 0 && packLoaded.test(id) ? (float) ((sinceAttack(player, delay) + early) / delay) : 1;
    if (recharged < 1) {
      indicated.add(id);
      indicator.show(player, recharged);
    } else if (indicated.remove(id)) {
      indicator.hide(player);
    }
  }

  private Charge chargePose(Player player, int now) {
    ItemStack active = player.isHandRaised() ? player.getActiveItem() : null;
    if (!isSpear(active)) {
      return null;
    }
    int used = player.getActiveItemUsedTime();
    int hitTicks = now - chargeHits.getOrDefault(player.getEntityId(), now);
    return xlat.catalog().entry(active.getType()).filter(ent -> ent.spear() != null)
        .map(ent -> new Charge(ent.spear().recoils(hitTicks) ? ent.spear().recoilCmdAt(used - hitTicks, hitTicks) : ent.spear().frameCmdAt(used),
            player.getHandRaised() == org.bukkit.inventory.EquipmentSlot.OFF_HAND, active.getType(), false)).orElse(null);
  }

  private void animationChanged(Player player, Playing prev, Playing anim) {
    UUID id = player.getUniqueId();
    if (anim == null) {
      playing.remove(id);
    } else {
      playing.put(id, anim);
    }
    boolean charge = anim != null && !anim.jab();
    if (anim != null && legacy(player)) {
      play(player, player.getLocation(), charge ? "use" : "attack", anim.type(), true);
    }
    if (plugin.getConfig().getBoolean("debug.spear", false) && (charge || prev != null && !prev.jab())) {
      plugin.getLogger().info("spear charge of " + player.getName() + (charge ? " started" : " ended") + " in tick "
          + Bukkit.getCurrentTick());
    }
    if (charge && posesByCooldown(player)) {
      xlat.catalog().entry(anim.type()).ifPresent(ent -> sendCooldown(player, ent.spear().chargeTicks()));
    } else if (anim == null && !prev.jab()) {
      endCooldown(player);
    }
  }

  /** Clients without item definitions read the pose from the cooldown of the proxy, their stack stays the same. */
  private static boolean posesByCooldown(Player player) {
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    return proto.isPresent() && proto.get().olderThan(ItemTranslator.ITEM_DEFINITIONS);
  }

  private void sendCooldown(Player player, int ticks) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user == null) {
      return;
    }
    if (ticks > 0) {
      cooled.add(player.getUniqueId());
    } else {
      cooled.remove(player.getUniqueId());
    }
    user.sendPacketSilently(new WrapperPlayServerSetCooldown(ItemTypes.CARROT_ON_A_STICK, ticks));
  }

  /** A cooldown another plugin gave a spear or its proxy waits while a spear is in a hand, and goes on afterwards. */
  private void keepRealCooldown(Player player, int now) {
    UUID id = player.getUniqueId();
    boolean poses = posesByCooldown(player) && !player.isDead()
        && (isSpear(player.getInventory().getItemInMainHand()) || isSpear(player.getInventory().getItemInOffHand()));
    if (!(poses ? posing.add(id) : posing.remove(id))) {
      return;
    }
    int left = realCooldown.getOrDefault(id, now) - now;
    if (left > 0 && !(poses && jabs.containsKey(id))) {
      sendCooldown(player, poses ? 0 : left);
      cooled.remove(id);
    }
  }

  @Override
  public boolean holdCooldown(Player viewer, Material item, int ticks) {
    if (item != Material.CARROT_ON_A_STICK && !item.name().endsWith("_SPEAR") || !posesByCooldown(viewer)) {
      return false;
    }
    realCooldown.put(viewer.getUniqueId(), Bukkit.getCurrentTick() + ticks);
    return posing.contains(viewer.getUniqueId());
  }

  private void pushFrame(Player player, boolean offHand, boolean viewersOnly) {
    ItemStack held = offHand ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
    if (!isSpear(held)) {
      return;
    }
    var pe = SpigotConversionUtil.fromBukkitItemStack(held);
    User self = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (self != null && !viewersOnly && legacy(player)) {
      self.sendPacket(new WrapperPlayServerSetPlayerInventory(offHand ? OFF_HAND_SLOT : player.getInventory().getHeldItemSlot(), pe));
    }
    EquipmentSlot slot = offHand ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND;
    ItemTranslator.Context ctx = heldBy(player.getEntityId(), offHand);
    Map<ProtocolVersion, WrapperPlayServerEntityEquipment> perVersion = new java.util.HashMap<>();
    forViewers(player, (viewer, user) -> user.sendPacketSilently(perVersion.computeIfAbsent(
        VersionManager.tryGetVisualVersion(viewer).orElseThrow(),
        version -> new WrapperPlayServerEntityEquipment(player.getEntityId(), List.of(new Equipment(slot,
            SpigotConversionUtil.fromBukkitItemStack(xlat.toClient(held, version, ctx))))))));
  }

  @Override
  public ItemTranslator.Context contextFor(Player viewer, int windowSlot) {
    boolean off = windowSlot == OFF_HAND_WINDOW_SLOT;
    if (!off && windowSlot != 36 + viewer.getInventory().getHeldItemSlot()) {
      return ItemTranslator.Context.INVENTORY;
    }
    if (posesByCooldown(viewer)) {
      return off ? offHandPose(viewer) : ItemTranslator.Context.HELD;
    }
    Charge charge = charging.get(viewer.getUniqueId());
    if (charge != null && charge.offHand() == off) {
      return new ItemTranslator.Context(true, charge.frame());
    }
    return !off && switched.containsKey(viewer.getUniqueId()) ? ItemTranslator.Context.INVENTORY : ItemTranslator.Context.HELD;
  }

  /** A hit changes the damage of the spear, and clients without item definitions lower every changed item. */
  @Override
  public com.github.retrooper.packetevents.protocol.item.ItemStack withKnownWear(
      Player viewer, int windowSlot, com.github.retrooper.packetevents.protocol.item.ItemStack stack) {
    boolean off = windowSlot == OFF_HAND_WINDOW_SLOT;
    Map<UUID, Shown> shown = off ? offShown : mainShown;
    UUID id = viewer.getUniqueId();
    Shown prev = shown.get(id);
    boolean held = off || windowSlot == 36 + viewer.getInventory().getHeldItemSlot();
    if (!held || stack == null || !stack.getType().getName().getKey().endsWith("_spear")
        || viewer.getGameMode() == org.bukkit.GameMode.CREATIVE || !posesByCooldown(viewer)) {
      if (prev != null && prev.windowSlot() == windowSlot) {
        shown.remove(id, prev);
      }
      return stack;
    }
    ItemStack now = SpigotConversionUtil.toBukkitItemStack(stack);
    if (prev != null && prev.windowSlot() == windowSlot && damage(prev.stack()) != damage(now)
        && withDamage(prev.stack(), damage(now)).isSimilar(now)) {
      acted.putIfAbsent(id, Bukkit.getCurrentTick());
      return SpigotConversionUtil.fromBukkitItemStack(prev.stack());
    }
    shown.put(id, new Shown(windowSlot, now));
    return stack;
  }

  private void showWear(Player player, boolean off) {
    Map<UUID, Shown> shown = off ? offShown : mainShown;
    Shown prev = shown.get(player.getUniqueId());
    if (prev == null) {
      return;
    }
    int slot = off ? OFF_HAND_SLOT : player.getInventory().getHeldItemSlot();
    ItemStack now = player.getInventory().getItem(slot);
    if (isSpear(now) && prev.windowSlot() == (off ? OFF_HAND_WINDOW_SLOT : 36 + slot)
        && wearBar(prev.stack()) != wearBar(now)) {
      shown.remove(player.getUniqueId());
      resend(player, slot);
    }
  }

  private static int damage(ItemStack stk) {
    return stk.getItemMeta() instanceof Damageable dmg ? dmg.getDamage() : 0;
  }

  private static ItemStack withDamage(ItemStack stk, int damage) {
    ItemStack out = stk.clone();
    if (out.getItemMeta() instanceof Damageable dmg) {
      dmg.setDamage(damage);
      out.setItemMeta(dmg);
    }
    return out;
  }

  private static int wearBar(ItemStack stk) {
    int max = stk.getItemMeta() instanceof Damageable dmg && dmg.hasMaxDamage() ? dmg.getMaxDamage() : stk.getType().getMaxDurability();
    return max <= 0 ? WEAR_BAR_STEPS : Math.round(WEAR_BAR_STEPS - damage(stk) * (float) WEAR_BAR_STEPS / max);
  }

  private static boolean spearInBoth(Player player) {
    return isSpear(player.getInventory().getItemInMainHand()) && isSpear(player.getInventory().getItemInOffHand())
        && posesByCooldown(player);
  }

  /** Both spears share one cooldown, and only the main hand can charge then: the other one ignores it. */
  private ItemTranslator.Context offHandPose(Player viewer) {
    if (!spearInBoth(viewer)) {
      return ItemTranslator.Context.HELD;
    }
    return xlat.catalog().entry(viewer.getInventory().getItemInOffHand().getType()).filter(ent -> ent.spear() != null)
        .map(ent -> new ItemTranslator.Context(true, ent.spear().stillCmd())).orElse(ItemTranslator.Context.HELD);
  }

  @Override
  public ItemTranslator.Context heldBy(int entityId, boolean offHand) {
    UUID id = byEntityId.get(entityId);
    if (id == null) {
      return ItemTranslator.Context.MOB;
    }
    Charge charge = charging.get(id);
    boolean posed = charge != null && charge.offHand() == offHand && !(oldArmSwing() && jabs.containsKey(id));
    return ItemTranslator.Context.seen(posed ? charge.frame() : -1);
  }

  @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
  public void onHeld(org.bukkit.event.player.PlayerItemHeldEvent event) {
    Player player = event.getPlayer();
    if (!legacy(player)) {
      return;
    }
    UUID id = player.getUniqueId();
    boolean cooled = posesByCooldown(player);
    Jab jab = jabs.get(id);
    if (jab != null && jab.slot() == event.getPreviousSlot()) {
      jabs.remove(id, jab);
    }
    endCooldown(player);
    int now = Bukkit.getCurrentTick();
    if (cooled) {
      switched.remove(id);
    } else {
      switched.put(id, now);
      Bukkit.getScheduler().runTaskLater(plugin, () -> {
        if (switched.remove(id, now) && player.isOnline()) {
          resend(player, player.getInventory().getHeldItemSlot());
        }
      }, SWITCH_ANIMATION_TICKS);
    }
    Bukkit.getScheduler().runTask(plugin, () -> {
      resend(player, event.getPreviousSlot());
      if (cooled) {
        resend(player, event.getNewSlot());
      }
    });
  }

  private static void resend(Player player, int slot) {
    User self = PacketEvents.getAPI().getPlayerManager().getUser(player);
    ItemStack stk = player.getInventory().getItem(slot);
    if (self != null && isSpear(stk)) {
      self.sendPacket(new WrapperPlayServerSetPlayerInventory(slot, SpigotConversionUtil.fromBukkitItemStack(stk)));
    }
  }

  @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
  public void onGameMode(org.bukkit.event.player.PlayerGameModeChangeEvent event) {
    Player player = event.getPlayer();
    if (posesByCooldown(player)) {
      Bukkit.getScheduler().runTask(plugin, () -> {
        resend(player, player.getInventory().getHeldItemSlot());
        resend(player, OFF_HAND_SLOT);
      });
    }
  }

  @org.bukkit.event.EventHandler
  public void onWorldChange(org.bukkit.event.player.PlayerChangedWorldEvent event) {
    hand.renew(event.getPlayer().getUniqueId());
  }

  @org.bukkit.event.EventHandler
  public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent event) {
    hand.renew(event.getPlayer().getUniqueId());
  }

  /** Gives every client its real values back before the listeners stop. */
  public void shutdown() {
    for (Player player : Bukkit.getOnlinePlayers()) {
      hand.update(player, false);
      if (indicated.remove(player.getUniqueId())) {
        indicator.hide(player);
      }
      if (cooled.contains(player.getUniqueId())) {
        sendCooldown(player, 0);
      }
      int left = realCooldown.getOrDefault(player.getUniqueId(), 0) - Bukkit.getCurrentTick();
      if (left > 0 && posing.remove(player.getUniqueId())) {
        sendCooldown(player, left);
      }
      Charge pose = charging.remove(player.getUniqueId());
      if (pose != null) {
        pushFrame(player, pose.offHand(), posesByCooldown(player));
        if (pose.armUp()) {
          raiseArm(player, false);
        }
      }
    }
  }

  public List<PacketListenerAbstract> listeners() {
    return List.of(this, hand, indicator);
  }

  @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
  public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
    byEntityId.put(event.getPlayer().getEntityId(), event.getPlayer().getUniqueId());
  }

  @org.bukkit.event.EventHandler
  public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
    forget(event.getPlayer().getUniqueId());
  }

  public void forget(UUID id) {
    lastSpear.remove(id);
    charging.remove(id);
    swapped.remove(id);
    handSwap.remove(id);
    clicked.remove(id);
    hit.remove(id);
    tooEarly.remove(id);
    digging.remove(id);
    heldSwing.remove(id);
    heldJab.remove(id);
    farTarget.remove(id);
    fromSpear.remove(id);
    reaching.remove(id);
    lastPlace.remove(id);
    lastSwing.remove(id);
    switched.remove(id);
    acted.remove(id);
    twoSpears.remove(id);
    jabs.remove(id);
    playing.remove(id);
    attackDelay.remove(id);
    hand.forget(id);
    clientAttack.remove(id);
    indicated.remove(id);
    cooled.remove(id);
    posing.remove(id);
    realCooldown.remove(id);
    indicator.forget(id);
    mainShown.remove(id);
    offShown.remove(id);
    byEntityId.values().remove(id);
  }
}
