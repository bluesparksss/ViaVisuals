package dev.bluesparksss.viavisuals.entity;

import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Ageable;
import dev.bluesparksss.viavisuals.entity.anim.Refl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Steerable;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.LeatherArmorMeta;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class AppearanceResolver {

  public record State(String key, Map<String, Integer> parts, boolean baby) {
  }

  private static final int UNDYED = 0xFFFFFF;
  private static final int LEATHER = 0xA06540;

  private AppearanceResolver() {
  }

  public static State resolve(Entity ent, EntityCatalog.Def def, boolean holdsLeash) {
    boolean baby = isBaby(ent);
    if (def.babyOnly() && !baby) {
      return null;
    }
    Map<String, String> dims = new LinkedHashMap<>();
    String pose = "";
    Map<String, Integer> dyes = new LinkedHashMap<>();
    switch (def.id()) {
      case "cat" -> {
        dims.put("type", keyOf(call(ent, "getCatType")));
        if (bool(ent, "isLyingDown")) {
          pose = "lying";
        } else if (bool(ent, "isSitting")) {
          pose = "sitting";
        }
        if (bool(ent, "isTamed")) {
          dyes.put("collar", dye(call(ent, "getCollarColor")));
        }
      }
      case "wolf" -> {
        dims.put("variant", keyOf(call(ent, "getVariant")));
        boolean tame = bool(ent, "isTamed");
        dims.put("state", bool(ent, "isAngry") ? "angry" : tame ? "tame" : "wild");
        if (bool(ent, "isSitting")) {
          pose = "sitting";
        }
        if (tame) {
          dyes.put("collar", dye(call(ent, "getCollarColor")));
        }
        ItemStack armor = baby ? null : bodyItem(ent);
        if (armor != null && armor.getType().name().equals("WOLF_ARMOR")) {
          dims.put("armor", "yes");
          Integer rgb = dyed(armor);
          if (rgb != null) {
            dyes.put("armor_dye", rgb);
          }
          String cracks = cracks(armor);
          if (cracks != null) {
            dyes.put(cracks, UNDYED);
          }
        }
      }
      case "fox" -> {
        dims.put("type", keyOf(call(ent, "getFoxType")));
        if (bool(ent, "isSleeping")) {
          pose = "sleeping";
        } else if (bool(ent, "isSitting")) {
          pose = "sitting";
        } else if (bool(ent, "isCrouching")) {
          pose = "crouching";
        }
      }
      case "axolotl", "frog", "mooshroom", "salmon", "chicken", "cow" ->
          dims.put(def.dims().containsKey("size") ? "size" : "variant", keyOf(call(ent, "getVariant")));
      case "pig" -> {
        dims.put("variant", keyOf(call(ent, "getVariant")));
        dims.put("saddle", saddled(ent) ? "yes" : "no");
      }
      case "bee" -> {
        Object anger = call(ent, "getAnger");
        dims.put("mood", anger instanceof Integer i && i > 0 ? "angry" : "calm");
        dims.put("nectar", bool(ent, "hasNectar") ? "yes" : "no");
      }
      case "camel", "camel_husk" -> {
        boolean saddle = saddled(ent);
        dims.put("saddle", saddle ? "yes" : "no");
        if (saddle && !baby && !ent.isEmpty()) {
          pose = "ridden";
        }
      }
      case "copper_golem" -> dims.put("oxidation", keyOf(first(ent, "getWeatheringState", "getOxidizationState", "getOxidation")));
      case "cushion" -> dims.put("color", keyOf(first(ent, "getColor", "getDyeColor")));
      case "happy_ghast" -> {
        String harness = bodyKind(ent, "_HARNESS");
        dims.put("harness", harness);
        if (!harness.equals("none") && !baby) {
          if (!ent.isEmpty()) {
            pose = "ridden";
          }
          if (holdsLeash) {
            dyes.put("ropes", UNDYED);
          }
        }
      }
      case "horse" -> {
        dims.put("color", keyOf(call(ent, "getColor")));
        dims.put("markings", switch (keyOf(call(ent, "getStyle"))) {
          case "white" -> "white";
          case "whitefield" -> "white_field";
          case "white_dots" -> "white_dots";
          case "black_dots" -> "black_dots";
          default -> "none";
        });
      }
      case "llama" -> {
        dims.put("color", keyOf(call(ent, "getColor")));
        dims.put("decor", llamaDecor(ent));
      }
      case "trader_llama" -> dims.put("color", keyOf(call(ent, "getColor")));
      case "nautilus", "zombie_nautilus" -> {
        if (def.dims().containsKey("variant")) {
          dims.put("variant", keyOf(call(ent, "getVariant")));
        }
        dims.put("saddle", saddled(ent) ? "yes" : "no");
        dims.put("armor", bodyKind(ent, "_NAUTILUS_ARMOR"));
      }
      case "zombie_horse" -> {
        String armor = baby ? "none" : bodyKind(ent, "_HORSE_ARMOR");
        dims.put("armor", armor);
        dims.put("saddle", !baby && saddled(ent) ? "yes" : "no");
        if (armor.equals("leather")) {
          Integer rgb = dyed(bodyItem(ent));
          dyes.put("armor_dye", rgb == null ? LEATHER : rgb);
        }
      }
      case "panda" -> {
        dims.put("gene", keyOf(call(ent, "getCombinedGene")));
        if (bool(ent, "isSitting")) {
          pose = "sitting";
        }
      }
      case "rabbit" -> dims.put("type", "Toast".equals(ent.getName()) ? "toast" : keyOf(call(ent, "getRabbitType")));
      case "sheep" -> {
        Sheep sheep = (Sheep) ent;
        dims.put("wool", sheep.isSheared() ? "sheared" : keyOf(sheep.getColor()));
        if (!sheep.isSheared()) {
          int rgb = sheep.getColor() == null ? 0xF9FFFE : sheep.getColor().getColor().asRGB();
          dyes.put("wool", rgb);
          dyes.put("undercoat", rgb);
        }
      }
      case "strider" -> {
        dims.put("cold", bool(ent, "isShivering") ? "yes" : "no");
        dims.put("saddle", saddled(ent) ? "yes" : "no");
      }
      case "sulfur_cube" -> dims.put("size", baby ? "small" : "normal");
      case "vex" -> dims.put("charging", bool(ent, "isCharging") ? "yes" : "no");
      case "villager", "zombie_villager" -> dims.put("biome", keyOf(call(ent, "getVillagerType")));
      case "armadillo" -> {
        Object state = call(ent, "getState");
        if (state != null && !"idle".equals(keyOf(state))) {
          pose = "rolled";
        }
      }
      default -> {
      }
    }

    String age = baby && def.babyLook() ? "baby" : "adult";
    StringBuilder key = new StringBuilder(def.id()).append(';').append(age);
    for (String dim : def.dims().keySet()) {
      key.append(';').append(dim).append('=').append(def.dimValue(dim, dims.get(dim)));
    }
    if (!pose.isEmpty() && def.poses().contains(pose)) {
      key.append(";pose=").append(pose);
    }
    String poseSuffix = !pose.isEmpty() && def.poses().contains(pose) ? ";pose=" + pose : "";
    Map<String, Integer> parts = new LinkedHashMap<>();
    for (Map.Entry<String, Integer> dye : dyes.entrySet()) {
      parts.put(def.id() + ";" + age + ";#" + dye.getKey() + poseSuffix, dye.getValue());
    }
    return new State(key.toString(), parts, baby);
  }

  public static boolean isBaby(Entity ent) {
    if (ent instanceof Ageable ageable) {
      return !ageable.isAdult();
    }
    return bool(ent, "isBaby");
  }

  private static boolean saddled(Entity ent) {
    if (ent instanceof Steerable steer) {
      return steer.hasSaddle();
    }
    if (ent instanceof AbstractHorse horse) {
      ItemStack saddle = horse.getInventory().getSaddle();
      return saddle != null && saddle.getType() == Material.SADDLE;
    }
    if (ent instanceof LivingEntity living) {
      EntityEquipment eq = living.getEquipment();
      if (eq != null) {
        Object saddle = equipmentIn(eq, "SADDLE");
        return saddle instanceof ItemStack stk && stk.getType() == Material.SADDLE;
      }
    }
    return false;
  }

  private static ItemStack bodyItem(Entity ent) {
    Object body = ent instanceof LivingEntity living && living.getEquipment() != null ? equipmentIn(living.getEquipment(), "BODY") : null;
    return body instanceof ItemStack stk ? stk : null;
  }

  private static String bodyKind(Entity ent, String suffix) {
    ItemStack body = bodyItem(ent);
    String type = body == null ? "" : body.getType().name();
    return type.endsWith(suffix) ? type.substring(0, type.length() - suffix.length()).toLowerCase(Locale.ROOT) : "none";
  }

  private static Integer dyed(ItemStack stk) {
    if (stk == null || !(stk.getItemMeta() instanceof LeatherArmorMeta meta)
        || meta.getColor().equals(Bukkit.getItemFactory().getDefaultLeatherColor())) {
      return null;
    }
    return meta.getColor().asRGB();
  }

  private static String cracks(ItemStack stk) {
    int max = stk.getType().getMaxDurability();
    if (max <= 0 || !(stk.getItemMeta() instanceof Damageable meta)) {
      return null;
    }
    float left = (max - meta.getDamage()) / (float) max;
    return left < 0.32f ? "armor_high" : left < 0.69f ? "armor_medium" : left < 0.95f ? "armor_low" : null;
  }

  private static String llamaDecor(Entity ent) {
    Object inv = call(ent, "getInventory");
    Object decor = inv == null ? null : call(inv, "getDecor");
    if (decor instanceof ItemStack stk && stk.getType().name().endsWith("_CARPET")) {
      return stk.getType().name().replace("_CARPET", "").toLowerCase(Locale.ROOT);
    }
    return "none";
  }

  private static Object equipmentIn(EntityEquipment eq, String slotName) {
    try {
      org.bukkit.inventory.EquipmentSlot slot = org.bukkit.inventory.EquipmentSlot.valueOf(slotName);
      return eq.getItem(slot);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private static int dye(Object color) {
    return color instanceof DyeColor dc ? dc.getColor().asRGB() : DyeColor.RED.getColor().asRGB();
  }

  static String keyOf(Object val) {
    if (val == null) {
      return null;
    }
    if (val instanceof Keyed keyed) {
      return keyed.getKey().getKey();
    }
    if (val instanceof Enum<?> en) {
      return en.name().toLowerCase(Locale.ROOT);
    }
    Object key = call(val, "getKey");
    if (key instanceof org.bukkit.NamespacedKey nk) {
      return nk.getKey();
    }
    return val.toString().toLowerCase(Locale.ROOT);
  }

  private static Object first(Object target, String... names) {
    for (String name : names) {
      Object val = call(target, name);
      if (val != null) {
        return val;
      }
    }
    return null;
  }

  private static boolean bool(Object target, String method) {
    return call(target, method) instanceof Boolean b && b;
  }

  static Object call(Object target, String method) {
    return Refl.call(target, method);
  }

}
