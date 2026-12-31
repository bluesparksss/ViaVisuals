package dev.bluesparksss.viavisuals.hud;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.version.VersionManager;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * The recharge bar under the crosshair, drawn as a subtitle: the fake attack speed of a held spear hides the real one.
 * Clients below 1.21.4 draw a shadow under all text: the text shader removes it by its colour, 1.16 has a mask over it.
 * It is cleared before a real title packet passes: tasks after a send run at the flush, behind the whole title.
 */
public final class AttackIndicator extends PacketListenerAbstract {

  private static final Key FONT = Key.key("viavisuals", "attack_indicator");
  private static final int STEPS = 17;
  private static final char FIRST_GLYPH = '\uE000';
  private static final String BACK_4 = "\uE020";
  private static final String BACK_6 = "\uE021";
  private static final String BACK_7 = "\uE022";
  private static final String SHADOW_MASK = "\uE030";
  private static final TextColor NO_SHADOW_MARK = TextColor.color(0xF6F6FA);
  private static final int STAY_TICKS = 100;
  private static final long TITLE_REFRESH_NANOS = 3_000_000_000L;
  private static final long EXPIRY_MARGIN_NANOS = 250_000_000L;
  private static final long INCOMING_HOLD_NANOS = 250_000_000L;

  private static final Style STYLE = style();
  private static final Component EMPTY_TITLE = Component.text(BACK_4, STYLE);
  private static final Component MASK_TITLE = Component.text(SHADOW_MASK, STYLE);
  private static final Component[] BARS = new Component[STEPS];
  private static final Component[] MARKED_BARS = new Component[STEPS];

  static {
    for (int i = 0; i < STEPS; i++) {
      BARS[i] = Component.text(BACK_6 + (char) (FIRST_GLYPH + i) + BACK_7, STYLE);
      MARKED_BARS[i] = BARS[i].color(NO_SHADOW_MARK);
    }
  }

  /** Only touched on the player's event loop. */
  private static final class State {
    int fadeIn = 10;
    int stay = 70;
    int fadeOut = 20;
    Component subtitle;
    long titleUntil;
    long holdUntil;
    long titleSent;
    int shown = -1;
  }

  private static Style style() {
    Style.Builder builder = Style.style().font(FONT).color(NamedTextColor.WHITE);
    try {
      NoShadow.apply(builder);
    } catch (LinkageError olderServer) {
    }
    return builder.build();
  }

  private static final class NoShadow {
    static void apply(Style.Builder builder) {
      builder.shadowColor(ShadowColor.shadowColor(0));
    }
  }

  private final BooleanSupplier enabled;
  private final Map<UUID, State> states = new ConcurrentHashMap<>();

  public AttackIndicator(BooleanSupplier enabled) {
    super(PacketListenerPriority.MONITOR);
    this.enabled = enabled;
  }

  /** progress is the attack charge, 0..1; 1 or more hides the bar. */
  public void show(Player player, float progress) {
    if (!enabled.getAsBoolean() || !(progress < 1.0f)) {
      hide(player);
      return;
    }
    int step = Math.max(0, (int) (progress * STEPS));
    ProtocolVersion version = VersionManager.tryGetVisualVersion(player).orElse(ProtocolVersion.v1_21_4);
    boolean masked = version.olderThan(ProtocolVersion.v1_17);
    Component title = masked ? MASK_TITLE : EMPTY_TITLE;
    Component bar = (masked || version.newerThanOrEqualTo(ProtocolVersion.v1_21_4) ? BARS : MARKED_BARS)[step];
    onLoop(player, (user, st) -> draw(user, st, step, bar, title));
  }

  public void hide(Player player) {
    onLoop(player, (user, st) -> {
      if (st.shown >= 0) {
        remove(user, st, true);
      }
    });
  }

  public void forget(UUID id) {
    states.remove(id);
  }

  private interface Action {
    void run(User user, State st);
  }

  private void onLoop(Player player, Action action) {
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (user == null) {
      return;
    }
    UUID id = player.getUniqueId();
    ChannelHelper.runInEventLoop(user.getChannel(),
        () -> action.run(user, states.computeIfAbsent(id, k -> new State())));
  }

  private void draw(User user, State st, int step, Component bar, Component title) {
    long now = System.nanoTime();
    expire(st, now);
    if (st.titleUntil != 0 || now - st.holdUntil < 0 || st.shown == step) {
      return;
    }
    if (st.shown < 0) {
      user.sendPacketSilently(new WrapperPlayServerSetTitleTimes(0, STAY_TICKS, 0));
    }
    user.sendPacketSilently(new WrapperPlayServerSetTitleSubtitle(bar));
    if (st.shown < 0 || now - st.titleSent > TITLE_REFRESH_NANOS) {
      user.sendPacketSilently(new WrapperPlayServerSetTitleText(title));
      st.titleSent = now;
    }
    st.shown = step;
  }

  private void remove(User user, State st, boolean restoreTimes) {
    user.sendPacketSilently(new WrapperPlayServerClearTitles(false));
    if (st.subtitle != null) {
      user.sendPacketSilently(new WrapperPlayServerSetTitleSubtitle(st.subtitle));
    }
    if (restoreTimes) {
      sendTimes(user, st);
    }
    st.shown = -1;
  }

  private static void sendTimes(User user, State st) {
    user.sendPacketSilently(new WrapperPlayServerSetTitleTimes(st.fadeIn, st.stay, st.fadeOut));
  }

  private static void expire(State st, long now) {
    if (st.titleUntil != 0 && now - st.titleUntil >= 0) {
      st.titleUntil = 0;
      st.subtitle = null;
    }
  }

  private static long visibleUntil(State st, long now) {
    long ticks = (long) st.fadeIn + st.stay + st.fadeOut;
    if (ticks <= 0) {
      return 0;
    }
    long until = now + ticks * 50_000_000L + EXPIRY_MARGIN_NANOS;
    return until == 0 ? 1 : until;
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    var type = event.getPacketType();
    boolean title = type == PacketType.Play.Server.SET_TITLE_TEXT;
    boolean subtitle = type == PacketType.Play.Server.SET_TITLE_SUBTITLE;
    boolean times = type == PacketType.Play.Server.SET_TITLE_TIMES;
    boolean clear = type == PacketType.Play.Server.CLEAR_TITLES;
    boolean join = type == PacketType.Play.Server.JOIN_GAME;
    if (event.isCancelled() || !(title || subtitle || times || clear || join)) {
      return;
    }
    User user = event.getUser();
    UUID id = user.getUUID();
    if (id == null) {
      return;
    }
    State st = states.computeIfAbsent(id, k -> new State());
    long now = System.nanoTime();
    expire(st, now);
    if (join) {
      st.shown = -1;
      st.titleUntil = 0;
      st.subtitle = null;
    } else if (title) {
      st.titleUntil = visibleUntil(st, now);
      if (st.shown >= 0) {
        st.shown = -1;
        user.sendPacketSilently(new WrapperPlayServerSetTitleSubtitle(st.subtitle != null ? st.subtitle : EMPTY_TITLE));
        sendTimes(user, st);
      }
    } else if (subtitle) {
      boolean untouched = event.getLastUsedWrapper() == null;
      var pkt = new WrapperPlayServerSetTitleSubtitle(event);
      if (untouched) {
        event.markForReEncode(false);
      }
      if (st.shown >= 0) {
        remove(user, st, true);
      }
      st.subtitle = pkt.getSubtitle();
      st.holdUntil = now + INCOMING_HOLD_NANOS;
    } else if (times) {
      boolean untouched = event.getLastUsedWrapper() == null;
      var pkt = new WrapperPlayServerSetTitleTimes(event);
      if (untouched) {
        event.markForReEncode(false);
      }
      if (st.shown >= 0) {
        remove(user, st, false);
      }
      st.fadeIn = pkt.getFadeInTicks() >= 0 ? pkt.getFadeInTicks() : st.fadeIn;
      st.stay = pkt.getStayTicks() >= 0 ? pkt.getStayTicks() : st.stay;
      st.fadeOut = pkt.getFadeOutTicks() >= 0 ? pkt.getFadeOutTicks() : st.fadeOut;
      st.holdUntil = now + INCOMING_HOLD_NANOS;
      if (st.titleUntil != 0) {
        st.titleUntil = visibleUntil(st, now);
      }
    } else {
      boolean untouched = event.getLastUsedWrapper() == null;
      var pkt = new WrapperPlayServerClearTitles(event);
      if (untouched) {
        event.markForReEncode(false);
      }
      boolean reset = pkt.getReset();
      st.titleUntil = 0;
      st.subtitle = null;
      if (reset) {
        st.fadeIn = 10;
        st.stay = 70;
        st.fadeOut = 20;
      }
      if (st.shown >= 0) {
        st.shown = -1;
        sendTimes(user, st);
      }
    }
  }
}
