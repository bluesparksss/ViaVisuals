package dev.bluesparksss.viavisuals.entity.anim;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.display.PacketQueue;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import dev.bluesparksss.viavisuals.entity.StandPose;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AnimStandView extends AnimViewBase {

  private static final ProtocolVersion STAND = ProtocolVersion.v1_19_3;
  private static final double POS_EPS = 0.004;
  private static final float ROT_EPS_DEG = 0.35f;
  private static final float FINE_EPS_DEG = 0.12f;
  /** Half a tick until the client's next tick on average, and one tick because it draws from its last to its newest place. */
  private static final float SEEN_LATER = 1.5f;
  private static final int LERP_TICKS = 3;
  /** The smallest turn an entity packet can hold. */
  private static final float YAW_STEP = 360f / 256;

  private final double[] sentPos;
  private final float[] sentRot;
  private final boolean[] sentShown;
  /** The rotation the client should show at the last three ticks, oldest first. */
  private final Quaternion4f[][] turned;
  private final Quaternion4f[] target;
  private final int[] turnTicks;
  private final String flag;
  private boolean flagged;
  private int sentYaw;

  public AnimStandView(List<AnimCatalog.Bone> bones, Map<String, PartLimbs> parts, AnimCatalog.Stands stands, int seat) {
    super(bones, parts, false, false, stands, seat);
    this.flag = stands == null ? null : stands.flag();
    this.sentPos = new double[limbs.length * 3];
    this.sentRot = new float[limbs.length * 3];
    this.sentShown = new boolean[limbs.length];
    this.turned = new Quaternion4f[limbs.length][3];
    this.target = new Quaternion4f[limbs.length];
    this.turnTicks = new int[limbs.length];
  }

  @Override
  public int mainId() {
    return limbs.length == 0 ? 0 : limbs[0].id();
  }

  @Override
  public int[] moveIds() {
    return new int[0];
  }

  @Override
  public int[] allIds() {
    int[] out = new int[limbs.length];
    for (int i = 0; i < limbs.length; i++) {
      out[i] = limbs[i].id();
    }
    return out;
  }

  /** The rotation of a limb seen from the body: the stands themselves turn with the body, as smoothly as they move. */
  private static Quaternion4f rotation(AnimatedMob mob, Limb limb) {
    int src = limb.src();
    double half = Math.toRadians(mob.facing) / 2;
    float s = (float) Math.sin(half);
    float c = (float) Math.cos(half);
    float x = mob.rotation[src * 4];
    float y = mob.rotation[src * 4 + 1];
    float z = mob.rotation[src * 4 + 2];
    float w = mob.rotation[src * 4 + 3];
    return new Quaternion4f(c * x + s * z, c * y + s * w, c * z - s * x, c * w - s * y);
  }

  private static int yawStep(AnimatedMob mob) {
    return Math.floorMod(Math.round(mob.facing / YAW_STEP), 256);
  }

  /** Packets cut the angle off, so it gets a little more than the step it stands for. */
  private static float yaw(int step) {
    return step == 0 ? 0 : (step > 128 ? step - 256 - 0.1f : step + 0.1f) * YAW_STEP;
  }

  private ItemStack look(Limb limb) {
    return limbItem(limb, flagged && limb.other() != null ? limb.other() : limb.bone(), hurt);
  }

  private boolean flagged(AnimatedMob mob) {
    return flag != null && Boolean.TRUE.equals(mob.flags.get(flag));
  }

  /**
   * The client takes three ticks to move a stand but turns its head at once, so limbs would leave each other in every
   * quick turn. Their rotation is sent the way the client moves them.
   */
  private void turn(int limb, Quaternion4f to, boolean moved, int ticks) {
    if (moved || angle(target[limb], to) > ROT_EPS_DEG) {
      target[limb] = to;
      turnTicks[limb] = LERP_TICKS;
    }
    Quaternion4f[] past = turned[limb];
    for (int t = 0; t < ticks; t++) {
      Quaternion4f next = turnTicks[limb] > 0 ? blend(past[2], target[limb], 1f / turnTicks[limb]--) : target[limb];
      past[0] = past[1];
      past[1] = past[2];
      past[2] = next;
    }
  }

  /** {@code ago}: ticks before the newest one; the client draws a stand between its last two ticks. */
  private Quaternion4f turnedAt(int limb, float ago) {
    Quaternion4f[] past = turned[limb];
    return ago >= 1 ? blend(past[1], past[0], Math.min(1, ago - 1)) : blend(past[2], past[1], ago);
  }

  private static float angle(Quaternion4f a, Quaternion4f b) {
    float dot = Math.abs(a.getX() * b.getX() + a.getY() * b.getY() + a.getZ() * b.getZ() + a.getW() * b.getW());
    return (float) Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
  }

  private static Quaternion4f blend(Quaternion4f from, Quaternion4f to, float part) {
    float dot = from.getX() * to.getX() + from.getY() * to.getY() + from.getZ() * to.getZ() + from.getW() * to.getW();
    float a = dot < 0 ? part - 1 : 1 - part;
    float x = from.getX() * a + to.getX() * part;
    float y = from.getY() * a + to.getY() * part;
    float z = from.getZ() * a + to.getZ() * part;
    float w = from.getW() * a + to.getW() * part;
    float len = (float) Math.sqrt(x * x + y * y + z * z + w * w);
    return len < 1e-4f ? to : new Quaternion4f(x / len, y / len, z / len, w / len);
  }

  private static StandPose.Pose pose(AnimatedMob mob, Limb limb, Quaternion4f rotation) {
    int src = limb.src();
    double r = Math.toRadians(-mob.facing);
    double c = Math.cos(r);
    double s = Math.sin(r);
    double x = mob.translation[src * 3];
    double z = mob.translation[src * 3 + 2];
    return StandPose.solve(rotation, new Vector3f((float) (c * x - s * z), mob.translation[src * 3 + 1], (float) (s * x + c * z)), 0f,
        limb.bone().neck(), limb.bone().small() ? StandPose.SMALL_NECK : StandPose.NECK);
  }

  private static Vector3d place(Vector3d base, StandPose.Pose pose, int yaw) {
    double r = -Math.toRadians(yaw * YAW_STEP);
    double c = Math.cos(r);
    double s = Math.sin(r);
    return new Vector3d(base.getX() + c * pose.dx() + s * pose.dz(), base.getY() + pose.dy(), base.getZ() + c * pose.dz() - s * pose.dx());
  }

  @Override
  public List<PacketWrapper<?>> spawn(Vector3d base, AnimatedMob mob, boolean hurt) {
    this.hurt = hurt;
    this.flagged = flagged(mob);
    this.sentYaw = yawStep(mob);
    List<PacketWrapper<?>> out = new ArrayList<>();
    for (int i = 0; i < limbs.length; i++) {
      out.addAll(spawn(i, base, mob));
    }
    return out;
  }

  private List<PacketWrapper<?>> spawn(int i, Vector3d base, AnimatedMob mob) {
    Limb limb = limbs[i];
    Quaternion4f rot = rotation(mob, limb);
    java.util.Arrays.fill(turned[i], rot);
    target[i] = rot;
    turnTicks[i] = 0;
    StandPose.Pose p = pose(mob, limb, rot);
    Vector3d at = place(base, p, sentYaw);
    boolean shown = mob.shown[limb.src()];
    List<PacketWrapper<?>> out = ProxyEntities.spawn(limb.id(), STAND, at, yaw(sentYaw), shown ? look(limb) : ItemStack.EMPTY, 1f,
        new Vector3f(0, 0, 0), 0.0, limb.bone().small());
    out.add(ProxyEntities.headPose(limb.id(), p.headX(), p.headY(), p.headZ()));
    sentPos[i * 3] = at.getX();
    sentPos[i * 3 + 1] = at.getY();
    sentPos[i * 3 + 2] = at.getZ();
    sentRot[i * 3] = p.headX();
    sentRot[i * 3 + 1] = p.headY();
    sentRot[i * 3 + 2] = p.headZ();
    sentShown[i] = shown;
    return out;
  }

  @Override
  public void update(User user, AnimatedMob mob, int interpTicks, Vector3d base, int steps, PacketQueue out) {
    int sent = 0;
    int yaw = yawStep(mob);
    boolean spun = yaw != sentYaw;
    sentYaw = yaw;
    boolean now = flagged(mob);
    if (now != flagged) {
      flagged = now;
      for (int i = 0; i < limbs.length; i++) {
        if (sentShown[i] && limbs[i].other() != null) {
          out.add(user, ProxyEntities.setItem(limbs[i].id(), STAND, look(limbs[i])));
          sent++;
        }
      }
    }
    for (int i = 0; i < limbs.length; i++) {
      Limb limb = limbs[i];
      boolean shown = mob.shown[limb.src()];
      if (shown && !sentShown[i]) {
        // a new stand, the old one would glide in from where the part was seen last
        for (PacketWrapper<?> pkt : spawn(i, base, mob)) {
          out.add(user, pkt);
          sent++;
        }
        continue;
      }
      if (!shown) {
        if (sentShown[i]) {
          sentShown[i] = false;
          out.add(user, ProxyEntities.setItem(limb.id(), STAND, ItemStack.EMPTY));
          sent++;
        }
        continue;
      }
      Quaternion4f rot = rotation(mob, limb);
      StandPose.Pose p = pose(mob, limb, rot);
      Vector3d at = place(base, p, yaw);
      double x = at.getX();
      double y = at.getY();
      double z = at.getZ();
      boolean moved = spun || Math.abs(x - sentPos[i * 3]) > POS_EPS || Math.abs(y - sentPos[i * 3 + 1]) > POS_EPS
          || Math.abs(z - sentPos[i * 3 + 2]) > POS_EPS;
      if (moved) {
        sentPos[i * 3] = x;
        sentPos[i * 3 + 1] = y;
        sentPos[i * 3 + 2] = z;
        out.add(user, ProxyEntities.place(limb.id(), at, yaw(yaw)));
        sent++;
      }
      turn(i, rot, moved, interpTicks);
      int parts = interpTicks > 1 ? 1 : steps;
      for (int step = 0; step < parts; step++) {
        float ago = SEEN_LATER - (step + 0.5f) / parts;
        p = pose(mob, limb, turnedAt(i, ago));
        float eps = parts > 1 ? FINE_EPS_DEG : ROT_EPS_DEG;
        if (Math.abs(angle(p.headX() - sentRot[i * 3])) > eps || Math.abs(angle(p.headY() - sentRot[i * 3 + 1])) > eps
            || Math.abs(angle(p.headZ() - sentRot[i * 3 + 2])) > eps) {
          sentRot[i * 3] = p.headX();
          sentRot[i * 3 + 1] = p.headY();
          sentRot[i * 3 + 2] = p.headZ();
          out.add(user, step, parts, ProxyEntities.headPose(limb.id(), p.headX(), p.headY(), p.headZ()));
          sent++;
        }
      }
    }
    if (sent > 0) {
      LIMB_PACKETS.addAndGet(sent);
      BUNDLES.incrementAndGet();
    }
  }

  private static float angle(float deg) {
    float d = deg % 360f;
    return d > 180f ? d - 360f : d < -180f ? d + 360f : d;
  }

  @Override
  public void setHurt(User user, AnimatedMob mob, boolean hurt) {
    if (this.hurt == hurt) {
      return;
    }
    this.hurt = hurt;
    for (int i = 0; i < limbs.length; i++) {
      if (sentShown[i]) {
        ProxyEntities.sendOne(user, ProxyEntities.setItem(limbs[i].id(), STAND, look(limbs[i])));
      }
    }
  }
}
