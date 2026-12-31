package dev.bluesparksss.viavisuals.build;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.imageio.ImageIO;

/**
 * Boats in three models: the hull and two paddles, which are straight in their own space and get their tilt from the
 * display transform. The runtime puts them on a real jungle boat of the client, whose texture this pack makes invisible.
 */
final class BoatPackGenerator {

  static final String HIDDEN_WOOD = "jungle";
  /** Where the feet of the armor stand are, seen from the boat (blocks: up, forward). */
  static final double[][] SEATS = {{-0.1, 0}, {-0.1, -0.6}, {0.9, 0}, {0.9, 0.2}, {0.9, -0.6}};
  static final int PHASES = 16;
  static final List<String> PROXIES = List.of("SUGAR", "DRIED_KELP", "SHULKER_SHELL", "POPPED_CHORUS_FRUIT", "BEETROOT_SEEDS");
  private static final int CMD = 7000;
  private static final double RIM = 0.375;
  /** The water mask of a boat ends 0.9 px above the deck of a raft, which has no mask of its own. */
  private static final double RAFT_LIFT = 1 / 16.0;
  private static final double STAND_HEAD = 1.6885;
  private static final double HEAD_SCALE = 1.6;
  private static final double[][] TO_ITEM = {{0, 0, 1}, {0, -1, 0}, {1, 0, 0}};
  private static final double[][] HEAD_TURN = {{-1, 0, 0}, {0, 1, 0}, {0, 0, -1}};

  private final EntityPackGenerator entities;
  private final VanillaAssets assets;
  private final Path geometry;
  private final Map<String, String> history;
  private final int[] used = new int[PROXIES.size()];

  BoatPackGenerator(EntityPackGenerator entities, VanillaAssets assets, Path geometry, Map<String, String> history) {
    this.entities = entities;
    this.assets = assets;
    this.geometry = geometry;
    this.history = history;
  }

  JsonObject generate(JsonObject specs) throws IOException {
    JsonObject paddles = new JsonObject();
    JsonObject looks = new JsonObject();
    for (Map.Entry<String, JsonElement> ent : new TreeMap<>(specs.asMap()).entrySet()) {
      if (!ent.getValue().isJsonObject() || !ent.getValue().getAsJsonObject().has("boat")) {
        continue;
      }
      JsonObject spec = ent.getValue().getAsJsonObject();
      String wood = spec.get("boat").getAsString();
      boolean chest = spec.has("chest");
      if (!paddles.has(wood)) {
        paddles.add(wood, paddles(wood, spec.has("raft") ? -4 : -5, spec.has("raft") ? RAFT_LIFT : 0));
      }
      looks.add(ent.getKey(), hull(ent.getKey(), wood, chest, spec.has("raft") ? RAFT_LIFT : 0));
    }
    hide("boat", 128, 64);
    hide("chest_boat", 128, 128);
    JsonArray proxies = new JsonArray();
    PROXIES.forEach(proxies::add);
    JsonObject out = new JsonObject();
    out.add("proxies", proxies);
    out.add("looks", looks);
    out.add("paddles", paddles);
    return out;
  }

  private void hide(String kind, int width, int height) throws IOException {
    Path dst = assets.stagingRoot().resolve("assets/minecraft/textures/entity/" + kind + "/" + HIDDEN_WOOD + ".png");
    Files.createDirectories(dst.getParent());
    ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", dst.toFile());
  }

  private JsonObject hull(String id, String wood, boolean chest, double lift) throws IOException {
    String kind = chest ? "chest_boat" : "boat";
    JsonArray elements = new JsonArray();
    VanillaGeometry.appendElements(elements, cubes(kind, wood), VanillaGeometry.Space.BOAT, "#0", 0,
        part -> !part.endsWith("_paddle"));
    JsonObject textures = textures(kind, wood);
    VanillaGeometry.addBackFaces(elements, entities.stagedTextures(textures));
    double grow = 1.0 / EntityPackGenerator.fit(elements).scale();
    double[] at = {0, 0.5 * grow + lift, 0};
    double[][] straight = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
    JsonArray cmds = new JsonArray();
    String base = VanillaAssets.NS + ":entity/boat/" + id;
    for (int seat = 0; seat < SEATS.length; seat++) {
      cmds.add(model(base, seat == 0 ? elements : null, textures, base + "_" + seat, 0, seat, at, straight, grow));
    }
    JsonObject out = new JsonObject();
    out.addProperty("since", history.getOrDefault("minecraft:entity/" + kind + "/" + wood, "1.16"));
    out.addProperty("wood", wood);
    out.add("at", VanillaGeometry.vec(at));
    out.add("models", cmds);
    return out;
  }

  private JsonArray paddles(String wood, double pivotY, double lift) throws IOException {
    JsonArray sides = new JsonArray();
    JsonObject textures = textures("boat", wood);
    for (boolean left : new boolean[] {true, false}) {
      String side = left ? "left" : "right";
      double[] pivot = {3 / 16.0, pivotY / 16.0, (left ? 9 : -9) / 16.0};
      JsonArray elements = new JsonArray();
      VanillaGeometry.appendElements(elements, straighten(cubes("boat", wood), side + "_paddle", pivot, left),
          VanillaGeometry.Space.BOAT, "#0", 0, null);
      VanillaGeometry.addBackFaces(elements, entities.stagedTextures(textures));
      double[] at = apply(TO_ITEM, pivot);
      at[1] += RIM + lift;
      String base = VanillaAssets.NS + ":entity/boat/" + wood + "_" + side;
      JsonArray turns = new JsonArray();
      JsonArray cmds = new JsonArray();
      for (int seat = 0; seat < SEATS.length; seat++) {
        JsonArray row = new JsonArray();
        for (int phase = 0; phase < PHASES; phase++) {
          double[][] turn = mul(mul(TO_ITEM, rowing(phase * Math.PI / 8, left)), transpose(TO_ITEM));
          if (seat == 0) {
            turns.add(VanillaGeometry.vec(quaternion(turn)));
          }
          if (seat == 0 && phase > 0) {
            continue;
          }
          row.add(model(base, seat == 0 ? elements : null, textures, base + "_" + seat + "_" + phase,
              phase == 0 ? 0 : seat, seat, at, turn, 1));
        }
        cmds.add(row);
      }
      JsonObject out = new JsonObject();
      out.add("at", VanillaGeometry.vec(at));
      out.add("turns", turns);
      out.add("models", cmds);
      sides.add(out);
    }
    return sides;
  }

  private JsonArray model(String base, JsonArray elements, JsonObject textures, String ref, int proxy, int seat,
                          double[] at, double[][] turn, double grow) throws IOException {
    JsonObject display = new JsonObject();
    JsonObject model = new JsonObject();
    String name = ref;
    if (elements != null) {
      name = base;
      JsonObject tex = textures.deepCopy();
      tex.addProperty("particle", textures.get("0").getAsString());
      model.add("textures", tex);
      model.add("elements", elements);
      JsonObject fixed = new JsonObject();
      fixed.add("rotation", VanillaGeometry.vec(0, 180, 0));
      fixed.add("scale", VanillaGeometry.vec(grow, grow, grow));
      display.add("fixed", fixed);
    } else {
      model.addProperty("parent", base);
    }
    double[] off = apply(HEAD_TURN, new double[] {at[0], at[1] - SEATS[seat][0] - STAND_HEAD, at[2] - SEATS[seat][1]});
    double size = HEAD_SCALE * grow;
    for (int i = 0; i < 3; i++) {
      off[i] *= 16 * HEAD_SCALE;
      if (Math.abs(off[i]) > 80 || size > 4) {
        throw new IOException(ref + " does not fit on an armor stand");
      }
    }
    JsonObject head = new JsonObject();
    head.add("rotation", VanillaGeometry.vec(angles(mul(HEAD_TURN, turn))));
    head.add("translation", VanillaGeometry.vec(off));
    head.add("scale", VanillaGeometry.vec(size, size, size));
    display.add("head", head);
    model.add("display", display);
    assets.writeModel(name, model);
    int cmd = CMD + used[proxy]++;
    entities.overrides().add(new EntityPackGenerator.Override(PROXIES.get(proxy), cmd, name, false));
    JsonArray out = new JsonArray();
    out.add(proxy);
    out.add(cmd);
    return out;
  }

  private List<VanillaGeometry.Cube> cubes(String kind, String wood) throws IOException {
    return VanillaGeometry.load(geometry.resolve("minecraft/" + kind + "/" + wood + "#main.json"));
  }

  private JsonObject textures(String kind, String wood) throws IOException {
    JsonObject out = new JsonObject();
    out.addProperty("0", assets.backportTexture("minecraft:entity/" + kind + "/" + wood));
    return out;
  }

  private static List<VanillaGeometry.Cube> straighten(List<VanillaGeometry.Cube> cubes, String part, double[] pivot,
                                                       boolean left) {
    double[][] back = transpose(mul(turn(2, Math.PI / 16), turn(1, left ? 0 : Math.PI)));
    List<VanillaGeometry.Cube> out = new ArrayList<>();
    for (VanillaGeometry.Cube cube : cubes) {
      if (!cube.part().endsWith(part)) {
        continue;
      }
      List<VanillaGeometry.Poly> polys = new ArrayList<>();
      for (VanillaGeometry.Poly poly : cube.polys()) {
        double[][] pos = new double[poly.pos().length][];
        for (int i = 0; i < pos.length; i++) {
          double[] p = poly.pos()[i];
          pos[i] = apply(back, new double[] {p[0] - pivot[0], p[1] - pivot[1], p[2] - pivot[2]});
          pos[i][1] += RIM - 0.5;
        }
        polys.add(new VanillaGeometry.Poly(pos, poly.uv(), apply(back, poly.normal()), poly.tex()));
      }
      out.add(new VanillaGeometry.Cube(cube.part(), polys));
    }
    return out;
  }

  /** AbstractBoatModel.animatePaddle, with the fixed tilt of the part. */
  private static double[][] rowing(double time, boolean left) {
    double x = -Math.PI / 3 + (Math.sin(-time) + 1) / 2 * Math.PI / 4;
    double y = -Math.PI / 4 + (Math.sin(-time + 1) + 1) / 2 * Math.PI / 2;
    return mul(mul(turn(2, Math.PI / 16), turn(1, left ? y : Math.PI - y)), turn(0, x));
  }

  /** The angles of a model display transform, which turns about z, then y, then x. */
  private static double[] angles(double[][] m) {
    double y = Math.asin(Math.max(-1, Math.min(1, m[0][2])));
    if (Math.abs(Math.cos(y)) < 1e-6) {
      return new double[] {Math.toDegrees(Math.atan2(m[2][1], m[1][1])), Math.toDegrees(y), 0};
    }
    return new double[] {Math.toDegrees(Math.atan2(-m[1][2], m[2][2])), Math.toDegrees(y),
        Math.toDegrees(Math.atan2(-m[0][1], m[0][0]))};
  }

  private static double[] quaternion(double[][] m) {
    double w = Math.sqrt(Math.max(0, 1 + m[0][0] + m[1][1] + m[2][2])) / 2;
    double x = Math.copySign(Math.sqrt(Math.max(0, 1 + m[0][0] - m[1][1] - m[2][2])) / 2, m[2][1] - m[1][2]);
    double y = Math.copySign(Math.sqrt(Math.max(0, 1 - m[0][0] + m[1][1] - m[2][2])) / 2, m[0][2] - m[2][0]);
    double z = Math.copySign(Math.sqrt(Math.max(0, 1 - m[0][0] - m[1][1] + m[2][2])) / 2, m[1][0] - m[0][1]);
    return new double[] {x, y, z, w};
  }

  private static double[][] turn(int axis, double rad) {
    double c = Math.cos(rad);
    double s = Math.sin(rad);
    return switch (axis) {
      case 0 -> new double[][] {{1, 0, 0}, {0, c, -s}, {0, s, c}};
      case 1 -> new double[][] {{c, 0, s}, {0, 1, 0}, {-s, 0, c}};
      default -> new double[][] {{c, -s, 0}, {s, c, 0}, {0, 0, 1}};
    };
  }

  private static double[][] mul(double[][] a, double[][] b) {
    double[][] out = new double[3][3];
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        for (int k = 0; k < 3; k++) {
          out[i][j] += a[i][k] * b[k][j];
        }
      }
    }
    return out;
  }

  private static double[][] transpose(double[][] m) {
    double[][] out = new double[3][3];
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        out[i][j] = m[j][i];
      }
    }
    return out;
  }

  private static double[] apply(double[][] m, double[] v) {
    double[] out = new double[3];
    for (int i = 0; i < 3; i++) {
      out[i] = m[i][0] * v[0] + m[i][1] * v[1] + m[i][2] * v[2];
    }
    return out;
  }
}
