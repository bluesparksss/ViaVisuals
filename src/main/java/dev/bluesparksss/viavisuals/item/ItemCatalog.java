package dev.bluesparksss.viavisuals.item;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import org.bukkit.Material;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

public final class ItemCatalog {

  public record SpearSpec(int inHandCmd, int stillCmd, int mobCmd, int frameCmdBase, int[] timeline, int chargeTicks,
                          int delayTicks, int attackDurationTicks, int frames, java.util.NavigableMap<Integer, int[]> jabs,
                          double armUpFrom, double armUpTo, Recoil recoil) {

    /** The push of a charge hit: a set of poses per group of charge ticks, ascending in starts. */
    public record Recoil(int[] starts, int firstFrame, int fromTick, int length) {
    }

    public int recoilCmdAt(int hitTick, int ticks) {
      int set = Arrays.binarySearch(recoil.starts(), hitTick);
      int from = Math.max(0, set >= 0 ? set : -set - 2);
      return frameCmdBase + recoil.firstFrame() + from * recoil.length() + ticks - recoil.fromTick();
    }

    public boolean recoils(int ticks) {
      return ticks >= recoil.fromTick() && ticks < recoil.fromTick() + recoil.length();
    }

    public int jabTicks(int wanted) {
      return Math.max(jabs.firstKey(), Math.min(jabs.lastKey(), wanted));
    }

    /** Whether the jab poses for other players are made for a raised arm at this tick. */
    public boolean armUp(int length, int tick) {
      double swing = (double) tick / length;
      return swing >= armUpFrom && swing < armUpTo;
    }

    public int jabCmdAt(int length, int tick) {
      int[] line = jabs.get(length);
      return tick >= line.length ? inHandCmd : frameCmdBase + line[Math.max(0, tick)];
    }

    public int frameCmdAt(int ticksHeld) {
      int idx = Math.max(0, Math.min(timeline.length - 1, ticksHeld));
      return frameCmdBase + timeline[idx];
    }
  }

  /** One model per sweep for other players, by the ticks left to brush. */
  public record BrushSpec(int ticks, int seenCmd, int[] sweep) {

    public int sweepAt(int ticksLeft) {
      return sweep[Math.floorMod(ticksLeft, sweep.length)];
    }
  }

  public record ItemEntry(
      String id,
      Material material,
      ProtocolVersion since,
      Material proxy,
      int cmd,
      Integer tint,
      SpearSpec spear,
      BrushSpec brush,
      boolean spawnEgg,
      boolean retexture
  ) {
  }

  private final Map<Material, ItemEntry> byMaterial;
  private final Map<Long, ItemEntry> byProxy;

  private ItemCatalog(Map<Material, ItemEntry> byMaterial, Map<Long, ItemEntry> byProxy) {
    this.byMaterial = byMaterial;
    this.byProxy = byProxy;
  }

  public static ItemCatalog load(InputStream input, Logger logger) throws IOException {
    JsonObject root;
    try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
      root = JsonParser.parseReader(reader).getAsJsonObject();
    }
    Map<Material, ItemEntry> byMat = new EnumMap<>(Material.class);
    Map<Long, ItemEntry> byPrx = new HashMap<>();
    int skipped = 0;
    for (JsonElement el : root.getAsJsonArray("items")) {
      JsonObject obj = el.getAsJsonObject();
      String id = obj.get("id").getAsString();
      Material mat = Material.matchMaterial(id);
      Material proxy = Material.matchMaterial(obj.get("proxy").getAsString());
      ProtocolVersion since = RegistrySince.protocolFor(obj.get("since").getAsString());
      if (mat == null || proxy == null || since == null) {
        skipped++;
        continue;
      }
      SpearSpec spear = null;
      if (obj.has("spear")) {
        JsonObject sp = obj.getAsJsonObject("spear");
        JsonArray tl = sp.getAsJsonArray("timeline");
        int[] timeline = ints(tl);
        java.util.NavigableMap<Integer, int[]> jabs = new java.util.TreeMap<>();
        for (var jab : sp.getAsJsonObject("jabTimelines").entrySet()) {
          jabs.put(Integer.parseInt(jab.getKey()), ints(jab.getValue().getAsJsonArray()));
        }
        spear = new SpearSpec(sp.get("inHandCmd").getAsInt(), sp.get("stillCmd").getAsInt(), sp.get("mobCmd").getAsInt(),
            sp.get("frameCmdBase").getAsInt(), timeline, sp.get("chargeTicks").getAsInt(), sp.get("delayTicks").getAsInt(), sp.get("attackDurationTicks").getAsInt(),
            sp.getAsJsonArray("frames").size(), jabs,
            sp.getAsJsonArray("armUp").get(0).getAsDouble(), sp.getAsJsonArray("armUp").get(1).getAsDouble(), recoil(sp.getAsJsonObject("recoil")));
      }
      BrushSpec brush = null;
      if (obj.has("brush")) {
        JsonObject br = obj.getAsJsonObject("brush");
        brush = new BrushSpec(br.get("ticks").getAsInt(), br.get("seenCmd").getAsInt(), ints(br.getAsJsonArray("sweep")));
      }
      ItemEntry ent = new ItemEntry(
          id, mat, since, proxy, obj.get("cmd").getAsInt(),
          obj.has("tint") ? obj.get("tint").getAsInt() : null,
          spear,
          brush,
          obj.has("spawnEgg") && obj.get("spawnEgg").getAsBoolean(),
          obj.has("retexture") && obj.get("retexture").getAsBoolean());
      byMat.put(mat, ent);
      byPrx.put(proxyKey(proxy, ent.cmd()), ent);
      if (brush != null) {
        for (int sweep : brush.sweep()) {
          byPrx.put(proxyKey(proxy, brush.seenCmd() + sweep), ent);
        }
      }
      if (spear != null) {
        byPrx.put(proxyKey(proxy, spear.inHandCmd()), ent);
        byPrx.put(proxyKey(proxy, spear.stillCmd()), ent);
        byPrx.put(proxyKey(proxy, spear.mobCmd()), ent);
        for (int frame = 0; frame < spear.frames(); frame++) {
          byPrx.put(proxyKey(proxy, spear.frameCmdBase() + frame), ent);
        }
      }
    }
    logger.info("Loaded " + byMat.size() + " backported item(s)" + (skipped > 0 ? " (" + skipped + " not on this server)" : ""));
    return new ItemCatalog(byMat, byPrx);
  }

  private static SpearSpec.Recoil recoil(JsonObject obj) {
    return new SpearSpec.Recoil(ints(obj.getAsJsonArray("starts")), obj.get("firstFrame").getAsInt(),
        obj.get("fromTick").getAsInt(), obj.get("length").getAsInt());
  }

  private static int[] ints(JsonArray arr) {
    int[] out = new int[arr.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = arr.get(i).getAsInt();
    }
    return out;
  }

  static long proxyKey(Material proxy, int cmd) {
    return ((long) proxy.ordinal() << 32) | (cmd & 0xFFFFFFFFL);
  }

  public Optional<ItemEntry> entry(Material mat) {
    return Optional.ofNullable(byMaterial.get(mat));
  }

  public Optional<ItemEntry> byProxy(Material proxy, int cmd) {
    return Optional.ofNullable(byProxy.get(proxyKey(proxy, cmd)));
  }

  public Collection<ItemEntry> entries() {
    return byMaterial.values();
  }

  public static boolean isNative(ItemEntry ent, ProtocolVersion client) {
    return client.newerThanOrEqualTo(ent.since())
        || !RegistrySince.get().existsOnServer(RegistrySince.Kind.ITEM, ent.id());
  }
}
