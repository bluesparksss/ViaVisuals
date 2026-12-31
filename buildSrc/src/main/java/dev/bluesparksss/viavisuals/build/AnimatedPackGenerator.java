package dev.bluesparksss.viavisuals.build;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Per-limb models for animated mobs. For every static entity appearance this also builds one item model per
 * rig part that owns cubes, in part-local space (axis aligned, pivot at the item centre), so the runtime can
 * pose each limb with a display transform from the rig data of tools/vanilla-models/DumpRig. Both model sets
 * live in the same pack; {@code animated-mobs} picks one at runtime.
 *
 * <p>Writes {@code anim-catalog.json} (appearance key to rig and bone models) and the rig / keyframe
 * resources the plugin loads ({@code anim/rigs/**}, {@code anim/animations/**}).
 */
final class AnimatedPackGenerator {

  /** Neutral items (all exist in 1.16) that carry bone models; legacy clients scan overrides linearly per render. */
  static final List<String> PROXIES = List.of(
      "STICK", "STRING", "FEATHER", "COAL", "CHARCOAL", "GOLD_NUGGET", "IRON_NUGGET", "GUNPOWDER", "BLAZE_POWDER",
      "GHAST_TEAR", "MAGMA_CREAM", "SPIDER_EYE", "SLIME_BALL", "LEATHER", "RABBIT_FOOT", "NAUTILUS_SHELL",
      "INK_SAC", "BONE", "FLINT_AND_STEEL", "SNOWBALL", "ENDER_PEARL", "FERMENTED_SPIDER_EYE", "GLISTERING_MELON_SLICE",
      "GOLDEN_CARROT", "REDSTONE", "LAPIS_LAZULI", "BONE_MEAL", "MELON_SLICE", "PUMPKIN_SEEDS", "WHEAT_SEEDS");
  private static final int SHARD = 450;
  private static final int CMD_TOP = 9000;
  static final String MODEL_DIR = "entity_bone";

  record Layer(String rigModel, String texVar, double inflate) {
  }

  private final EntityPackGenerator host;
  private final VanillaAssets assets;
  private final Path rigsDir;
  private final Path animationsDir;
  private final Consumer<String> logger;
  private final Map<String, JsonObject> rigs = new HashMap<>();
  private final Set<String> usedRigs = new TreeSet<>();

  /** Neck of an armor stand above its feet, full size and small; a small stand wears its helmet at 0.7. */
  private static final double NECK = 1.501 - 1.0 / 16;
  private static final double SMALL_NECK = 1.501 - 0.03125 - 0.7 * (1 + 1.0 / 16);
  private static final double SMALL = 0.7;
  /** Units of a head display translation per block: CustomHeadLayer draws the item at 0.625. */
  private static final double UNITS = 16 / 0.625;
  /** CustomHeadLayer raises the item a quarter block above the neck. */
  private static final double RAISED = 0.25 * UNITS;
  private static final double MAX_UNITS = 80;

  /**
   * Old clients hide an armor stand when the block around its feet leaves the screen. Limbs right below their own rider
   * would vanish, so those stands stand higher (and further forward, a camel's rider sits in front of the pivot of its
   * body) and the model hangs lower. Blocks to the right, up and to the front.
   */
  private static double[] standShift(String entityId, String rigModel, String path) {
    if (entityId.equals("nautilus") || entityId.equals("zombie_nautilus")) {
      return new double[] {0, 1.2, 0};
    }
    if (!entityId.startsWith("camel") || rigModel.endsWith("babyModel") || path.endsWith("_ear")) {
      return new double[3];
    }
    if (path.startsWith("/body/head")) {
      return new double[] {0, 1.9, 0};
    }
    return switch (path) {
      case "/body", "/body/saddle" -> new double[] {0, 1.0, 1.1};
      case "/body/hump" -> new double[] {0, 1.0, 0.55};
      default -> new double[] {0, 0.5, 0};
    };
  }

  private final Map<String, int[]> modelCache = new HashMap<>();
  private final JsonObject entities = new JsonObject();
  private int allocatedNormal;
  private int allocatedHurt;
  private int bones;
  private final Set<String> warned = new TreeSet<>();

  AnimatedPackGenerator(EntityPackGenerator host, VanillaAssets assets, Path rigsDir, Path animationsDir,
                        Consumer<String> logger) {
    this.host = host;
    this.assets = assets;
    this.rigsDir = rigsDir;
    this.animationsDir = animationsDir;
    this.logger = logger;
  }

  boolean available() {
    return Files.isDirectory(rigsDir);
  }

  private JsonObject rig(String model) throws IOException {
    JsonObject cached = rigs.get(model);
    if (cached != null) {
      return cached;
    }
    Path file = rigsDir.resolve(model + ".json");
    if (!Files.exists(file)) {
      if (warned.add(model)) {
        logger.accept("animated: no rig for " + model);
      }
      return null;
    }
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      JsonObject doc = JsonParser.parseReader(reader).getAsJsonObject();
      if (isEquipment(model)) {
        centreCovers(doc);
      }
      rigs.put(model, doc);
      return doc;
    }
  }

  private static void collect(JsonObject node, String path, Map<String, JsonObject> out) {
    out.put(path, node);
    for (JsonElement kid : node.getAsJsonArray("children")) {
      JsonObject kidObj = kid.getAsJsonObject();
      collect(kidObj, path + "/" + kidObj.get("name").getAsString(), out);
    }
  }

  /** Cumulative rest scale of every node (the renderer's own scale rides on the root part), keyed like {@link #collect}. */
  private static void restScales(JsonObject node, String path, double parent, Map<String, Double> out) {
    JsonArray pose = node.getAsJsonArray("pose");
    double own = Math.cbrt(Math.abs(pose.get(6).getAsDouble() * pose.get(7).getAsDouble() * pose.get(8).getAsDouble()));
    double scale = parent * (own < 1e-6 ? 1.0 : own);
    out.put(path, scale);
    for (JsonElement kid : node.getAsJsonArray("children")) {
      JsonObject kidObj = kid.getAsJsonObject();
      restScales(kidObj, path + "/" + kidObj.get("name").getAsString(), scale, out);
    }
  }

  private static boolean samePose(JsonObject a, JsonObject b) {
    for (String field : new String[] {"rest", "pose"}) {
      JsonArray x = a.getAsJsonArray(field);
      JsonArray y = b.getAsJsonArray(field);
      for (int i = 0; i < x.size(); i++) {
        // overlay models sit a fraction of a pixel off their base part (bogged clothing legs: 0.1)
        double tol = i < 3 ? 0.15 : 0.01;
        if (Math.abs(x.get(i).getAsDouble() - y.get(i).getAsDouble()) > tol) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Builds the bone models of one appearance. {@code texMap} maps "0" (base) and layer variables to staged
   * texture refs, exactly as in the static model.
   */
  void addAppearance(String entityId, String key, String rigModel, List<Layer> layers, JsonObject texMap, double frameY)
      throws IOException {
    JsonObject rig = rig(rigModel);
    if (rig == null) {
      return;
    }
    Map<String, JsonObject> baseNodes = new LinkedHashMap<>();
    collect(rig.getAsJsonObject("root"), "", baseNodes);
    Map<String, Double> rests = new LinkedHashMap<>();
    restScales(rig.getAsJsonObject("root"), "", 1.0, rests);
    Map<String, List<VanillaGeometry.Cube>> cubes = new LinkedHashMap<>();
    Map<String, JsonArray> elementsByBone = new LinkedHashMap<>();
    for (Map.Entry<String, JsonObject> ent : baseNodes.entrySet()) {
      JsonArray raw = ent.getValue().getAsJsonArray("cubes");
      if (raw.isEmpty()) {
        continue;
      }
      JsonArray elements = new JsonArray();
      VanillaGeometry.appendElements(elements, VanillaGeometry.cubesOfNode(raw, ent.getKey()),
          VanillaGeometry.Space.BONE, "#0", 0, null);
      elementsByBone.put(ent.getKey(), elements);
    }
    for (Layer layer : layers) {
      JsonObject layerRig = rig(layer.rigModel());
      if (layerRig == null) {
        continue;
      }
      boolean equipment = isEquipment(layer.rigModel());
      if (equipment) {
        graft(rig, layerRig);
        baseNodes.clear();
        collect(rig.getAsJsonObject("root"), "", baseNodes);
        restScales(rig.getAsJsonObject("root"), "", 1.0, rests);
      }
      Map<String, JsonObject> layerNodes = new LinkedHashMap<>();
      collect(layerRig.getAsJsonObject("root"), "", layerNodes);
      for (Map.Entry<String, JsonObject> ent : layerNodes.entrySet()) {
        JsonArray raw = ent.getValue().getAsJsonArray("cubes");
        if (raw.isEmpty()) {
          continue;
        }
        JsonObject baseNode = baseNodes.get(ent.getKey());
        if (baseNode == null || !samePose(baseNode, ent.getValue())) {
          if (warned.add(layer.rigModel() + ent.getKey())) {
            logger.accept("animated: layer " + layer.rigModel() + " part " + ent.getKey()
                + " does not match the base rig, skipped");
          }
          continue;
        }
        JsonArray added = new JsonArray();
        VanillaGeometry.appendElements(added, VanillaGeometry.cubesOfNode(raw, ent.getKey()),
            VanillaGeometry.Space.BONE, layer.texVar(), layer.inflate(), null);
        if (equipment) {
          VanillaGeometry.dropTransparent(added, host.stagedTextures(texMap));
        }
        added.forEach(elementsByBone.computeIfAbsent(ent.getKey(), k -> new JsonArray())::add);
      }
    }
    if (elementsByBone.isEmpty()) {
      return;
    }
    JsonObject hurtTex = host.hurtTextures(texMap);
    JsonObject boneOut = new JsonObject();
    for (Map.Entry<String, JsonArray> ent : elementsByBone.entrySet()) {
      JsonArray elements = ent.getValue();
      if (elements.isEmpty()) {
        continue;
      }
      VanillaGeometry.addBackFaces(elements, host.stagedTextures(texMap));
      double rest = rests.getOrDefault(ent.getKey(), 1.0);
      boneOut.add(ent.getKey(), limb(rigModel + "|" + ent.getKey(), elements, texMap, hurtTex, rest,
          standShift(entityId, rigModel, ent.getKey())));
    }
    JsonObject app = new JsonObject();
    app.addProperty("rig", rigModel);
    if (Math.abs(frameY - 1.501) > 1e-6) {
      app.addProperty("frameY", frameY);
    }
    app.add("bones", boneOut);
    if (entityId.equals("happy_ghast") && !rigModel.endsWith("babyModel")) {
      app.add("stands", ghastBody(rigModel, layers, texMap, hurtTex, rests.get(GHAST_BODY.get(0)), frameY));
    }
    usedRigs.add(rigModel);
    for (Layer layer : layers) {
      if (!isEquipment(layer.rigModel())) {
        usedRigs.add(layer.rigModel());
      }
    }
    JsonObject entity = entities.has(entityId) ? entities.getAsJsonObject(entityId) : new JsonObject();
    entities.add(entityId, entity);
    entity.add(key, app);
  }

  private JsonArray limb(String name, JsonArray elements, JsonObject texMap, JsonObject hurtTex, double rest, double[] shift)
      throws IOException {
    boolean small = fitForStand(elements.deepCopy(), rest, true) >= needed(rest, true);
    double[] hang = {-shift[0], -shift[1], -shift[2]};
    return register(name, elements, texMap, hurtTex, rest, small, shift, hang);
  }

  /**
   * Writes a limb and its hurt twin; returns {proxy, cmd, hurt proxy, hurt cmd, fit, small stand, neck x, y, z}.
   * {@code neck}: where the stand's neck goes, seen from the part; {@code hang}: the middle of the model seen from the neck.
   */
  private JsonArray register(String name, JsonArray elements, JsonObject texMap, JsonObject hurtTex, double rest, boolean small,
                             double[] neck, double[] hang) throws IOException {
    double fit = fitForStand(elements, rest, small);
    String sig = sha1((name + "|" + elements + "|" + texMap + "|" + small + java.util.Arrays.toString(hang))
        .getBytes(StandardCharsets.UTF_8)).substring(0, 14);
    int[] ids = modelCache.get(sig);
    if (ids == null) {
      int[] normal = allocate(false);
      int[] hurt = allocate(true);
      String ref = VanillaAssets.NS + ":" + MODEL_DIR + "/" + sig;
      assets.writeModel(ref, model(elements, texMap, fit, rest, small, hang));
      assets.writeModel(ref + "_h", model(elements, hurtTex, fit, rest, small, hang));
      host.overrides().add(new EntityPackGenerator.Override(PROXIES.get(normal[0]), normal[1], ref, false));
      host.overrides().add(new EntityPackGenerator.Override(PROXIES.get(hurt[0]), hurt[1], ref + "_h", false));
      ids = new int[] {normal[0], normal[1], hurt[0], hurt[1]};
      modelCache.put(sig, ids);
      bones++;
    }
    return record(ids, fit, small, neck);
  }

  private static JsonArray record(int[] ids, double fit, boolean small, double[] neck) {
    JsonArray rec = new JsonArray();
    for (int id : ids) {
      rec.add(id);
    }
    rec.add((float) fit);
    rec.add(small ? 1 : 0);
    for (int i = 0; i < 3 && (neck[0] != 0 || neck[1] != 0 || neck[2] != 0); i++) {
      rec.add(Math.round(neck[i] * 10000) / 10000.0);
    }
    return rec;
  }

  private static final List<String> GHAST_BODY = List.of("/body", "/harness", "/goggles");
  /** EntityTypes.HAPPY_GHAST passengerAttachments (x, z) and the eyes of a player on them. */
  private static final double[][] GHAST_SEATS = {{0, 1.7}, {-1.7, 0}, {0, -1.7}, {1.7, 0}};
  private static final double GHAST_EYES = 4.0 - 0.6 + 1.62;
  private static final double BELOW_EYES = 0.3;
  /** Feet of the stands of a body, seen from the feet of the ghast; one of them is on the screen whenever the body is. */
  private static final double[][] GHAST_STANDS = {{0, 3.6, 0}, {-1.5, 3.4, -1.5}, {1.5, 3.4, -1.5}, {-1.5, 3.4, 1.5}, {1.5, 3.4, 1.5},
      {-1.5, 0.6, -1.5}, {1.5, 0.6, -1.5}, {-1.5, 0.6, 1.5}, {1.5, 0.6, 1.5}};
  /** Each body is a little larger (pixels) than the next one, so two of them never fight for the same pixel. */
  private static final double SHELL = 0.016;

  /**
   * Body, harness and goggles of a happy ghast do not move against each other, so clients without displays get them as one
   * model: on stands of their own they shake against each other in every turn. One stand leaves the screen long before four
   * blocks of ghast do, so several stands wear the same whole body. For a rider the camera has a fixed place on the ghast:
   * a stand right there is never hidden.
   */
  private JsonObject ghastBody(String rigModel, List<Layer> layers, JsonObject texMap, JsonObject hurtTex, double rest,
                               double frameY) throws IOException {
    JsonObject root = rig(rigModel).getAsJsonObject("root");
    double middle = frameY - (root.getAsJsonArray("pose").get(1).getAsDouble()
        + part(rigModel, GHAST_BODY.get(0)).getAsJsonArray("pose").get(1).getAsDouble() * rest) / 16;
    JsonArray pieces = new JsonArray();
    for (int i = 0; i < GHAST_STANDS.length; i++) {
      double[] feet = GHAST_STANDS[i];
      double[] neck = {feet[0], feet[1] - middle + NECK, feet[2]};
      double grow = (GHAST_STANDS.length - 1 - i) * SHELL;
      JsonArray looks = new JsonArray();
      for (boolean ridden : new boolean[] {false, true}) {
        looks.add(ghastLimb("body" + i, ghastCubes(rigModel, layers, texMap, ridden, grow), texMap, hurtTex, rest, neck));
      }
      pieces.add(looks);
    }
    JsonArray riders = new JsonArray();
    for (double[] seat : GHAST_SEATS) {
      double[] neck = {seat[0], GHAST_EYES - BELOW_EYES - middle + NECK, seat[1]};
      JsonArray looks = new JsonArray();
      looks.add(ghastLimb("rider", ghastCubes(rigModel, layers, texMap, true, 0), texMap, hurtTex, rest, neck));
      riders.add(looks);
    }
    JsonObject out = new JsonObject();
    JsonArray covers = new JsonArray();
    GHAST_BODY.forEach(covers::add);
    out.add("covers", covers);
    out.addProperty("on", GHAST_BODY.get(0));
    out.addProperty("flag", "isRidden");
    out.add("pieces", pieces);
    out.add("riders", riders);
    return out;
  }

  private JsonObject part(String rigModel, String path) throws IOException {
    JsonObject rig = rig(rigModel);
    if (rig == null) {
      return null;
    }
    Map<String, JsonObject> nodes = new LinkedHashMap<>();
    collect(rig.getAsJsonObject("root"), "", nodes);
    return nodes.get(path);
  }

  private static double[] pose(JsonObject rig, String path, JsonObject node, boolean ridden) {
    double[] pose = new double[6];
    for (int i = 0; i < 6; i++) {
      pose[i] = node.getAsJsonArray("pose").get(i).getAsDouble();
    }
    if (ridden && rig.has("flags") && rig.get("flags").isJsonObject() && rig.getAsJsonObject("flags").has("isRidden")) {
      JsonObject moves = rig.getAsJsonObject("flags").getAsJsonObject("isRidden").getAsJsonObject("values")
          .getAsJsonObject("true").getAsJsonObject("d");
      if (moves.has(path)) {
        moves.getAsJsonObject(path).entrySet().forEach(e -> pose[Integer.parseInt(e.getKey())] += e.getValue().getAsDouble());
      }
    }
    return pose;
  }

  /** The elements of body, harness and goggles in the space of the body. */
  private JsonArray ghastCubes(String rigModel, List<Layer> layers, JsonObject texMap, boolean ridden, double grow)
      throws IOException {
    List<Layer> all = new ArrayList<>();
    all.add(new Layer(rigModel, "#0", 0));
    all.addAll(layers);
    double[] body = pose(rig(rigModel), GHAST_BODY.get(0), part(rigModel, GHAST_BODY.get(0)), false);
    JsonArray elements = new JsonArray();
    for (Layer layer : all) {
      for (String path : GHAST_BODY) {
        JsonObject node = part(layer.rigModel(), path);
        if (node == null || node.getAsJsonArray("cubes").isEmpty()) {
          continue;
        }
        JsonArray cubes = CubeCuts.moved(node.getAsJsonArray("cubes"), pose(rig(layer.rigModel()), path, node, ridden), body);
        JsonArray added = new JsonArray();
        VanillaGeometry.appendElements(added, VanillaGeometry.cubesOfNode(cubes, path), VanillaGeometry.Space.BONE,
            layer.texVar(), layer.inflate() + grow, null);
        if (isEquipment(layer.rigModel())) {
          VanillaGeometry.dropTransparent(added, host.stagedTextures(texMap));
        }
        elements.addAll(added);
      }
    }
    VanillaGeometry.addBackFaces(elements, host.stagedTextures(texMap));
    return elements;
  }

  private JsonArray ghastLimb(String name, JsonArray elements, JsonObject texMap, JsonObject hurtTex, double rest, double[] neck)
      throws IOException {
    double[] hang = {-neck[0], -neck[1], -neck[2]};
    // a display can only be moved by 80 units, the rest goes into the model
    double more = Math.min(0, hang[1] + (MAX_UNITS - RAISED) / UNITS);
    hang[1] -= more;
    VanillaGeometry.translate(elements, 0, more * 16 / rest, 0);
    return register(name, elements, texMap, hurtTex, rest, false, neck, hang);
  }

  /**
   * A cover as large as the harness (64 px) that hangs from its edge exceeds what an armor stand head can show, so its
   * pivot moves to the middle. Only for parts that never turn.
   */
  private static void centreCovers(JsonObject rig) {
    for (JsonElement kid : rig.getAsJsonObject("root").getAsJsonArray("children")) {
      JsonObject node = kid.getAsJsonObject();
      if (!node.get("name").getAsString().equals("harness")) {
        continue;
      }
      double low = Double.MAX_VALUE;
      double high = -Double.MAX_VALUE;
      for (JsonArray vertex : vertices(node)) {
        low = Math.min(low, vertex.get(1).getAsDouble());
        high = Math.max(high, vertex.get(1).getAsDouble());
      }
      double middle = (low + high) / 2;
      for (JsonArray vertex : vertices(node)) {
        vertex.set(1, new com.google.gson.JsonPrimitive(vertex.get(1).getAsDouble() - middle));
      }
      for (String field : List.of("rest", "pose")) {
        JsonArray at = node.getAsJsonArray(field);
        at.set(1, new com.google.gson.JsonPrimitive(at.get(1).getAsDouble() + middle * 16));
      }
    }
  }

  private static List<JsonArray> vertices(JsonObject node) {
    List<JsonArray> out = new ArrayList<>();
    for (JsonElement cube : node.getAsJsonArray("cubes")) {
      for (JsonElement polygon : cube.getAsJsonObject().getAsJsonArray("polygons")) {
        polygon.getAsJsonObject().getAsJsonArray("vertices").forEach(vertex -> out.add(vertex.getAsJsonArray()));
      }
    }
    return out;
  }

  static boolean isEquipment(String model) {
    return model.contains("/equip_");
  }

  /**
   * Adds the parts only the equipment model has (harness, saddle, reins) to the base rig, together with the
   * flags that move or show them. The new nodes own no cubes, so other appearances of the rig stay as they are.
   */
  private static void graft(JsonObject rig, JsonObject layerRig) {
    if (!graftNode(rig.getAsJsonObject("root"), layerRig.getAsJsonObject("root")) || !layerRig.has("flags")) {
      return;
    }
    if (!rig.has("flags") || !rig.get("flags").isJsonObject()) {
      rig.add("flags", new JsonObject());
    }
    JsonObject flags = rig.getAsJsonObject("flags");
    for (Map.Entry<String, JsonElement> flag : layerRig.getAsJsonObject("flags").entrySet()) {
      if (!flags.has(flag.getKey())) {
        flags.add(flag.getKey(), flag.getValue().deepCopy());
        continue;
      }
      JsonObject have = flags.getAsJsonObject(flag.getKey()).getAsJsonObject("values");
      for (Map.Entry<String, JsonElement> val : flag.getValue().getAsJsonObject().getAsJsonObject("values").entrySet()) {
        if (!have.has(val.getKey())) {
          have.add(val.getKey(), val.getValue().deepCopy());
          continue;
        }
        JsonObject mine = have.getAsJsonObject(val.getKey());
        for (String field : List.of("d", "vis")) {
          JsonObject to = mine.has(field) ? mine.getAsJsonObject(field) : new JsonObject();
          val.getValue().getAsJsonObject().getAsJsonObject(field).entrySet().forEach(e -> to.add(e.getKey(), e.getValue()));
          mine.add(field, to);
        }
      }
    }
  }

  private static boolean graftNode(JsonObject base, JsonObject layer) {
    boolean added = false;
    JsonArray kids = base.getAsJsonArray("children");
    Map<String, JsonObject> byName = new LinkedHashMap<>();
    for (JsonElement kid : kids) {
      byName.put(kid.getAsJsonObject().get("name").getAsString(), kid.getAsJsonObject());
    }
    for (JsonElement kid : layer.getAsJsonArray("children")) {
      JsonObject node = kid.getAsJsonObject();
      JsonObject mine = byName.get(node.get("name").getAsString());
      if (mine != null) {
        added |= graftNode(mine, node);
      } else {
        JsonObject copy = node.deepCopy();
        stripCubes(copy);
        kids.add(copy);
        added = true;
      }
    }
    return added;
  }

  /**
   * {proxy index, custom model data}: highest CMD first within a shard (legacy clients test from the last
   * override). Hurt twins fill shards from the end of {@link #PROXIES} so they never slow down normal lookups.
   */
  private int[] allocate(boolean hurt) {
    int idx = hurt ? allocatedHurt++ : allocatedNormal++;
    int shard = idx / SHARD;
    int proxy = hurt ? PROXIES.size() - 1 - shard : shard;
    if (proxy < 0 || proxy >= PROXIES.size() || usedShards() > PROXIES.size()) {
      throw new IllegalStateException("animated bone models exceed " + PROXIES.size() * SHARD + " entries");
    }
    return new int[] {proxy, CMD_TOP - (idx % SHARD)};
  }

  private static final String TINT_PROXY = "LEATHER_HORSE_ARMOR";
  private static final int TINT_CMD_BASE = 600000;
  private int tintBones;

  /**
   * Overlay limbs for a tinted part (collar, dyed wool): the base rig's cubes with the overlay texture, kept only
   * where the texture has pixels, on a dyed leather horse armor item. Catalog key = the static part key.
   */
  void addTintedPart(String entityId, String partKey, String rigModel, String baseRigModel, String texRef, double inflate)
      throws IOException {
    JsonObject rig = rig(rigModel);
    JsonObject baseRig = rig(baseRigModel);
    if (rig == null || baseRig == null) {
      return;
    }
    Map<String, JsonObject> baseNodes = new LinkedHashMap<>();
    collect(baseRig.getAsJsonObject("root"), "", baseNodes);
    Map<String, Double> rests = new LinkedHashMap<>();
    restScales(baseRig.getAsJsonObject("root"), "", 1.0, rests);
    JsonObject texMap = new JsonObject();
    texMap.addProperty("0", texRef);
    Map<String, JsonObject> nodes = new LinkedHashMap<>();
    collect(rig.getAsJsonObject("root"), "", nodes);
    JsonObject hurtTex = host.hurtTextures(texMap);
    JsonObject boneOut = new JsonObject();
    for (Map.Entry<String, JsonObject> ent : nodes.entrySet()) {
      JsonArray raw = ent.getValue().getAsJsonArray("cubes");
      JsonObject baseNode = baseNodes.get(ent.getKey());
      if (raw.isEmpty() || baseNode == null || baseNode.getAsJsonArray("cubes").isEmpty()
          || !samePose(baseNode, ent.getValue())) {
        continue;
      }
      JsonArray elements = new JsonArray();
      VanillaGeometry.appendElements(elements, VanillaGeometry.cubesOfNode(raw, ent.getKey()),
          VanillaGeometry.Space.BONE, "#0", inflate, null);
      VanillaGeometry.dropTransparent(elements, host.stagedTextures(texMap));
      if (elements.isEmpty()) {
        continue;
      }
      for (JsonElement el : elements) {
        for (Map.Entry<String, JsonElement> face : el.getAsJsonObject().getAsJsonObject("faces").entrySet()) {
          face.getValue().getAsJsonObject().addProperty("tintindex", 0);
        }
      }
      double rest = rests.getOrDefault(ent.getKey(), 1.0);
      boolean small = fitForStand(elements.deepCopy(), rest, true) >= needed(rest, true);
      double fit = fitForStand(elements, rest, small);
      int cmd = TINT_CMD_BASE + tintBones++;
      String sig = sha1((rigModel + "|" + ent.getKey() + "|" + partKey + "|" + elements).getBytes(StandardCharsets.UTF_8))
          .substring(0, 14);
      String ref = VanillaAssets.NS + ":" + MODEL_DIR + "/t_" + sig;
      assets.writeModel(ref, model(elements, texMap, fit, rest, small, new double[3]));
      assets.writeModel(ref + "_h", model(elements, hurtTex, fit, rest, small, new double[3]));
      host.overrides().add(new EntityPackGenerator.Override(TINT_PROXY, cmd, ref, true));
      host.overrides().add(new EntityPackGenerator.Override(TINT_PROXY, cmd + EntityPackGenerator.HURT_OFFSET, ref + "_h", true));
      boneOut.add(ent.getKey(), record(new int[] {PROXIES.size(), cmd, PROXIES.size(), cmd + EntityPackGenerator.HURT_OFFSET},
          fit, small, new double[3]));
    }
    if (boneOut.isEmpty()) {
      return;
    }
    JsonObject app = new JsonObject();
    app.addProperty("rig", baseRigModel);
    app.addProperty("tint", true);
    app.add("bones", boneOut);
    usedRigs.add(baseRigModel);
    JsonObject entity = entities.has(entityId) ? entities.getAsJsonObject(entityId) : new JsonObject();
    entities.add(entityId, entity);
    entity.add(partKey, app);
  }

  private int usedShards() {
    return (allocatedNormal + SHARD - 1) / SHARD + (allocatedHurt + SHARD - 1) / SHARD;
  }

  /**
   * Fits the limb into the legacy bounds and returns the total compression (below 1) or enlargement (above 1). A helmet
   * model can be scaled by at most 4, so a limb whose renderer scale is large (happy ghast 4) is drawn bigger in
   * the model instead.
   */
  private static double fitForStand(JsonArray elements, double rest, boolean small) {
    double fit = VanillaGeometry.fitAroundCenter(elements);
    double needed = needed(rest, small);
    if (fit < needed) {
      fit *= VanillaGeometry.growAroundCenter(elements, needed / fit * 1.0001);
    }
    return fit;
  }

  private static double needed(double rest, boolean small) {
    return 0.4 * rest / (small ? SMALL : 1);
  }

  private static JsonObject model(JsonArray elements, JsonObject texMap, double fit, double rest, boolean small, double[] hang) {
    JsonObject model = new JsonObject();
    JsonObject textures = texMap.deepCopy();
    textures.addProperty("particle", texMap.get("0").getAsString());
    model.add("textures", textures);
    model.add("elements", elements.deepCopy());
    JsonObject display = new JsonObject();
    JsonObject fixed = new JsonObject();
    fixed.add("rotation", VanillaGeometry.vec(0, 180, 0));
    fixed.add("translation", VanillaGeometry.vec(0, 0, 0));
    fixed.add("scale", VanillaGeometry.vec(1, 1, 1));
    display.add("fixed", fixed);
    // armor-stand helmet (clients without displays): 1.6 makes the scale 1.0, and the part's rest scale (the renderer's
    // own scale) rides on it because a stand cannot take the solved scale
    double size = small ? SMALL : 1;
    double headScale = Math.min(4.0, 1.6 * rest / fit / size);
    double units = UNITS / size;
    JsonObject head = new JsonObject();
    head.add("rotation", VanillaGeometry.vec(0, 180, 0));
    head.add("translation", VanillaGeometry.vec(-hang[0] * units, hang[1] * units - RAISED, -hang[2] * units));
    head.add("scale", VanillaGeometry.vec(headScale, headScale, headScale));
    display.add("head", head);
    model.add("display", display);
    return model;
  }

  /** Writes anim-catalog.json plus the stripped rigs and keyframe animations under {@code outDir}. */
  void write(Path outDir) throws IOException {
    verifyBones();
    JsonObject catalog = new JsonObject();
    JsonArray proxies = new JsonArray();
    PROXIES.forEach(proxies::add);
    proxies.add(TINT_PROXY);
    catalog.add("proxies", proxies);
    catalog.add("entities", entities);
    Files.createDirectories(outDir);
    Files.writeString(outDir.resolve("anim-catalog.json"),
        new GsonBuilder().disableHtmlEscaping().create().toJson(catalog), StandardCharsets.UTF_8);
    Path rigOut = outDir.resolve("anim/rigs");
    for (String model : usedRigs) {
      JsonObject doc = rig(model);
      if (doc == null) {
        continue;
      }
      JsonObject copy = doc.deepCopy();
      copy.remove("golden");
      dropKeyframeWalk(copy);
      stripCubes(copy.getAsJsonObject("root"));
      Path dst = rigOut.resolve(model + ".json");
      Files.createDirectories(dst.getParent());
      Files.writeString(dst, copy.toString(), StandardCharsets.UTF_8);
    }
    if (Files.isDirectory(animationsDir)) {
      Path animOut = outDir.resolve("anim/animations");
      Files.createDirectories(animOut);
      try (var stream = Files.list(animationsDir)) {
        for (Path file : stream.filter(f -> f.toString().endsWith(".json")).toList()) {
          Files.copy(file, animOut.resolve(file.getFileName().toString()),
              java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
    logger.accept("Generated " + bones + " animated bone model(s) across " + usedShards() + " proxy shard(s) for "
        + entities.size() + " entity type(s), " + usedRigs.size() + " rig(s)");
  }

  /** Every limb in the catalog must be a part of its rig, or the runtime would silently skip it. */
  private void verifyBones() throws IOException {
    for (Map.Entry<String, JsonElement> ent : entities.entrySet()) {
      for (Map.Entry<String, JsonElement> app : ent.getValue().getAsJsonObject().entrySet()) {
        JsonObject ao = app.getValue().getAsJsonObject();
        JsonObject rigDoc = rig(ao.get("rig").getAsString());
        Map<String, JsonObject> nodes = new LinkedHashMap<>();
        collect(rigDoc.getAsJsonObject("root"), "", nodes);
        for (String path : ao.getAsJsonObject("bones").keySet()) {
          if (!nodes.containsKey(path)) {
            throw new IOException("animated " + ent.getKey() + " / " + app.getKey() + ": no part " + path + " in rig "
                + ao.get("rig").getAsString());
          }
        }
      }
    }
  }

  /** Model fields whose keyframe walk replaces the sampled sinusoid walk (the driver plays them at runtime). */
  private static final Set<String> KEYFRAME_WALK = Set.of("walkAnimation", "swimAnimation", "walkWithItemAnimation",
      "sniffSearchAnimation", "babyWalkAnimation");

  private static void dropKeyframeWalk(JsonObject rig) {
    JsonObject kf = rig.has("keyframes") && rig.get("keyframes").isJsonObject() ? rig.getAsJsonObject("keyframes") : null;
    if (kf == null || KEYFRAME_WALK.stream().noneMatch(kf::has)) {
      return;
    }
    removeWalk(rig);
    if (rig.has("flags") && rig.get("flags").isJsonObject()) {
      for (JsonElement fe : rig.getAsJsonObject("flags").asMap().values()) {
        for (JsonElement ve : fe.getAsJsonObject().getAsJsonObject("values").asMap().values()) {
          JsonObject mode = ve.getAsJsonObject().has("mode") ? ve.getAsJsonObject().getAsJsonObject("mode") : null;
          if (mode != null) {
            removeWalk(mode);
          }
        }
      }
    }
  }

  private static void removeWalk(JsonObject o) {
    o.remove("walk");
    o.remove("walkLevels");
  }

  private static void stripCubes(JsonObject node) {
    node.add("cubes", new JsonArray());
    for (JsonElement kid : node.getAsJsonArray("children")) {
      stripCubes(kid.getAsJsonObject());
    }
  }

  private static String sha1(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
    } catch (java.security.NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  /** Proxy material names, for the runtime catalog consumer. */
  static List<String> proxies() {
    return new ArrayList<>(PROXIES);
  }
}
