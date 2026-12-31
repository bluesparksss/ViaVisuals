package dev.bluesparksss.viavisuals.entity.anim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public final class AnimCatalog {

  /** {@code neck}: where the neck of an armor stand wearing the part goes, in blocks and seen from the part. */
  public record Bone(String path, String proxy, int cmd, String hurtProxy, int hurtCmd, float fit, boolean small, double[] neck) {
  }

  /**
   * Parts that armor stand clients get as one body: {@code pieces} replace the {@code covers} parts and follow the part
   * {@code on}, a rider gets the piece of its seat instead. The second look of a piece is for a mob with {@code flag}.
   */
  public record Stands(java.util.Set<String> covers, String on, String flag, List<List<Bone>> pieces, List<List<Bone>> riders) {
  }

  public record Appearance(String rigId, double frameY, List<Bone> bones, Stands stands) {
  }

  private final Map<String, Map<String, Appearance>> byEntity = new HashMap<>();
  private final Function<String, InputStream> resources;
  private final Map<String, RigData> rigs = new ConcurrentHashMap<>();
  private final Map<String, KeyframeAnim> animations = new ConcurrentHashMap<>();
  private final Map<String, double[]> leftHand = new HashMap<>();

  private AnimCatalog(Function<String, InputStream> resources) {
    this.resources = resources;
  }

  public static AnimCatalog load(Function<String, InputStream> resources) throws IOException {
    InputStream in = resources.apply("anim-catalog.json");
    if (in == null) {
      return null;
    }
    AnimCatalog cat = new AnimCatalog(resources);
    try (InputStream is = in) {
      JsonObject root = JsonParser.parseReader(new InputStreamReader(is, StandardCharsets.UTF_8)).getAsJsonObject();
      List<String> proxies = new ArrayList<>();
      for (JsonElement el : root.getAsJsonArray("proxies")) {
        proxies.add(el.getAsString());
      }
      for (Map.Entry<String, JsonElement> ent : root.getAsJsonObject("entities").entrySet()) {
        Map<String, Appearance> apps = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> app : ent.getValue().getAsJsonObject().entrySet()) {
          JsonObject ao = app.getValue().getAsJsonObject();
          List<Bone> bones = new ArrayList<>();
          for (Map.Entry<String, JsonElement> be : ao.getAsJsonObject("bones").entrySet()) {
            bones.add(bone(be.getKey(), be.getValue().getAsJsonArray(), proxies));
          }
          apps.put(app.getKey(), new Appearance(ao.get("rig").getAsString(),
              ao.has("frameY") ? ao.get("frameY").getAsDouble() : PoseSolver.ROOT_Y, List.copyOf(bones),
              ao.has("stands") ? stands(ao.getAsJsonObject("stands"), proxies) : null));
        }
        cat.byEntity.put(ent.getKey(), apps);
      }
    }
    cat.loadLeftHand();
    return cat;
  }

  private static Bone bone(String path, JsonArray rec, List<String> proxies) {
    double[] neck = new double[3];
    for (int i = 0; i < 3 && rec.size() > 6 + i; i++) {
      neck[i] = rec.get(6 + i).getAsDouble();
    }
    return new Bone(path, proxies.get(rec.get(0).getAsInt()), rec.get(1).getAsInt(), proxies.get(rec.get(2).getAsInt()),
        rec.get(3).getAsInt(), rec.get(4).getAsFloat(), rec.get(5).getAsInt() == 1, neck);
  }

  private static Stands stands(JsonObject so, List<String> proxies) {
    java.util.Set<String> covers = new java.util.HashSet<>();
    so.getAsJsonArray("covers").forEach(el -> covers.add(el.getAsString()));
    return new Stands(covers, so.get("on").getAsString(), so.get("flag").getAsString(),
        looks(so.getAsJsonArray("pieces"), proxies), looks(so.getAsJsonArray("riders"), proxies));
  }

  private static List<List<Bone>> looks(JsonArray all, List<String> proxies) {
    List<List<Bone>> out = new ArrayList<>();
    for (JsonElement one : all) {
      List<Bone> looks = new ArrayList<>();
      one.getAsJsonArray().forEach(el -> looks.add(bone("", el.getAsJsonArray(), proxies)));
      out.add(looks);
    }
    return out;
  }

  private void loadLeftHand() throws IOException {
    InputStream in = resources.apply("left-hand.json");
    if (in == null) {
      return;
    }
    try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
      for (JsonElement el : JsonParser.parseReader(reader).getAsJsonArray()) {
        JsonArray nums = el.getAsJsonObject().getAsJsonArray("transform");
        double[] t = new double[6];
        for (int i = 0; i < 6; i++) {
          t[i] = nums.get(i).getAsDouble();
        }
        for (JsonElement id : el.getAsJsonObject().getAsJsonArray("items")) {
          leftHand.put(id.getAsString(), t);
        }
      }
    }
  }

  public double[] leftHand(String itemId) {
    return leftHand.get(itemId);
  }

  public Appearance appearance(String entityId, String key) {
    Map<String, Appearance> apps = byEntity.get(entityId);
    if (apps == null) {
      return null;
    }
    Appearance app = apps.get(key);
    if (app == null) {
      int pose = key.indexOf(";pose=");
      if (pose > 0) {
        app = apps.get(key.substring(0, pose));
      }
    }
    return app;
  }

  public boolean has(String entityId) {
    return byEntity.containsKey(entityId);
  }

  public RigData rig(String rigId) {
    return rigs.computeIfAbsent(rigId, id -> {
      try (InputStream in = resources.apply("anim/rigs/" + id + ".json")) {
        if (in == null) {
          throw new IllegalStateException("missing rig " + id);
        }
        return RigData.parse(id, JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject());
      } catch (IOException ex) {
        throw new IllegalStateException(ex);
      }
    });
  }

  public KeyframeAnim animation(String id) {
    return animations.computeIfAbsent(id, key -> {
      try (InputStream in = resources.apply("anim/animations/" + key + ".json")) {
        if (in == null) {
          throw new IllegalStateException("missing animation " + key);
        }
        return KeyframeAnim.parse(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject());
      } catch (IOException ex) {
        throw new IllegalStateException(ex);
      }
    });
  }
}
