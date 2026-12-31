package dev.bluesparksss.viavisuals.mechanics.spear;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.version.VersionManager;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Hides the arm swing and the lowered item of old clients with a Haste level and an attack speed only they see. */
final class SpearHand extends PacketListenerAbstract {

  /** The client's swing lasts 5 - amplifier ticks: 4 leaves nothing to see, 5 divides by zero. */
  private static final int NO_SWING = 4;
  private static final int HARMLESS_FROM = 6;
  private static final int INFINITE = -1;
  private static final double FULL_AT_ONCE = 1020.0;
  /** From here on the client reads from an attribute how far it looks for a target. */
  static final ProtocolVersion RANGE_ATTRIBUTE = ProtocolVersion.v1_20_5;
  /** 4.5 instead of 3 blocks, 6.5 instead of 5 in creative. */
  private static final double MORE_REACH = 1.5;
  private static final ResourceLocation MODIFIER = new ResourceLocation("viavisuals", "spear");

  private final Set<UUID> active = ConcurrentHashMap.newKeySet();
  private final Set<UUID> renewed = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Float> lowered = new ConcurrentHashMap<>();

  SpearHand() {
    super(PacketListenerPriority.LOWEST);
  }

  void update(Player player, boolean wanted) {
    UUID id = player.getUniqueId();
    if (renewed.remove(id) && wanted) {
      active.remove(id);
    }
    if (wanted && active.add(id)) {
      PotionEffect real = player.getPotionEffect(PotionEffectType.HASTE);
      if (real == null || real.getAmplifier() < HARMLESS_FROM) {
        send(player, haste(player, real, NO_SWING));
      }
      send(player, attackSpeed(player, true));
      reach(player, true);
    } else if (!wanted && active.remove(id)) {
      PotionEffect real = player.getPotionEffect(PotionEffectType.HASTE);
      send(player, real == null ? new WrapperPlayServerRemoveEntityEffect(player.getEntityId(), PotionTypes.HASTE)
          : haste(player, real, real.getAmplifier()));
      send(player, attackSpeed(player, false));
      reach(player, false);
    }
  }

  private static void reach(Player player, boolean spear) {
    if (VersionManager.tryGetVisualVersion(player).filter(v -> v.newerThanOrEqualTo(RANGE_ATTRIBUTE)).isEmpty()) {
      return;
    }
    AttributeInstance real = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
    List<PropertyModifier> mods = modifiers(real);
    if (spear) {
      mods.add(longer());
    }
    send(player, new WrapperPlayServerUpdateAttributes(player.getEntityId(),
        List.of(new Property(Attributes.ENTITY_INTERACTION_RANGE, real.getBaseValue(), mods))));
  }

  /**
   * Lowers the held item like an unfinished attack does: the client draws it at the cube of its attack charge.
   * idle: ticks since the client last attacked or changed its item, height: 1 is the normal place.
   */
  void lower(Player player, float height, int idle) {
    UUID id = player.getUniqueId();
    Float prev = height < 1 ? lowered.put(id, height) : lowered.remove(id);
    if (!active.contains(id) || (prev == null ? 1 : prev) == Math.min(1, height)) {
      return;
    }
    if (height >= 1) {
      send(player, attackSpeed(player, true));
      return;
    }
    double delay = (idle + 1) / Math.cbrt(height);
    send(player, new WrapperPlayServerUpdateAttributes(player.getEntityId(),
        List.of(new Property(Attributes.ATTACK_SPEED, 20 / delay, new ArrayList<>()))));
  }

  /** Another world: the client drops its effects but may keep the attack speed. */
  void renew(UUID id) {
    renewed.add(id);
  }

  void forget(UUID id) {
    active.remove(id);
    renewed.remove(id);
    lowered.remove(id);
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    var type = event.getPacketType();
    if (type != PacketType.Play.Server.ENTITY_EFFECT && type != PacketType.Play.Server.REMOVE_ENTITY_EFFECT
        && type != PacketType.Play.Server.UPDATE_ATTRIBUTES) {
      return;
    }
    Player player = event.getPlayer();
    if (player == null || !active.contains(player.getUniqueId())) {
      return;
    }
    if (type == PacketType.Play.Server.ENTITY_EFFECT) {
      WrapperPlayServerEntityEffect pkt = new WrapperPlayServerEntityEffect(event);
      if (pkt.getEntityId() == player.getEntityId() && pkt.getPotionType() == PotionTypes.HASTE
          && pkt.getEffectAmplifier() < HARMLESS_FROM) {
        pkt.setEffectAmplifier(NO_SWING);
        event.markForReEncode(true);
      }
    } else if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
      WrapperPlayServerRemoveEntityEffect pkt = new WrapperPlayServerRemoveEntityEffect(event);
      if (pkt.getEntityId() == player.getEntityId() && pkt.getPotionType() == PotionTypes.HASTE) {
        event.setCancelled(true);
        send(player, haste(player, null, NO_SWING));
      }
    } else {
      WrapperPlayServerUpdateAttributes pkt = new WrapperPlayServerUpdateAttributes(event);
      if (pkt.getEntityId() != player.getEntityId()) {
        return;
      }
      for (Property prop : pkt.getProperties()) {
        if (prop.getAttribute() == Attributes.ATTACK_SPEED) {
          prop.setModifiers(new ArrayList<>(List.of(instant())));
          event.markForReEncode(true);
        } else if (prop.getAttribute() == Attributes.ENTITY_INTERACTION_RANGE) {
          List<PropertyModifier> mods = new ArrayList<>(prop.getModifiers());
          mods.add(longer());
          prop.setModifiers(mods);
          event.markForReEncode(true);
        }
      }
    }
  }

  private static WrapperPlayServerEntityEffect haste(Player player, PotionEffect real, int amplifier) {
    int flags = real == null ? 0 : (real.isAmbient() ? 1 : 0) | (real.hasParticles() ? 2 : 0) | (real.hasIcon() ? 4 : 0);
    return new WrapperPlayServerEntityEffect(player.getEntityId(), PotionTypes.HASTE, amplifier,
        real == null ? INFINITE : real.getDuration(), (byte) flags);
  }

  private static WrapperPlayServerUpdateAttributes attackSpeed(Player player, boolean fake) {
    AttributeInstance real = player.getAttribute(Attribute.ATTACK_SPEED);
    List<PropertyModifier> mods = fake ? new ArrayList<>(List.of(instant())) : modifiers(real);
    return new WrapperPlayServerUpdateAttributes(player.getEntityId(),
        List.of(new Property(Attributes.ATTACK_SPEED, real.getBaseValue(), mods)));
  }

  private static List<PropertyModifier> modifiers(AttributeInstance real) {
    List<PropertyModifier> mods = new ArrayList<>();
    for (AttributeModifier mod : real.getModifiers()) {
      mods.add(new PropertyModifier(new ResourceLocation(mod.getKey().getNamespace(), mod.getKey().getKey()), mod.getAmount(),
          PropertyModifier.Operation.values()[mod.getOperation().ordinal()]));
    }
    return mods;
  }

  private static PropertyModifier longer() {
    return new PropertyModifier(MODIFIER, MORE_REACH, PropertyModifier.Operation.ADDITION);
  }

  private static PropertyModifier instant() {
    return new PropertyModifier(MODIFIER, FULL_AT_ONCE, PropertyModifier.Operation.ADDITION);
  }

  private static void send(Player player, PacketWrapper<?> pkt) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user != null) {
      user.sendPacketSilently(pkt);
    }
  }
}
