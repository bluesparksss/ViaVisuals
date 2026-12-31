package dev.bluesparksss.viavisuals.build;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Moves the dumped cubes of a model part (polygons with x, y, z, u, v vertices, 1/16 px units). */
final class CubeCuts {

  private CubeCuts() {
  }

  /** The cubes of a part, seen from another part of the same parent; poses are {x, y, z in px, rotations}. */
  static JsonArray moved(JsonArray cubes, double[] pose, double[] seenFrom) {
    double[][] rot = rotation(pose[3], pose[4], pose[5]);
    JsonArray out = new JsonArray();
    for (JsonElement el : cubes) {
      JsonObject cube = el.getAsJsonObject().deepCopy();
      for (JsonElement pe : cube.getAsJsonArray("polygons")) {
        JsonObject poly = pe.getAsJsonObject();
        poly.add("normal", numbers(apply(rot, poly.getAsJsonArray("normal"))));
        for (JsonElement ve : poly.getAsJsonArray("vertices")) {
          JsonArray vertex = ve.getAsJsonArray();
          double[] at = apply(rot, vertex);
          for (int i = 0; i < 3; i++) {
            vertex.set(i, new com.google.gson.JsonPrimitive(at[i] + (pose[i] - seenFrom[i]) / 16));
          }
        }
      }
      out.add(cube);
    }
    return out;
  }

  private static JsonArray numbers(double[] vals) {
    JsonArray out = new JsonArray();
    for (double val : vals) {
      out.add(val);
    }
    return out;
  }

  private static double[] apply(double[][] m, JsonArray v) {
    double x = v.get(0).getAsDouble();
    double y = v.get(1).getAsDouble();
    double z = v.get(2).getAsDouble();
    return new double[] {m[0][0] * x + m[0][1] * y + m[0][2] * z, m[1][0] * x + m[1][1] * y + m[1][2] * z,
        m[2][0] * x + m[2][1] * y + m[2][2] * z};
  }

  /** ModelPart: z, then y, then x. */
  private static double[][] rotation(double x, double y, double z) {
    double cx = Math.cos(x);
    double sx = Math.sin(x);
    double cy = Math.cos(y);
    double sy = Math.sin(y);
    double cz = Math.cos(z);
    double sz = Math.sin(z);
    return new double[][] {
        {cz * cy, cz * sy * sx - sz * cx, cz * sy * cx + sz * sx},
        {sz * cy, sz * sy * sx + cz * cx, sz * sy * cx - cz * sx},
        {-sy, cy * sx, cy * cx},
    };
  }
}
