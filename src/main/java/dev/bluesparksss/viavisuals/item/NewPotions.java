package dev.bluesparksss.viavisuals.item;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Potions a client does not know: ViaBackwards drops their type, which leaves an "Uncraftable Potion". */
final class NewPotions {

  record Look(int protocol, int color) {
  }

  private static final Map<String, Look> LOOKS = Map.of(
      "wind_charged", new Look(766, 12438015),
      "weaving", new Look(766, 7891290),
      "oozing", new Look(766, 10092451),
      "infested", new Look(766, 9214860),
      "freezing", new Look(778, 10415854));
  static final boolean SUPPORTED = RegistrySince.serverVersion().newerThanOrEqualTo(ProtocolVersion.v1_20_5);

  private NewPotions() {
  }

  static boolean unknownTo(ItemStack srv, ProtocolVersion client) {
    if (!SUPPORTED) {
      return false;
    }
    String item = srv.getType().name();
    if (!item.endsWith("POTION") && !item.equals("TIPPED_ARROW") || !(srv.getItemMeta() instanceof PotionMeta meta)) {
      return false;
    }
    return meta.getBasePotionType() != null && unknown(meta.getBasePotionType().getKey().getKey(), client) != null;
  }

  static Look unknown(String potion, ProtocolVersion client) {
    Look look = LOOKS.get(family(potion));
    return look != null && client.getVersion() < look.protocol() ? look : null;
  }

  static boolean anyUnknownTo(ProtocolVersion client) {
    return LOOKS.values().stream().anyMatch(look -> client.getVersion() < look.protocol());
  }

  static String nameKey(String item, String potion) {
    return "item.minecraft." + item + ".effect." + family(potion);
  }

  static PotionMeta describe(ItemStack srv) {
    PotionMeta meta = (PotionMeta) srv.getItemMeta();
    PotionType type = meta.getBasePotionType();
    String potion = type.getKey().getKey();
    String item = srv.getType().getKey().getKey();
    List<Component> lore = new ArrayList<>();
    for (PotionEffect effect : type.getPotionEffects()) {
      lore.add(line(effect, scale(item)));
    }
    for (PotionEffect effect : meta.getCustomEffects()) {
      lore.add(line(effect, scale(item)));
    }
    if (meta.hasLore()) {
      lore.addAll(meta.lore());
    }
    if (!meta.hasDisplayName()) {
      meta.displayName(Component.translatable(nameKey(item, potion))
          .color(meta.hasEnchants() ? NamedTextColor.AQUA : NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
    }
    if (!meta.hasColor()) {
      meta.setColor(Color.fromRGB(LOOKS.get(family(potion)).color()));
    }
    meta.lore(lore);
    meta.addItemFlags(ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
    return meta;
  }

  private static String family(String key) {
    return key.startsWith("long_") ? key.substring(5) : key.startsWith("strong_") ? key.substring(7) : key;
  }

  private static double scale(String item) {
    return item.equals("lingering_potion") ? 0.25 : item.equals("tipped_arrow") ? 0.125 : 1;
  }

  static Component line(PotionEffect effect, double scale) {
    Component out = Component.translatable(effect.getType().translationKey());
    if (effect.getAmplifier() > 0) {
      out = Component.translatable("potion.withAmplifier", out,
          Component.translatable("potion.potency." + effect.getAmplifier()));
    }
    if (effect.isInfinite() || effect.getDuration() > 20) {
      int secs = (int) Math.floor(effect.getDuration() * scale) / 20;
      String time = effect.isInfinite() ? "∞" : secs >= 3600
          ? String.format(Locale.ROOT, "%02d:%02d:%02d", secs / 3600, secs / 60 % 60, secs % 60)
          : String.format(Locale.ROOT, "%02d:%02d", secs / 60, secs % 60);
      out = Component.translatable("potion.withDuration", out, Component.text(time));
    }
    boolean harmful = effect.getType().getEffectCategory() == org.bukkit.potion.PotionEffectType.Category.HARMFUL;
    return out.color(harmful ? NamedTextColor.RED : NamedTextColor.BLUE).decoration(TextDecoration.ITALIC, false);
  }
}
