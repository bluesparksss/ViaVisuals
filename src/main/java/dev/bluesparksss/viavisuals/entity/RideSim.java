package dev.bluesparksss.viavisuals.entity;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Camel;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

// port of LivingEntity.travelRidden and the ridden parts of HappyGhast, AbstractNautilus and Camel
final class RideSim {

  enum Kind {
    GHAST, NAUTILUS, CAMEL;

    static Kind of(String id) {
      return switch (id) {
        case "happy_ghast" -> GHAST;
        case "nautilus", "zombie_nautilus" -> NAUTILUS;
        case "camel", "camel_husk" -> CAMEL;
        default -> null;
      };
    }
  }

  private static final boolean FLOATS = !RegistrySince.serverVersion().olderThan(ProtocolVersion.v1_21_11);
  private static final double EPS = 1.0E-7;
  private static final double STILL = 0.003;
  private static final double GRAVITY = 0.08;
  private static final double SLOW_FALL_GRAVITY = 0.01;
  private static final double JUMP_THRESHOLD = 0.4;
  private static final int NAUTILUS_COOLDOWN = 40;
  private static final int CAMEL_COOLDOWN = 55;
  private static final int CAMEL_SIT_TICKS = 40;
  private static final int CAMEL_STAND_TICKS = 52;
  private static final int SPRINT_TAP_TICKS = 7;
  private static final int SENT = 12;

  final Kind kind;
  private final LivingEntity mob;
  double x;
  double y;
  double z;
  float yaw;
  float pitch;
  boolean ground;
  volatile int cooldown;
  volatile int jump;
  volatile double[] correction;
  private double vx;
  private double vy;
  private double vz;
  private boolean sideHit;
  private boolean stuck;
  private double water;
  private double lava;
  private boolean sitting;
  private int poseTicks;
  private boolean sprinting;
  private boolean wasAhead;
  private int tapTicks;
  private final double[][] sent = new double[SENT][];
  private int sentAt;

  RideSim(Kind kind, LivingEntity mob) {
    this.kind = kind;
    this.mob = mob;
    this.sitting = mob instanceof Camel camel && camel.isSitting();
    reset(mob.getLocation());
  }

  private void reset(Location at) {
    x = at.getX();
    y = at.getY();
    z = at.getZ();
    yaw = at.getYaw();
    pitch = at.getPitch();
    ground = mob.isOnGround();
    java.util.Arrays.fill(sent, null);
    sent[0] = new double[] {x, y, z};
    sentAt = 1;
  }

  boolean dashes() {
    return kind != Kind.GHAST;
  }

  boolean canDash() {
    return dashes() && cooldown <= 0 && (kind != Kind.CAMEL || ground && !refuses());
  }

  private boolean refuses() {
    return kind == Kind.CAMEL && (sitting || poseTicks > 0);
  }

  void tick(Player driver, RideKeys keys) {
    follow(mob.getLocation());
    if (cooldown > 0) {
      cooldown--;
    }
    posture(keys);
    sprint(driver, keys);
    vx = Math.abs(vx) < STILL ? 0 : vx;
    vy = Math.abs(vy) < STILL ? 0 : vy;
    vz = Math.abs(vz) < STILL ? 0 : vz;
    fluids();
    Location look = driver.getLocation();
    double[] input = input(look, keys);
    turn(look);
    dash(look);
    if (refuses() && ground) {
      vx = 0;
      vz = 0;
    }
    travel(input);
    sent[sentAt++ % SENT] = new double[] {x, y, z};
  }

  // a teleport, a refused move or a push of the server moves the mob away from everything that was sent
  private void follow(Location live) {
    double[] fix = correction;
    if (fix != null) {
      correction = null;
      x = fix[0];
      y = fix[1];
      z = fix[2];
      sent[sentAt++ % SENT] = fix;
      return;
    }
    for (double[] at : sent) {
      if (at != null && Math.abs(at[0] - live.getX()) < 0.3 && Math.abs(at[1] - live.getY()) < 0.6
          && Math.abs(at[2] - live.getZ()) < 0.3) {
        return;
      }
    }
    vx = 0;
    vy = 0;
    vz = 0;
    reset(live);
  }

  private void posture(RideKeys keys) {
    if (!(mob instanceof Camel camel)) {
      return;
    }
    boolean now = camel.isSitting();
    if (now != sitting) {
      sitting = now;
      boolean instantly = !now && (mob.getNoDamageTicks() > 0 || mob.isInWater());
      poseTicks = now ? CAMEL_SIT_TICKS : instantly ? 0 : CAMEL_STAND_TICKS;
    } else if (poseTicks > 0) {
      poseTicks--;
    }
    if (sitting && poseTicks == 0 && keys.ahead() > 0) {
      camel.setSitting(false);
    }
  }

  // old clients refuse to sprint on a seat, so the double tap is read from the keys
  private void sprint(Player driver, RideKeys keys) {
    boolean ahead = keys.ahead() > 0;
    if (!ahead) {
      sprinting = false;
    } else if (keys.sprint() || driver.isSprinting() || !wasAhead && tapTicks > 0) {
      sprinting = true;
    }
    if (tapTicks > 0) {
      tapTicks--;
    }
    if (ahead && !wasAhead) {
      tapTicks = SPRINT_TAP_TICKS;
    }
    wasAhead = ahead;
  }

  private double[] input(Location look, RideKeys keys) {
    double side = keys.side();
    double ahead = keys.ahead();
    if (kind == Kind.CAMEL) {
      return refuses() ? new double[3] : new double[] {side * 0.5, 0, ahead > 0 ? ahead : ahead * 0.25};
    }
    double forward = 0;
    double up = 0;
    if (ahead != 0) {
      double rad = Math.toRadians(look.getPitch());
      double back = ahead < 0 ? -0.5 : 1;
      forward = Math.cos(rad) * back;
      up = -Math.sin(rad) * back;
    }
    if (kind == Kind.NAUTILUS) {
      return new double[] {side, up, forward};
    }
    double scale = 3.9 * attribute("flying_speed", 0.05);
    return new double[] {side * scale, (keys.jump() ? up + 0.5 : up) * scale, forward * scale};
  }

  private void turn(Location look) {
    if (refuses()) {
      return;
    }
    float share = kind == Kind.GHAST ? 0.08f : kind == Kind.NAUTILUS ? 0.5f : 1f;
    yaw = Location.normalizeYaw(yaw + Location.normalizeYaw(look.getYaw() - yaw) * share);
    pitch = look.getPitch() * 0.5f;
  }

  private void dash(Location look) {
    int power = jump;
    if (power <= 0 || kind == Kind.CAMEL && !ground) {
      return;
    }
    jump = 0;
    if (!canDash()) {
      return;
    }
    double amount = power >= 90 ? 1 : 0.4 + 0.4 * power / 90;
    double speed = attribute("movement_speed", 0) * speedFactor();
    if (kind == Kind.NAUTILUS) {
      org.bukkit.util.Vector dir = look.getDirection().multiply((water > 0 ? 1.2 : 0.5) * amount * speed);
      vx += dir.getX();
      vy += dir.getY();
      vz += dir.getZ();
      cooldown = NAUTILUS_COOLDOWN;
      return;
    }
    double rad = Math.toRadians(yaw);
    vx -= Math.sin(rad) * 22.2222 * amount * speed;
    vz += Math.cos(rad) * 22.2222 * amount * speed;
    vy += 1.4285 * amount * attribute("jump_strength", 0.42);
    cooldown = CAMEL_COOLDOWN;
  }

  private void travel(double[] input) {
    if (kind == Kind.GHAST) {
      push(attribute("flying_speed", 0.05) * 5 / 3, input);
      move();
      scale(water > 0 ? 0.8 : lava > 0 ? 0.5 : 0.91);
      return;
    }
    double speed = attribute("movement_speed", 0);
    if (kind == Kind.NAUTILUS) {
      speed *= water > 0 ? 0.0325 : 0.02;
    } else if (sprinting && cooldown == 0) {
      speed += 0.1;
    }
    if (water > 0) {
      if (kind == Kind.NAUTILUS) {
        push(speed, input);
        move();
        scale(0.9);
        return;
      }
      swim(input, 0.8, 0.8, 16);
      if (FLOATS && water > JUMP_THRESHOLD) {
        vy += 0.04;
      }
    } else if (lava > 0) {
      boolean deep = lava > JUMP_THRESHOLD;
      swim(input, 0.5, deep ? 0.5 : 0.8, 4);
    } else {
      walk(input, speed);
    }
  }

  private void swim(double[] input, double drag, double dragY, double gravityShare) {
    boolean falling = vy <= 0;
    double oldY = y;
    double gravity = gravity();
    push(0.02, input);
    move();
    vx *= drag;
    vy *= dragY;
    vz *= drag;
    if (gravityShare == 16 && falling && Math.abs(vy - 0.005) >= 0.003 && Math.abs(vy - gravity / 16) < 0.003) {
      vy = -0.003;
    } else {
      vy -= gravity / gravityShare;
    }
    BoundingBox ahead = box().shift(vx, vy + 0.6 - y + oldY, vz);
    if (sideHit && obstacles(ahead).stream().noneMatch(ahead::overlaps) && fluid(ahead, Material.WATER) <= 0
        && fluid(ahead, Material.LAVA) <= 0) {
      vy = 0.3;
    }
  }

  private void walk(double[] input, double speed) {
    double slip = ground ? below().getType().getSlipperiness() : 1;
    double force = !ground ? speed * 0.1 : slip > 0.6 ? speed * 0.21600002 / (slip * slip * slip) : speed;
    push(force, input);
    move();
    PotionEffect lift = mob.getPotionEffect(PotionEffectType.LEVITATION);
    vy = lift != null ? vy + (0.05 * (lift.getAmplifier() + 1) - vy) * 0.2 : vy - gravity();
    vx *= slip * 0.91;
    vy *= 0.98;
    vz *= slip * 0.91;
  }

  private double gravity() {
    return vy <= 0 && mob.hasPotionEffect(PotionEffectType.SLOW_FALLING) ? SLOW_FALL_GRAVITY : attribute("gravity", GRAVITY);
  }

  private void push(double speed, double[] input) {
    double len = Math.sqrt(input[0] * input[0] + input[1] * input[1] + input[2] * input[2]);
    if (len * len < EPS) {
      return;
    }
    double f = speed / Math.max(1, len);
    double sin = Math.sin(Math.toRadians(yaw));
    double cos = Math.cos(Math.toRadians(yaw));
    vx += (input[0] * cos - input[2] * sin) * f;
    vy += input[1] * f;
    vz += (input[2] * cos + input[0] * sin) * f;
  }

  private void scale(double f) {
    vx *= f;
    vy *= f;
    vz *= f;
  }

  private void move() {
    double dx = vx;
    double dy = vy;
    double dz = vz;
    if (stuck) {
      dx *= 0.25;
      dy *= 0.05;
      dz *= 0.25;
      scale(0);
    }
    double[] got = collide(dx, dy, dz);
    x += got[0];
    y += got[1];
    z += got[2];
    boolean hitX = Math.abs(got[0] - dx) > 1.0E-5;
    boolean hitZ = Math.abs(got[2] - dz) > 1.0E-5;
    boolean hitY = Math.abs(got[1] - dy) > EPS;
    sideHit = hitX || hitZ;
    ground = hitY && dy < 0;
    vx = hitX ? 0 : vx;
    vz = hitZ ? 0 : vz;
    vy = hitY ? 0 : vy;
    double slow = speedFactor();
    vx *= slow;
    vz *= slow;
    stuck = touches(Material.COBWEB);
  }

  private double[] collide(double dx, double dy, double dz) {
    BoundingBox box = box();
    double step = kind == Kind.CAMEL ? attribute("step_height", 1.5) : attribute("step_height", 0.6);
    List<BoundingBox> solids = obstacles(box.clone().expandDirectional(dx, dy, dz).expand(0, step, 0, 0, step, 0));
    double[] flat = sweep(box, dx, dy, dz, solids);
    boolean landed = flat[1] != dy && dy < 0;
    if (step <= 0 || !landed && !ground || flat[0] == dx && flat[2] == dz) {
      return flat;
    }
    BoundingBox from = landed ? box.clone().shift(0, flat[1], 0) : box;
    TreeSet<Double> heights = new TreeSet<>();
    for (BoundingBox solid : solids) {
      for (double top : new double[] {solid.getMinY(), solid.getMaxY()}) {
        double h = top - from.getMinY();
        if (h >= 0 && h <= step && h != flat[1]) {
          heights.add(h);
        }
      }
    }
    for (double h : heights) {
      double[] up = sweep(from, dx, h, dz, solids);
      if (up[0] * up[0] + up[2] * up[2] > flat[0] * flat[0] + flat[2] * flat[2]) {
        up[1] += from.getMinY() - box.getMinY();
        return up;
      }
    }
    return flat;
  }

  private static double[] sweep(BoundingBox start, double dx, double dy, double dz, List<BoundingBox> solids) {
    BoundingBox box = start.clone();
    double my = clip(box, solids, 1, dy);
    box.shift(0, my, 0);
    double mx;
    double mz;
    if (Math.abs(dx) < Math.abs(dz)) {
      mz = clip(box, solids, 2, dz);
      box.shift(0, 0, mz);
      mx = clip(box, solids, 0, dx);
    } else {
      mx = clip(box, solids, 0, dx);
      box.shift(mx, 0, 0);
      mz = clip(box, solids, 2, dz);
    }
    return new double[] {mx, my, mz};
  }

  private static double clip(BoundingBox box, List<BoundingBox> solids, int axis, double way) {
    if (Math.abs(way) < EPS) {
      return 0;
    }
    for (BoundingBox solid : solids) {
      boolean inside = (axis == 0 || overlap(box.getMinX(), box.getMaxX(), solid.getMinX(), solid.getMaxX()))
          && (axis == 1 || overlap(box.getMinY(), box.getMaxY(), solid.getMinY(), solid.getMaxY()))
          && (axis == 2 || overlap(box.getMinZ(), box.getMaxZ(), solid.getMinZ(), solid.getMaxZ()));
      if (!inside) {
        continue;
      }
      double gap = way > 0 ? edge(solid, axis, false) - edge(box, axis, true) : edge(solid, axis, true) - edge(box, axis, false);
      if (way > 0 && gap >= -EPS) {
        way = Math.min(way, gap);
      } else if (way < 0 && gap <= EPS) {
        way = Math.max(way, gap);
      }
    }
    return Math.abs(way) < EPS ? 0 : way;
  }

  private static boolean overlap(double min, double max, double otherMin, double otherMax) {
    return max - EPS > otherMin && min + EPS < otherMax;
  }

  private static double edge(BoundingBox box, int axis, boolean max) {
    return switch (axis) {
      case 0 -> max ? box.getMaxX() : box.getMinX();
      case 1 -> max ? box.getMaxY() : box.getMinY();
      default -> max ? box.getMaxZ() : box.getMinZ();
    };
  }

  private BoundingBox box() {
    double half = mob.getWidth() / 2;
    return new BoundingBox(x - half, y, z - half, x + half, y + mob.getHeight(), z + half);
  }

  private List<BoundingBox> obstacles(BoundingBox area) {
    World world = mob.getWorld();
    List<BoundingBox> out = new ArrayList<>();
    for (int bx = floor(area.getMinX()); bx <= floor(area.getMaxX()); bx++) {
      for (int bz = floor(area.getMinZ()); bz <= floor(area.getMaxZ()); bz++) {
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
          out.add(new BoundingBox(bx, area.getMinY() - 1, bz, bx + 1, area.getMaxY() + 1, bz + 1));
          continue;
        }
        for (int by = floor(area.getMinY()) - 1; by <= floor(area.getMaxY()); by++) {
          Block block = world.getBlockAt(bx, by, bz);
          if (block.getType().isAir()) {
            continue;
          }
          Collection<BoundingBox> shape = block.getCollisionShape().getBoundingBoxes();
          for (BoundingBox part : shape) {
            out.add(part.clone().shift(bx, by, bz));
          }
        }
      }
    }
    return out;
  }

  private void fluids() {
    BoundingBox box = box().expand(-0.001);
    water = fluid(box, Material.WATER);
    lava = fluid(box, Material.LAVA);
  }

  private double fluid(BoundingBox box, Material kind) {
    World world = mob.getWorld();
    double depth = 0;
    for (int bx = floor(box.getMinX()); bx <= floor(box.getMaxX()); bx++) {
      for (int bz = floor(box.getMinZ()); bz <= floor(box.getMaxZ()); bz++) {
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
          continue;
        }
        for (int by = floor(box.getMinY()); by <= floor(box.getMaxY()); by++) {
          Block block = world.getBlockAt(bx, by, bz);
          double level = level(block, kind);
          if (level > 0) {
            double top = by + (level(block.getRelative(0, 1, 0), kind) > 0 ? 1 : level);
            depth = Math.max(depth, top - box.getMinY());
          }
        }
      }
    }
    return depth;
  }

  private static double level(Block block, Material kind) {
    Material type = block.getType();
    if (type.isAir()) {
      return 0;
    }
    if (type == kind) {
      int level = ((Levelled) block.getBlockData()).getLevel();
      return (level == 0 || level >= 8 ? 8 : 8 - level) / 9.0;
    }
    if (kind != Material.WATER) {
      return 0;
    }
    boolean wet = switch (type) {
      case KELP, KELP_PLANT, SEAGRASS, TALL_SEAGRASS, BUBBLE_COLUMN -> true;
      default -> block.getBlockData() instanceof Waterlogged data && data.isWaterlogged();
    };
    return wet ? 8 / 9.0 : 0;
  }

  private boolean touches(Material type) {
    BoundingBox box = box().expand(-1.0E-5);
    World world = mob.getWorld();
    for (int bx = floor(box.getMinX()); bx <= floor(box.getMaxX()); bx++) {
      for (int bz = floor(box.getMinZ()); bz <= floor(box.getMaxZ()); bz++) {
        for (int by = floor(box.getMinY()); world.isChunkLoaded(bx >> 4, bz >> 4) && by <= floor(box.getMaxY()); by++) {
          if (world.getBlockAt(bx, by, bz).getType() == type) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private Block below() {
    return mob.getWorld().getBlockAt(floor(x), floor(y - 0.500001), floor(z));
  }

  private double speedFactor() {
    if (!mob.getWorld().isChunkLoaded(floor(x) >> 4, floor(z) >> 4)) {
      return 1;
    }
    Material in = mob.getWorld().getBlockAt(floor(x), floor(y), floor(z)).getType();
    if (in == Material.WATER || in == Material.BUBBLE_COLUMN) {
      return 1;
    }
    return slows(in) || slows(below().getType()) ? 0.4 : 1;
  }

  private static boolean slows(Material type) {
    return type == Material.SOUL_SAND || type == Material.HONEY_BLOCK;
  }

  private static int floor(double v) {
    return (int) Math.floor(v);
  }

  static Attribute attributeOf(String name) {
    Attribute attr = null;
    for (String key : new String[] {name, "generic." + name, "horse." + name}) {
      attr = attr == null ? Registry.ATTRIBUTE.get(NamespacedKey.minecraft(key)) : attr;
    }
    return attr;
  }

  private double attribute(String name, double fallback) {
    Attribute attr = attributeOf(name);
    AttributeInstance inst = attr == null ? null : mob.getAttribute(attr);
    return inst == null ? fallback : inst.getValue();
  }
}
