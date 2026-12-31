package dev.bluesparksss.viavisuals.hud;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.version.ClientProfiles;
import dev.bluesparksss.viavisuals.version.VersionManager;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Plays the logo once on the action bar after a client loaded the pack. The client keeps the last picture for 40 ticks and
 * fades it out over 20, as every action bar. The text colour is the mark the pack's text shader looks for.
 */
public final class PackLogo extends PacketListenerAbstract implements Listener {

  private static final Key FONT = Key.key("viavisuals", "logo");
  private static final Key FONT_SHADED = Key.key("viavisuals", "logo_shaded");
  private static final TextColor MARK = TextColor.color(0xFEFAF6);
  private static final String LOADING_KEY = "viavisuals.logo";
  private static final char FIRST_GLYPH = '\uE000';
  private static final char AHEAD = '\uE0F0';
  private static final char BACK = '\uE0F1';

  /** The status packet leaves the client when its loading screen starts to fade. */
  private static final int LOADING_SCREEN_TICKS = 35;
  private static final int REPEAT_TICKS = 20;
  private static final int FOREIGN_TICKS = 60;
  /** Later than this the player is in the middle of the game. */
  private static final int LATEST_START_TICKS = 300;

  private static final class State {
    volatile long foreignUntil;
    volatile boolean done;
    volatile ScheduledFuture<?> playing;
    long loadedAt = -1;
    long lastSent = Long.MIN_VALUE / 2;
    int lastStep = -1;
  }

  private final JavaPlugin plugin;
  private final int frameMillis;
  private final int[] steps;
  private final Map<UUID, State> states = new ConcurrentHashMap<>();
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
    Thread thread = new Thread(task, "ViaVisuals logo");
    thread.setDaemon(true);
    return thread;
  });
  private volatile boolean enabled = true;
  private volatile long tick;

  public PackLogo(JavaPlugin plugin, InputStream in) {
    super(PacketListenerPriority.MONITOR);
    this.plugin = plugin;
    JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
    frameMillis = json.get("frameMillis").getAsInt();
    var list = json.getAsJsonArray("steps");
    steps = new int[list.size()];
    for (int i = 0; i < steps.length; i++) {
      steps[i] = list.get(i).getAsInt();
    }
    Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
  }

  public void configure(FileConfiguration conf) {
    boolean before = enabled;
    enabled = conf.getBoolean("logo-animation", true);
    if (!enabled) {
      states.values().forEach(PackLogo::finish);
    } else if (!before) {
      Bukkit.getOnlinePlayers().forEach(plr -> states.computeIfAbsent(plr.getUniqueId(), k -> new State()).done = true);
    }
  }

  public void shutdown() {
    timer.shutdownNow();
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    State st = states.remove(event.getPlayer().getUniqueId());
    if (st != null) {
      finish(st);
    }
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    var type = event.getPacketType();
    if (type != PacketType.Play.Server.ACTION_BAR && type != PacketType.Play.Server.SYSTEM_CHAT_MESSAGE) {
      return;
    }
    UUID id = event.getUser().getUUID();
    State st = id == null ? null : states.get(id);
    if (st == null || st.done || event.isCancelled()) {
      return;
    }
    if (type == PacketType.Play.Server.SYSTEM_CHAT_MESSAGE) {
      if (!new WrapperPlayServerSystemChatMessage(event).isOverlay()) {
        return;
      }
    } else {
      Component text = new WrapperPlayServerActionBar(event).getActionBarText();
      if (text == null || MARK.equals(text.color()) && isLogo(text.style().font())) {
        return;
      }
    }
    st.foreignUntil = tick + FOREIGN_TICKS;
    if (st.playing != null) {
      finish(st);
    }
  }

  private static boolean isLogo(Key font) {
    return FONT.equals(font) || FONT_SHADED.equals(font);
  }

  private static void finish(State st) {
    st.done = true;
    ScheduledFuture<?> task = st.playing;
    if (task != null) {
      task.cancel(false);
    }
  }

  private void tick() {
    tick++;
    if (!enabled) {
      return;
    }
    for (Player player : Bukkit.getOnlinePlayers()) {
      ClientProfiles.Pack pack = ClientProfiles.pack(player.getUniqueId());
      if (pack == ClientProfiles.Pack.NONE) {
        continue;
      }
      State st = states.computeIfAbsent(player.getUniqueId(), k -> new State());
      if (!st.done) {
        update(player, pack, st);
      }
    }
  }

  private void update(Player player, ClientProfiles.Pack pack, State st) {
    if (pack != ClientProfiles.Pack.LOADED) {
      if (st.playing != null) {
        finish(st);
        return;
      }
      st.loadedAt = -1;
    } else if (st.loadedAt < 0) {
      st.loadedAt = tick;
      st.lastSent = Long.MIN_VALUE / 2;
    }
    if (st.playing == null && st.loadedAt >= 0 && tick - st.loadedAt > LATEST_START_TICKS) {
      finish(st);
      return;
    }
    if (st.playing != null || pack == ClientProfiles.Pack.FAILED || tick < st.foreignUntil) {
      return;
    }
    ProtocolVersion version = VersionManager.tryGetVisualVersion(player).orElse(null);
    User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
    if (version == null || user == null) {
      return;
    }
    // The action bar has a text shadow of its own from 1.19.
    Style style = Style.style(MARK).font(version.olderThan(ProtocolVersion.v1_19) ? FONT_SHADED : FONT);
    if (pack == ClientProfiles.Pack.LOADED && tick - st.loadedAt >= LOADING_SCREEN_TICKS) {
      long start = System.nanoTime();
      st.playing = timer.scheduleAtFixedRate(() -> play(user, st, style, start), 0, frameMillis, TimeUnit.MILLISECONDS);
    } else if (tick - st.lastSent >= REPEAT_TICKS) {
      if (pack == ClientProfiles.Pack.LOADED) {
        send(user, picture(0, style));
      } else if (version.newerThanOrEqualTo(ProtocolVersion.v1_19_4)) {
        // Only the pack knows the key, so a client without it shows the empty fallback instead of boxes.
        send(user, Component.translatable().key(LOADING_KEY).fallback("").style(style).build());
      }
      st.lastSent = tick;
    }
  }

  private void play(User user, State st, Style style, long start) {
    if (st.done) {
      finish(st);
      return;
    }
    try {
      int step = (int) Math.min((System.nanoTime() - start) / (frameMillis * 1_000_000L), steps.length - 1);
      if (step != st.lastStep) {
        st.lastStep = step;
        send(user, picture(steps[step], style));
      }
      if (step == steps.length - 1) {
        finish(st);
      }
    } catch (RuntimeException ex) {
      finish(st);
      plugin.getLogger().log(java.util.logging.Level.WARNING, "Logo animation failed for " + user.getName(), ex);
    }
  }

  private static Component picture(int index, Style style) {
    return Component.text("" + AHEAD + (char) (FIRST_GLYPH + index) + BACK, style);
  }

  private static void send(User user, Component text) {
    user.sendPacket(new WrapperPlayServerActionBar(text));
  }
}
