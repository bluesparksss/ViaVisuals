package dev.bluesparksss.viavisuals.entity;

record RideKeys(boolean forward, boolean backward, boolean left, boolean right, boolean jump, boolean sprint) {

  static final RideKeys NONE = new RideKeys(false, false, false, false, false, false);
  private static final float IMPULSE = 0.98f;
  private static final float DIAGONAL = 0.70710677f;

  float side() {
    return impulse(left, right, forward != backward);
  }

  float ahead() {
    return impulse(forward, backward, left != right);
  }

  private static float impulse(boolean plus, boolean minus, boolean other) {
    if (plus == minus) {
      return 0f;
    }
    float size = other ? DIAGONAL : IMPULSE;
    return plus ? size : -size;
  }
}
