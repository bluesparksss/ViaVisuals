package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.util.Quaternion4f;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Models of the boats, written by the pack build (BoatPackGenerator). */
final class BoatCatalog {

  record Model(String item, int cmd) {
  }

  /** {@code models}: one per seat of the armor stand, {@code at}: place in the boat for an item display. */
  record Hull(ProtocolVersion since, String wood, double[] at, List<Model> models) {
  }

  /** {@code models}: per seat, then per phase of the rowing. */
  record Paddle(double[] at, List<Quaternion4f> turns, List<List<Model>> models) {
  }

  private final Map<String, Hull> hulls = new HashMap<>();
  private final Map<String, List<Paddle>> paddles = new HashMap<>();

  BoatCatalog(JsonObject root) {
    JsonArray items = root.getAsJsonArray("proxies");
    for (Map.Entry<String, JsonElement> ent : root.getAsJsonObject("looks").entrySet()) {
      JsonObject look = ent.getValue().getAsJsonObject();
      hulls.put(ent.getKey(), new Hull(EntityCatalog.protocol(look.get("since").getAsString()), look.get("wood").getAsString(),
          vector(look.getAsJsonArray("at")), models(look.getAsJsonArray("models"), items)));
    }
    for (Map.Entry<String, JsonElement> ent : root.getAsJsonObject("paddles").entrySet()) {
      List<Paddle> sides = new ArrayList<>();
      for (JsonElement el : ent.getValue().getAsJsonArray()) {
        JsonObject side = el.getAsJsonObject();
        List<Quaternion4f> turns = new ArrayList<>();
        for (JsonElement turn : side.getAsJsonArray("turns")) {
          double[] q = vector(turn.getAsJsonArray());
          turns.add(new Quaternion4f((float) q[0], (float) q[1], (float) q[2], (float) q[3]));
        }
        List<List<Model>> seats = new ArrayList<>();
        side.getAsJsonArray("models").forEach(row -> seats.add(models(row.getAsJsonArray(), items)));
        sides.add(new Paddle(vector(side.getAsJsonArray("at")), turns, seats));
      }
      paddles.put(ent.getKey(), sides);
    }
  }

  Hull hull(String id) {
    return hulls.get(id);
  }

  Paddle paddle(String wood, int side) {
    return paddles.get(wood).get(side);
  }

  private static List<Model> models(JsonArray list, JsonArray items) {
    List<Model> out = new ArrayList<>();
    for (JsonElement el : list) {
      JsonArray model = el.getAsJsonArray();
      out.add(new Model(items.get(model.get(0).getAsInt()).getAsString(), model.get(1).getAsInt()));
    }
    return out;
  }

  private static double[] vector(JsonArray arr) {
    double[] out = new double[arr.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = arr.get(i).getAsDouble();
    }
    return out;
  }
}
