package dev.bluesparksss.viavisuals.item;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.block.DecoratedPot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MusicInstrumentMeta;
import org.bukkit.inventory.meta.OminousBottleMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;

/** The lines under the name that the game itself writes for an item; a stand-in item has to carry them as lore. */
final class Descriptions {

  private static final boolean SONGS = RegistrySince.serverVersion().newerThanOrEqualTo(ProtocolVersion.v1_21);
  private static final boolean BOTTLES = RegistrySince.serverVersion().newerThanOrEqualTo(ProtocolVersion.v1_20_5);
  private static final boolean POTS = RegistrySince.serverVersion().newerThanOrEqualTo(ProtocolVersion.v1_20);
  private static final int BOTTLE_TICKS = 120000;
  private static final String DISC = "music_disc_";
  private static final String TEMPLATE = "smithing_template";

  private Descriptions() {
  }

  static List<Component> of(ItemStack srv, ItemMeta meta) {
    if (meta.getItemFlags().stream().map(ItemFlag::name).anyMatch(n -> n.equals("HIDE_ADDITIONAL_TOOLTIP") || n.equals("HIDE_POTION_EFFECTS"))) {
      return List.of();
    }
    List<Component> out = new ArrayList<>();
    String id = srv.getType().getKey().getKey();
    if (id.endsWith(TEMPLATE)) {
      template(out, id.startsWith("netherite_upgrade") ? "netherite_upgrade" : "armor_trim");
    } else if (id.equals("disc_fragment_5")) {
      out.add(gray("item.minecraft.disc_fragment_5.desc"));
    } else if (meta instanceof MusicInstrumentMeta horn) {
      String tune = horn.getInstrument() == null ? "ponder_goat_horn" : horn.getInstrument().getKey().getKey();
      out.add(gray("instrument.minecraft." + tune));
    } else if (BOTTLES && meta instanceof OminousBottleMeta bottle) {
      out.add(NewPotions.line(new PotionEffect(PotionEffectType.BAD_OMEN, BOTTLE_TICKS,
          bottle.hasAmplifier() ? bottle.getAmplifier() : 0), 1));
    } else if (POTS && srv.getType() == Material.DECORATED_POT) {
      sherds(out, meta);
    }
    String song = song(id, meta);
    if (song != null) {
      out.add(gray(song));
    }
    return out;
  }

  private static String song(String id, ItemMeta meta) {
    if (SONGS && meta.hasJukeboxPlayable()) {
      var key = meta.getJukeboxPlayable().getSongKey();
      return "jukebox_song." + key.getNamespace() + "." + key.getKey();
    }
    return id.startsWith(DISC) ? "jukebox_song.minecraft." + id.substring(DISC.length()) : null;
  }

  private static void template(List<Component> out, String kind) {
    String key = "item.minecraft.smithing_template.";
    out.add(gray("item.minecraft.smithing_template"));
    out.add(Component.empty());
    out.add(gray(key + "applies_to"));
    out.add(blue(key + kind + ".applies_to"));
    out.add(gray(key + "ingredients"));
    out.add(blue(key + kind + ".ingredients"));
  }

  private static void sherds(List<Component> out, ItemMeta meta) {
    if (!(meta instanceof BlockStateMeta state) || !state.hasBlockState() || !(state.getBlockState() instanceof DecoratedPot pot)) {
      return;
    }
    var sides = pot.getSherds();
    if (sides.values().stream().allMatch(type -> type == Material.BRICK)) {
      return;
    }
    out.add(Component.empty());
    for (DecoratedPot.Side side : List.of(DecoratedPot.Side.FRONT, DecoratedPot.Side.LEFT, DecoratedPot.Side.RIGHT, DecoratedPot.Side.BACK)) {
      out.add(gray(sides.getOrDefault(side, Material.BRICK).translationKey()));
    }
  }

  private static Component gray(String key) {
    return Component.translatable(key, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
  }

  private static Component blue(String key) {
    return Component.text(" ").append(Component.translatable(key, NamedTextColor.BLUE)).decoration(TextDecoration.ITALIC, false);
  }
}
