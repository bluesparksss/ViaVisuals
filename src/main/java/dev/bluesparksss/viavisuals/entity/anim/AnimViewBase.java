package dev.bluesparksss.viavisuals.entity.anim;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

abstract class AnimViewBase implements AnimLook {

  private static final Map<String, ItemStack> ITEMS = new ConcurrentHashMap<>();

  protected record Limb(int id, int src, AnimCatalog.Bone bone, AnimCatalog.Bone other, int rgb) {
  }

  protected final Limb[] limbs;
  protected final Map<String, Integer> partColors = new LinkedHashMap<>();
  protected boolean hurt;

  protected AnimViewBase(List<AnimCatalog.Bone> bones, Map<String, PartLimbs> parts) {
    this(bones, parts, false, false, null, -1);
  }

  protected AnimViewBase(List<AnimCatalog.Bone> bones, Map<String, PartLimbs> parts, boolean hands, boolean fixedLeft,
                         AnimCatalog.Stands stands, int seat) {
    List<Limb> all = new ArrayList<>();
    for (int i = 0; i < bones.size(); i++) {
      if (stands == null || !stands.covers().contains(bones.get(i).path())) {
        all.add(new Limb(ProxyEntities.nextId(), i, bones.get(i), null, -1));
      }
      if (stands != null && stands.on().equals(bones.get(i).path())) {
        for (List<AnimCatalog.Bone> looks : seat < 0 ? stands.pieces() : List.of(stands.riders().get(seat))) {
          all.add(new Limb(ProxyEntities.nextId(), i, looks.get(0), looks.size() > 1 ? looks.get(1) : null, -1));
        }
      }
    }
    for (Map.Entry<String, PartLimbs> part : parts.entrySet()) {
      partColors.put(part.getKey(), part.getValue().rgb());
      for (AnimCatalog.Bone bone : part.getValue().bones()) {
        int src = -1;
        for (int i = 0; i < bones.size(); i++) {
          if (bones.get(i).path().equals(bone.path())) {
            src = i;
            break;
          }
        }
        if (src >= 0) {
          all.add(new Limb(ProxyEntities.nextId(), src, bone, null, part.getValue().rgb()));
        }
      }
    }
    if (hands) {
      all.add(new Limb(ProxyEntities.nextId(), bones.size(), null, null, -1));
      all.add(new Limb(ProxyEntities.nextId(), bones.size() + (fixedLeft ? 2 : 1), null, null, -1));
    }
    this.limbs = all.toArray(new Limb[0]);
  }

  @Override
  public Map<String, Integer> partColors() {
    return partColors;
  }

  protected static ItemStack item(String proxy, int cmd, int rgb) {
    return ITEMS.computeIfAbsent(proxy + ":" + cmd + ":" + rgb, key -> {
      org.bukkit.inventory.ItemStack stack = new org.bukkit.inventory.ItemStack(Material.valueOf(proxy));
      ItemMeta meta = stack.getItemMeta();
      meta.setCustomModelData(cmd);
      if (rgb >= 0 && meta instanceof LeatherArmorMeta leather) {
        leather.setColor(Color.fromRGB(rgb & 0xFFFFFF));
      }
      stack.setItemMeta(meta);
      return SpigotConversionUtil.fromBukkitItemStack(stack);
    });
  }

  protected static ItemStack limbItem(Limb limb, boolean hurt) {
    return limbItem(limb, limb.bone(), hurt);
  }

  protected static ItemStack limbItem(Limb limb, AnimCatalog.Bone bone, boolean hurt) {
    return hurt ? item(bone.hurtProxy(), bone.hurtCmd(), limb.rgb()) : item(bone.proxy(), bone.cmd(), limb.rgb());
  }
}
