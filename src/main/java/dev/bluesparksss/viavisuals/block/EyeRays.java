package dev.bluesparksss.viavisuals.block;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLongArray;

/** Sight lines from one eye position through the grids of one world. Not shared between threads. */
final class EyeRays {

  private static final double NEAR_SQ = 16.0;
  private static final double INSET = 0.12;
  private static final int MAX_STEPS = 160;
  private static final int CACHE_BITS = 4;
  private static final int CACHE_MASK = (1 << CACHE_BITS) - 1;
  private static final long NO_CHUNK = Long.MIN_VALUE;

  private final DisplayOcclusion.Area area;
  private final int min;
  private final int max;
  private final double ex;
  private final double ey;
  private final double ez;
  private final long[] keys = new long[1 << 2 * CACHE_BITS];
  private final AtomicLongArray[] grids = new AtomicLongArray[keys.length];

  EyeRays(DisplayOcclusion.Area area, double ex, double ey, double ez) {
    this.area = area;
    this.min = area.min();
    this.max = area.max();
    this.ex = ex;
    this.ey = ey;
    this.ez = ez;
    Arrays.fill(keys, NO_CHUNK);
  }

  /** {@code exposed}: one open side is enough. */
  boolean visible(int x, int y, int z, boolean exposed) {
    double dx = x + 0.5 - ex;
    double dy = y + 0.5 - ey;
    double dz = z + 0.5 - ez;
    if (dx * dx + dy * dy + dz * dz < NEAR_SQ) {
      return true;
    }
    if (opaque(x + 1, y, z) && opaque(x - 1, y, z) && opaque(x, y + 1, z)
        && opaque(x, y - 1, z) && opaque(x, y, z + 1) && opaque(x, y, z - 1)) {
      return false;
    }
    if (exposed || clear(x + 0.5, y + 0.5, z + 0.5, x, y, z)) {
      return true;
    }
    for (int i = 0; i < 8; i++) {
      double px = x + ((i & 1) == 0 ? INSET : 1 - INSET);
      double py = y + ((i & 2) == 0 ? INSET : 1 - INSET);
      double pz = z + ((i & 4) == 0 ? INSET : 1 - INSET);
      if (clear(px, py, pz, x, y, z)) {
        return true;
      }
    }
    return false;
  }

  private boolean opaque(int x, int y, int z) {
    if (y < min || y >= max) {
      return false;
    }
    AtomicLongArray bits = grid(x >> 4, z >> 4);
    if (bits == null) {
      return false;
    }
    int idx = DisplayOcclusion.index(x, y - min, z);
    return (bits.get(idx >> 6) & (1L << (idx & 63))) != 0;
  }

  private AtomicLongArray grid(int cx, int cz) {
    long key = DisplayOcclusion.chunkKey(cx, cz);
    int slot = (cx & CACHE_MASK) << CACHE_BITS | cz & CACHE_MASK;
    if (keys[slot] != key) {
      keys[slot] = key;
      grids[slot] = area.bits(key);
    }
    return grids[slot];
  }

  private boolean clear(double tx, double ty, double tz, int bx, int by, int bz) {
    double dx = tx - ex;
    double dy = ty - ey;
    double dz = tz - ez;
    int ix = (int) Math.floor(ex);
    int iy = (int) Math.floor(ey);
    int iz = (int) Math.floor(ez);
    int endX = (int) Math.floor(tx);
    int endY = (int) Math.floor(ty);
    int endZ = (int) Math.floor(tz);
    int stepX = dx > 0 ? 1 : -1;
    int stepY = dy > 0 ? 1 : -1;
    int stepZ = dz > 0 ? 1 : -1;
    double tMaxX = dx == 0 ? Double.MAX_VALUE : ((dx > 0 ? ix + 1 - ex : ex - ix) / Math.abs(dx));
    double tMaxY = dy == 0 ? Double.MAX_VALUE : ((dy > 0 ? iy + 1 - ey : ey - iy) / Math.abs(dy));
    double tMaxZ = dz == 0 ? Double.MAX_VALUE : ((dz > 0 ? iz + 1 - ez : ez - iz) / Math.abs(dz));
    double tDeltaX = dx == 0 ? Double.MAX_VALUE : 1.0 / Math.abs(dx);
    double tDeltaY = dy == 0 ? Double.MAX_VALUE : 1.0 / Math.abs(dy);
    double tDeltaZ = dz == 0 ? Double.MAX_VALUE : 1.0 / Math.abs(dz);
    for (int step = 0; step < MAX_STEPS; step++) {
      if (tMaxX < tMaxY && tMaxX < tMaxZ) {
        ix += stepX;
        tMaxX += tDeltaX;
      } else if (tMaxY < tMaxZ) {
        iy += stepY;
        tMaxY += tDeltaY;
      } else {
        iz += stepZ;
        tMaxZ += tDeltaZ;
      }
      if ((ix == bx && iy == by && iz == bz) || (ix == endX && iy == endY && iz == endZ)) {
        return true;
      }
      if (opaque(ix, iy, iz)) {
        return false;
      }
    }
    return true;
  }
}
