package dev.bluesparksss.viavisuals.entity.anim;

import org.joml.Matrix4d;

import java.util.Set;

final class MobHands {

  private static final Set<String> SKELETONS = Set.of("bogged", "parched", "skeleton", "stray", "wither_skeleton");
  private static final Set<String> HUMANOIDS = Set.of("bogged", "parched", "skeleton", "stray", "wither_skeleton",
      "zombie", "husk", "drowned", "frostbite", "zombie_villager", "zombified_piglin", "piglin", "piglin_brute");

  private final String mob;
  private final boolean baby;
  private final int[] nodes;
  private final int bodyNode;

  private MobHands(String mob, boolean baby, int right, int left, int body) {
    this.mob = mob;
    this.baby = baby;
    this.nodes = new int[] {right, left};
    this.bodyNode = body;
  }

  static MobHands of(String mob, RigData rig, boolean baby) {
    if (!HUMANOIDS.contains(mob) && !mob.equals("copper_golem") && !mob.equals("allay")) {
      return null;
    }
    int right = rig.indexOfName("right_arm");
    int left = rig.indexOfName("left_arm");
    int body = rig.indexOfName("body");
    return right < 0 || left < 0 || body < 0 ? null : new MobHands(mob, baby, right, left, body);
  }

  int node(int hand) {
    return nodes[hand];
  }

  double[] matrix(int hand, AnimatedMob am, double[] unmirrored) {
    boolean right = hand == 0;
    double[] mat = am.solver.mat;
    Matrix4d m;
    if (mob.equals("allay")) {
      m = load(mat, bodyNode).translate(0, 0.0625, 0.1875).rotateX(am.solver.pose[nodes[0] * RigData.CH + 3])
          .scale(0.7).translate(0.0625, 0, 0);
    } else if (mob.equals("copper_golem")) {
      m = load(mat, nodes[hand]);
      if (am.driver.idleHands()) {
        m.rotateY(Math.toRadians(right ? -90 : 90)).translate(0, 0, 0.125);
      } else {
        m.scale(0.55).translate(-0.125, 0.3125, -0.1875);
      }
    } else {
      m = load(mat, nodes[hand]);
      if (SKELETONS.contains(mob)) {
        int parent = am.rig.parent[nodes[hand]];
        Matrix4d frame = parent < 0 ? new Matrix4d() : load(mat, parent);
        m = new Matrix4d().translation(frame.transformDirection(new org.joml.Vector3d(right ? 0.0625 : -0.0625, 0, 0))).mul(m);
      }
    }
    m.rotateX(Math.toRadians(-90)).rotateY(Math.PI);
    if (baby) {
      m.translate(0, 0.0625, -0.28125);
    } else {
      m.translate(right ? 0.0625 : -0.0625, 0.125, -0.625);
    }
    if (unmirrored != null) {
      double[] t = unmirrored;
      double rx = Math.toRadians(t[3]);
      double ry = Math.toRadians(t[4]);
      double rz = Math.toRadians(t[5]);
      m.translate(-t[0] / 16, t[1] / 16, t[2] / 16).rotateXYZ(rx, -ry, -rz)
          .mul(new Matrix4d().translate(t[0] / 16, t[1] / 16, t[2] / 16).rotateXYZ(rx, ry, rz).invert());
    }
    m.rotateZ(Math.PI);
    return new double[] {m.m00(), m.m10(), m.m20(), m.m30(), m.m01(), m.m11(), m.m21(), m.m31(),
        m.m02(), m.m12(), m.m22(), m.m32()};
  }

  private static Matrix4d load(double[] a, int node) {
    int i = node * 12;
    return new Matrix4d(a[i], a[i + 4], a[i + 8], 0, a[i + 1], a[i + 5], a[i + 9], 0,
        a[i + 2], a[i + 6], a[i + 10], 0, a[i + 3], a[i + 7], a[i + 11], 1);
  }
}
