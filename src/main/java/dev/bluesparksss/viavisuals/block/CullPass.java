package dev.bluesparksss.viavisuals.block;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;

/** One culling pass of one viewer: filled on the main thread, run on the worker, applied on the main thread. */
final class CullPass {

  final BlockDisplays.View view;
  final UUID world;
  final boolean winOn;
  final int winLo;
  final List<DisplayOcclusion.Build> builds = new ArrayList<>();
  final Keys shown = new Keys();
  final Keys wanted = new Keys();
  final BitSet shownExposed = new BitSet();
  final BitSet wantedExposed = new BitSet();
  final BitSet shownSeen = new BitSet();
  final BitSet wantedSeen = new BitSet();
  int tested;
  int cursor;
  Throwable failure;

  private final double ex;
  private final double ey;
  private final double ez;
  private int[] cursorAt = new int[64];

  CullPass(BlockDisplays.View view, UUID world, double ex, double ey, double ez) {
    this.view = view;
    this.winOn = view.winOn;
    this.winLo = view.winLo;
    this.world = world;
    this.ex = ex;
    this.ey = ey;
    this.ez = ez;
  }

  /** {@code next} is where the following pass starts when this one stops at this block. */
  void want(long key, int next) {
    if (wanted.size == cursorAt.length) {
      cursorAt = Arrays.copyOf(cursorAt, cursorAt.length * 2);
    }
    cursorAt[wanted.size] = next;
    wanted.add(key);
  }

  boolean idle() {
    return builds.isEmpty() && shown.size == 0 && wanted.size == 0;
  }

  void run(DisplayOcclusion occ, int maxSpawns) {
    for (DisplayOcclusion.Build build : builds) {
      occ.fill(build);
    }
    EyeRays rays = occ.rays(world, ex, ey, ez);
    for (int i = 0; i < shown.size; i++) {
      shownSeen.set(i, visible(rays, shown.get(i), shownExposed.get(i)));
    }
    int spawns = 0;
    while (tested < wanted.size && spawns < maxSpawns) {
      if (visible(rays, wanted.get(tested), wantedExposed.get(tested))) {
        wantedSeen.set(tested);
        spawns++;
      }
      tested++;
    }
    if (spawns >= maxSpawns) {
      cursor = cursorAt[tested - 1];
    }
  }

  private static boolean visible(EyeRays rays, long key, boolean exposed) {
    return rays.visible(BlockDisplays.keyX(key), BlockDisplays.keyY(key), BlockDisplays.keyZ(key), exposed);
  }

  static final class Keys {
    private long[] vals = new long[64];
    int size;

    void add(long key) {
      if (size == vals.length) {
        vals = Arrays.copyOf(vals, size * 2);
      }
      vals[size++] = key;
    }

    long get(int i) {
      return vals[i];
    }
  }
}
