package dev.bluesparksss.viavisuals.entity;

import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3f;

public final class StandPose {

  public static final double NECK = 1.501 - 1.0 / 16.0;
  public static final double SMALL_NECK = 1.501 - 0.03125 - 0.7 * (1 + 1.0 / 16.0);

  public record Pose(float headX, float headY, float headZ, double dx, double dy, double dz) {
  }

  private StandPose() {
  }

  public static Pose solve(Quaternion4f rot, Vector3f trans, float yaw, double standOff) {
    return solve(rot, trans, yaw, new double[] {0, standOff + NECK, 0}, NECK);
  }

  public static Pose solve(Quaternion4f rot, Vector3f trans, float yaw, double[] offset, double neckHeight) {
    double qx = rot.getX();
    double qy = rot.getY();
    double qz = rot.getZ();
    double qw = rot.getW();
    double m00 = 1 - 2 * (qy * qy + qz * qz);
    double m01 = 2 * (qx * qy - qz * qw);
    double m02 = 2 * (qx * qz + qy * qw);
    double m10 = 2 * (qx * qy + qz * qw);
    double m11 = 1 - 2 * (qx * qx + qz * qz);
    double m12 = 2 * (qy * qz - qx * qw);
    double m20 = 2 * (qx * qz - qy * qw);
    double m21 = 2 * (qy * qz + qx * qw);
    double m22 = 1 - 2 * (qx * qx + qy * qy);

    // the head angles do not depend on the yaw, it turns the body and the display alike
    double y = Math.asin(Math.max(-1, Math.min(1, m20)));
    double x = Math.atan2(m21, m22);
    double z = Math.atan2(-m10, m00);
    if (m00 * m00 + m10 * m10 < 1e-6) {
      // facing exactly sideways, x and z turn around the same axis
      z = 0;
      x = Math.atan2(y > 0 ? -m01 : m01, m11);
    }

    double c = 1;
    double s = 0;
    if (yaw != 0) {
      double r = Math.toRadians(-yaw);
      c = Math.cos(r);
      s = Math.sin(r);
    }
    double ox = c * offset[0] - s * offset[2];
    double oy = offset[1];
    double oz = s * offset[0] + c * offset[2];
    double px = trans.getX() + m00 * ox + m01 * oy + m02 * oz;
    double py = trans.getY() + m10 * ox + m11 * oy + m12 * oz;
    double pz = trans.getZ() + m20 * ox + m21 * oy + m22 * oz;
    return new Pose((float) Math.toDegrees(x), (float) Math.toDegrees(y), (float) Math.toDegrees(z),
        c * px + s * pz, py - neckHeight, c * pz - s * px);
  }
}
