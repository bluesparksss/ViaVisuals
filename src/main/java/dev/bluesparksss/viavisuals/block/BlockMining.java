package dev.bluesparksss.viavisuals.block;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockBreakAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import dev.bluesparksss.viavisuals.version.VersionManager;
import dev.bluesparksss.viavisuals.world.HeightWindow;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class BlockMining extends PacketListenerAbstract {

  private static final PotionEffectType FATIGUE = PotionEffectType.getByKey(org.bukkit.NamespacedKey.minecraft("mining_fatigue"));

  private record Session(Block block, int crackId, double progress, int stage, BlockCatalog.Mapping map, int ticks,
                         int notBefore, long started, int owed) {
  }

  /** {@code soft}: the client breaks the carrier at once and then digs at whatever is behind it. */
  private record Start(Vector3i pos, boolean soft) {
  }

  private static final int NEXT_BREAK_TICKS = 7;
  private static final int SWING_GAP = 2;
  private static final int PAUSE_AFTER = 10;
  private static final int GIVE_UP_AFTER = 100;
  private volatile int counter;

  private final JavaPlugin plugin;
  private final BlockCatalog catalog;
  private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
  private final Map<UUID, Start> starts = new ConcurrentHashMap<>();
  private final Set<UUID> slowed = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Object[]> realBreakSpeed = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> lastBreak = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> lastSwing = new ConcurrentHashMap<>();
  private final Map<UUID, List<WrapperPlayClientPlayerDigging>> waiting = new ConcurrentHashMap<>();
  private BlockEffects effects;

  public BlockMining(JavaPlugin plugin, BlockCatalog catalog) {
    super(PacketListenerPriority.HIGH);
    this.plugin = plugin;
    this.catalog = catalog;
    Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
  }

  public void setEffects(BlockEffects effects) {
    this.effects = effects;
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    var type = event.getPacketType();
    if (type == PacketType.Play.Client.ANIMATION || type == PacketType.Play.Client.PUNCH) {
      if (event.getUser().getUUID() != null) {
        lastSwing.computeIfPresent(event.getUser().getUUID(), (id, at) -> counter);
      }
      return;
    }
    if (type != PacketType.Play.Client.PLAYER_DIGGING) {
      return;
    }
    Player player = event.getPlayer();
    if (player == null || player.getGameMode() == GameMode.CREATIVE
        || player.getInventory().getItemInMainHand().getType().name().endsWith("_SPEAR")) {
      return;
    }
    WrapperPlayClientPlayerDigging pkt = new WrapperPlayClientPlayerDigging(event);
    DiggingAction action = pkt.getAction();
    Vector3i pos = pkt.getBlockPosition();
    List<WrapperPlayClientPlayerDigging> queued = waiting.get(player.getUniqueId());
    if (queued != null && (action == DiggingAction.START_DIGGING || action == DiggingAction.CANCELLED_DIGGING
        || action == DiggingAction.FINISHED_DIGGING)) {
      event.setCancelled(true);
      queued.add(asSeen(event.getUser(), pkt));
      return;
    }
    Session cur = sessions.get(player.getUniqueId());
    boolean samePos = cur != null && cur.block().getX() == pos.getX() && cur.block().getY() == pos.getY()
        && cur.block().getZ() == pos.getZ();
    switch (action) {
      case START_DIGGING -> {
        int seq = pkt.getSequence();
        BlockFace face = bukkitFace(pkt.getBlockFace());
        Integer swung = lastSwing.put(player.getUniqueId(), counter);
        if (samePos) {
          event.setCancelled(true);
          boolean anew = swung != null && counter - swung > PAUSE_AFTER;
          Bukkit.getScheduler().runTask(plugin, () -> {
            if (anew) {
              sessions.computeIfPresent(player.getUniqueId(), (id, ses) -> new Session(ses.block(), ses.crackId(), 0, ses.stage(), ses.map(), 0, counter + 1, counter, 0));
            }
            refuse(player, cur.block(), seq);
          });
          return;
        }
        Start begun = starts.get(player.getUniqueId());
        if (cur != null && soft(cur.map()) || begun != null && begun.soft() && !begun.pos().equals(pos)) {
          event.setCancelled(true);
          waiting.put(player.getUniqueId(), new ArrayList<>(List.of(asSeen(event.getUser(), pkt))));
          Bukkit.getScheduler().runTask(plugin, () -> behind(player, pos, seq));
          return;
        }
        if (cur != null) {
          Bukkit.getScheduler().runTask(plugin, () -> abort(player));
        }
        Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
        if (proto.isEmpty() || !BlockCatalog.clientNeedsCarriers(proto.get())) {
          return;
        }
        Block block = loadedBlock(player.getWorld(), pos);
        if (block == null) {
          return;
        }
        int state = SpigotConversionUtil.fromBukkitBlockData(block.getBlockData()).getGlobalId();
        BlockCatalog.Mapping map = catalog.mappingFor(state, proto.get());
        if (map == null || block.getBreakSpeed(player) >= 1.0f
            || vanillaRejects(player, block)) {
          return;
        }
        event.setCancelled(true);
        slowDown(player, proto.get());
        starts.put(player.getUniqueId(), new Start(pos, soft(map)));
        Bukkit.getScheduler().runTask(plugin, () -> begin(player, block, pos, face, seq));
      }
      case CANCELLED_DIGGING -> {
        Start begun = starts.get(player.getUniqueId());
        if (begun != null && begun.pos().equals(pos)) {
          starts.remove(player.getUniqueId(), begun);
          event.setCancelled(true);
        } else if (samePos) {
          event.setCancelled(true);
          Bukkit.getScheduler().runTask(plugin, () -> abort(player));
        } else if (cur != null && soft(cur.map())) {
          event.setCancelled(true);
        }
      }
      case FINISHED_DIGGING -> {
        if (samePos) {
          event.setCancelled(true);
          Bukkit.getScheduler().runTask(plugin, () -> player.sendBlockChange(cur.block().getLocation(), cur.block().getBlockData()));
        }
      }
      default -> {
      }
    }
  }

  private static boolean vanillaRejects(Player player, Block block) {
    if (player.getGameMode() == GameMode.ADVENTURE || !block.getWorld().getWorldBorder().isInside(block.getLocation())) {
      return true;
    }
    int radius = Bukkit.getSpawnRadius();
    World main = Bukkit.getWorlds().get(0);
    if (radius <= 0 || player.isOp() || Bukkit.getOperators().isEmpty() || !block.getWorld().equals(main)) {
      return false;
    }
    org.bukkit.Location spawn = main.getSpawnLocation();
    return Math.max(Math.abs(block.getX() - spawn.getBlockX()), Math.abs(block.getZ() - spawn.getBlockZ())) <= radius;
  }

  private static Block loadedBlock(World world, Vector3i pos) {
    if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
      return null;
    }
    try {
      return world.getBlockAt(pos.getX(), pos.getY(), pos.getZ());
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private static BlockFace bukkitFace(com.github.retrooper.packetevents.protocol.world.BlockFace face) {
    try {
      return BlockFace.valueOf(face.name());
    } catch (IllegalArgumentException ex) {
      return BlockFace.SELF;
    }
  }

  private static boolean interactAllowed(Player player, Block block, BlockFace face) {
    PlayerInteractEvent ev = new PlayerInteractEvent(player, Action.LEFT_CLICK_BLOCK,
        player.getInventory().getItemInMainHand(), block, face, EquipmentSlot.HAND);
    Bukkit.getPluginManager().callEvent(ev);
    return ev.useInteractedBlock() != Event.Result.DENY;
  }

  private static void refuse(Player player, Block block, int seq) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user != null && seq > 0) {
      user.sendPacketSilently(new WrapperPlayServerAcknowledgeBlockChanges(seq));
    }
    player.sendBlockChange(block.getLocation(), block.getBlockData());
  }

  private static boolean soft(BlockCatalog.Mapping map) {
    return map != null && WrappedBlockState.getByGlobalId(
        PacketEvents.getAPI().getServerManager().getVersion().toClientVersion(), map.clientState()).getType().getHardness() == 0f;
  }

  /** A dig at another block while a soft carrier is being mined: still the same block when the player looks at it. */
  private void behind(Player player, Vector3i pos, int seq) {
    UUID id = player.getUniqueId();
    Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(player);
    if (!player.isOnline() || channel == null) {
      waiting.remove(id);
      return;
    }
    Session cur = sessions.get(player.getUniqueId());
    if (cur != null && cur.block().equals(player.getTargetBlockExact(6))) {
      ChannelHelper.runInEventLoop(channel, () -> waiting.remove(id));
      Block other = loadedBlock(player.getWorld(), pos);
      if (other != null) {
        refuse(player, other, seq);
      }
      player.sendBlockChange(cur.block().getLocation(), cur.block().getBlockData());
      return;
    }
    abort(player);
    ChannelHelper.runInEventLoop(channel, () -> {
      List<WrapperPlayClientPlayerDigging> digs = waiting.remove(id);
      if (digs != null) {
        digs.forEach(dig -> PacketEvents.getAPI().getPlayerManager().receivePacket(player, dig));
      }
    });
  }

  /** A replayed packet passes the height window again, so it needs the height the client sees. */
  private static WrapperPlayClientPlayerDigging asSeen(User user, WrapperPlayClientPlayerDigging pkt) {
    HeightWindow.Frame frame = HeightWindow.frame(user);
    Vector3i pos = frame == null ? pkt.getBlockPosition() : pkt.getBlockPosition().subtract(0, frame.inLo(), 0);
    return new WrapperPlayClientPlayerDigging(pkt.getAction(), pos, pkt.getBlockFace(), pkt.getSequence());
  }

  private void begin(Player player, Block block, Vector3i pos, BlockFace face, int seq) {
    if (!player.isOnline()) {
      return;
    }
    Start wanted = starts.get(player.getUniqueId());
    if (wanted == null || !wanted.pos().equals(pos)) {
      refuse(player, block, seq);
      if (wanted == null) {
        speedUp(player);
      }
      return;
    }
    starts.remove(player.getUniqueId(), wanted);
    if (!interactAllowed(player, block, face)) {
      refuse(player, block, seq);
      speedUp(player);
      return;
    }
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    BlockCatalog.Mapping map = proto.isEmpty() ? null
        : catalog.mappingFor(SpigotConversionUtil.fromBukkitBlockData(block.getBlockData()).getGlobalId(), proto.get());
    proto.ifPresent(client -> slowDown(player, client));
    Integer last = lastBreak.get(player.getUniqueId());
    int notBefore = Math.max(counter + 1, last == null ? 0 : last + NEXT_BREAK_TICKS);
    sessions.put(player.getUniqueId(), new Session(block, ProxyEntities.nextId(), 0, -1, map, 0, notBefore, counter, 0));
    refuse(player, block, seq);
  }

  private static boolean hasBreakAttribute(ProtocolVersion client) {
    return client.newerThanOrEqualTo(ProtocolVersion.v1_20_5);
  }

  private void slowDown(Player player, ProtocolVersion client) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user == null || !slowed.add(player.getUniqueId())) {
      return;
    }
    if (hasBreakAttribute(client)) {
      user.sendPacketSilently(new WrapperPlayServerUpdateAttributes(player.getEntityId(),
          List.of(new WrapperPlayServerUpdateAttributes.Property(Attributes.BLOCK_BREAK_SPEED, 0.0, new ArrayList<>()))));
    } else {
      user.sendPacketSilently(new WrapperPlayServerEntityEffect(player.getEntityId(), PotionTypes.MINING_FATIGUE,
          -1, 1_000_000, (byte) 0));
    }
  }

  private void speedUp(Player player) {
    UUID id = player.getUniqueId();
    if (!slowed.remove(id) || !player.isOnline()) {
      return;
    }
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    if (user == null || proto.isEmpty()) {
      return;
    }
    if (hasBreakAttribute(proto.get())) {
      Object[] real = realBreakSpeed.get(id);
      double value = real == null ? 1.0 : (Double) real[0];
      @SuppressWarnings("unchecked")
      List<WrapperPlayServerUpdateAttributes.PropertyModifier> mods = real == null ? new ArrayList<>()
          : new ArrayList<>((List<WrapperPlayServerUpdateAttributes.PropertyModifier>) real[1]);
      user.sendPacketSilently(new WrapperPlayServerUpdateAttributes(player.getEntityId(),
          List.of(new WrapperPlayServerUpdateAttributes.Property(Attributes.BLOCK_BREAK_SPEED, value, mods))));
      return;
    }
    user.sendPacketSilently(new WrapperPlayServerRemoveEntityEffect(player.getEntityId(), PotionTypes.MINING_FATIGUE));
    PotionEffect real = FATIGUE == null ? null : player.getPotionEffect(FATIGUE);
    if (real != null) {
      int flags = (real.isAmbient() ? 1 : 0) | (real.hasParticles() ? 2 : 0) | (real.hasIcon() ? 4 : 0);
      user.sendPacketSilently(new WrapperPlayServerEntityEffect(player.getEntityId(), PotionTypes.MINING_FATIGUE,
          real.getAmplifier(), real.getDuration(), (byte) flags));
    }
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() != PacketType.Play.Server.UPDATE_ATTRIBUTES) {
      return;
    }
    Player player = event.getPlayer();
    if (player == null) {
      return;
    }
    Optional<ProtocolVersion> proto = VersionManager.tryGetVisualVersion(player);
    if (proto.isEmpty() || !hasBreakAttribute(proto.get()) || !BlockCatalog.clientNeedsCarriers(proto.get())) {
      return;
    }
    WrapperPlayServerUpdateAttributes pkt = new WrapperPlayServerUpdateAttributes(event);
    if (pkt.getEntityId() != player.getEntityId()) {
      return;
    }
    boolean dirty = false;
    for (WrapperPlayServerUpdateAttributes.Property prop : pkt.getProperties()) {
      if (prop.getAttribute() != Attributes.BLOCK_BREAK_SPEED) {
        continue;
      }
      realBreakSpeed.put(player.getUniqueId(), new Object[] {prop.getValue(), new ArrayList<>(prop.getModifiers())});
      if (slowed.contains(player.getUniqueId())) {
        prop.setValue(0.0);
        prop.setModifiers(new ArrayList<>());
        dirty = true;
      }
    }
    if (dirty) {
      event.markForReEncode(true);
    }
  }

  private void tick() {
    counter++;
    for (Map.Entry<UUID, Session> ent : sessions.entrySet()) {
      Player player = Bukkit.getPlayer(ent.getKey());
      Session ses = ent.getValue();
      if (player == null || !player.isOnline() || ses.block().getType().isAir()
          || !player.getWorld().equals(ses.block().getWorld())
          || player.getLocation().distanceSquared(ses.block().getLocation().add(0.5, 0.5, 0.5)) > 64) {
        abort(player, ent.getKey());
        continue;
      }
      if (counter < ses.notBefore()) {
        continue;
      }
      // a client that broke the carrier itself never says that the button was released, but it stops swinging
      int quiet = counter - lastSwing.getOrDefault(ent.getKey(), counter);
      if (quiet > GIVE_UP_AFTER) {
        abort(player, ent.getKey());
        player.sendBlockChange(ses.block().getLocation(), ses.block().getBlockData());
        continue;
      }
      if (quiet > PAUSE_AFTER) {
        if (ses.stage() >= 0 || ses.owed() > 0) {
          broadcastCrack(ses.block(), ses.crackId(), -1);
          sessions.replace(ent.getKey(), ses, new Session(ses.block(), ses.crackId(), ses.progress(), -1, ses.map(), ses.ticks(), ses.notBefore(), ses.started(), 0));
        }
        continue;
      }
      if (quiet > SWING_GAP) {
        sessions.replace(ent.getKey(), ses, new Session(ses.block(), ses.crackId(), ses.progress(), ses.stage(), ses.map(), ses.ticks(), ses.notBefore(), ses.started(), ses.owed() + 1));
        continue;
      }
      double progress = ses.progress() + ses.block().getBreakSpeed(player) * (1 + ses.owed());
      if (progress >= 1.0) {
        Block block = ses.block();
        int before = SpigotConversionUtil.fromBukkitBlockData(block.getBlockData()).getGlobalId();
        if (plugin.getConfig().getBoolean("debug.mining", false)) {
          plugin.getLogger().info("mining " + player.getName() + " " + block.getType().name().toLowerCase(java.util.Locale.ROOT)
              + ": " + (counter - ses.started()) + " ticks since start (" + (ses.ticks() + 1) + " accruing), speed/tick "
              + String.format("%.4f", block.getBreakSpeed(player)));
        }
        lastBreak.put(ent.getKey(), counter);
        abort(player, ent.getKey());
        if (effects != null) {
          effects.serverBreak(player.getUniqueId(), true);
        }
        boolean broken;
        try {
          broken = player.breakBlock(block);
        } finally {
          if (effects != null) {
            effects.serverBreak(player.getUniqueId(), false);
          }
        }
        if (broken) {
          if (effects != null) {
            effects.breakFeedback(player, before, block.getLocation());
          }
        } else {
          refuse(player, block, 0);
        }
        continue;
      }
      int stage = (int) (progress * 10.0);
      if (stage != ses.stage()) {
        broadcastCrack(ses.block(), ses.crackId(), stage);
      }
      if (effects != null && ses.map() != null && ses.ticks() % 4 == 0) {
        effects.hitFeedback(player, ses.map(), ses.block().getLocation());
      }
      sessions.put(ent.getKey(), new Session(ses.block(), ses.crackId(), progress, stage, ses.map(), ses.ticks() + 1, ses.notBefore(), ses.started(), 0));
    }
  }

  private void abort(Player player) {
    if (player != null) {
      abort(player, player.getUniqueId());
    }
  }

  private void abort(Player player, UUID id) {
    Session ses = sessions.remove(id);
    if (ses != null) {
      broadcastCrack(ses.block(), ses.crackId(), -1);
    }
    if (player != null) {
      speedUp(player);
    } else {
      slowed.remove(id);
    }
  }

  private static void broadcastCrack(Block block, int crackId, int stage) {
    Vector3i pos = new Vector3i(block.getX(), block.getY(), block.getZ());
    for (Player viewer : block.getWorld().getPlayers()) {
      if (viewer.getLocation().distanceSquared(block.getLocation()) > 32 * 32) {
        continue;
      }
      User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
      if (user != null) {
        ProxyEntities.sendOne(user, new WrapperPlayServerBlockBreakAnimation(crackId, pos, (byte) stage));
      }
    }
  }

  public void shutdown() {
    Bukkit.getOnlinePlayers().forEach(this::abort);
  }

  public void forget(UUID viewer) {
    sessions.remove(viewer);
    starts.remove(viewer);
    slowed.remove(viewer);
    realBreakSpeed.remove(viewer);
    lastBreak.remove(viewer);
    lastSwing.remove(viewer);
  }
}
