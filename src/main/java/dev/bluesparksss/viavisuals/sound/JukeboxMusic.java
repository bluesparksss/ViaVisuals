package dev.bluesparksss.viavisuals.sound;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.jukebox.IJukeboxSong;
import com.github.retrooper.packetevents.protocol.item.jukebox.JukeboxSongs;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.sound.SoundCategory;
import com.github.retrooper.packetevents.protocol.sound.StaticSound;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.compat.RegistrySince;
import dev.bluesparksss.viavisuals.display.ProxyEntities;
import dev.bluesparksss.viavisuals.version.VersionManager;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Songs of a jukebox are a world event with a number, clients without that song stay silent. */
public final class JukeboxMusic extends PacketListenerAbstract implements Listener {

  private static final int START = 1010;
  private static final int STOP = 1011;
  /** Before this version 1011 is the sound of a closing iron door, and ViaBackwards sends it like that. */
  private static final ProtocolVersion KNOWS_STOP = ProtocolVersion.v1_19_4;
  private static final float VOLUME = 4f;
  private static final String DISC = "music_disc.";

  private record Song(String sound, Component title) {
  }

  private final Predicate<UUID> packLoaded;
  private final Map<UUID, Map<Vector3i, String>> playing = new ConcurrentHashMap<>();

  public JukeboxMusic(Predicate<UUID> packLoaded) {
    super(PacketListenerPriority.HIGH);
    this.packLoaded = packLoaded;
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    playing.remove(event.getPlayer().getUniqueId());
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() != PacketType.Play.Server.EFFECT || !(event.getPlayer() instanceof Player player)) {
      return;
    }
    WrapperPlayServerEffect pkt = new WrapperPlayServerEffect(event);
    if (pkt.getType() != START && pkt.getType() != STOP) {
      return;
    }
    Vector3i at = pkt.getPosition();
    Map<Vector3i, String> mine = playing.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
    String old = mine.remove(at);
    if (old != null) {
      player.stopSound(old, org.bukkit.SoundCategory.RECORDS);
    }
    ProtocolVersion client = VersionManager.tryGetProtocolVersion(player).orElse(null);
    if (client == null) {
      return;
    }
    boolean noStop = client.olderThan(KNOWS_STOP);
    if (pkt.getType() == STOP) {
      if (noStop) {
        event.setCancelled(true);
      }
      return;
    }
    Song song = song(pkt);
    if (song != null && noStop) {
      mine.put(at, "minecraft:" + song.sound());
    }
    if (song == null || !packLoaded.test(player.getUniqueId()) || !RegistrySince.get().isTracked(RegistrySince.Kind.SOUND, song.sound())
        || RegistrySince.get().isNative(RegistrySince.Kind.SOUND, song.sound(), client)) {
      return;
    }
    event.setCancelled(true);
    ResourceLocation id = new ResourceLocation("viavisuals", song.sound());
    mine.put(at, id.toString());
    User user = event.getUser();
    ProxyEntities.sendOne(user, new WrapperPlayServerSoundEffect(new StaticSound(id, null), SoundCategory.RECORD,
        new Vector3d(at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5), VOLUME, 1f));
    player.sendActionBar(Component.translatable("record.nowPlaying", song.title()));
  }

  private static Song song(WrapperPlayServerEffect pkt) {
    ClientVersion server = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
    if (server.isOlderThan(ClientVersion.V_1_21)) {
      ItemType disc = ItemTypes.getById(server, pkt.getData());
      if (disc == null || !disc.getName().getKey().startsWith("music_disc_")) {
        return null;
      }
      String name = disc.getName().getKey();
      return new Song(DISC + name.substring(DISC.length()), Component.translatable("item.minecraft." + name + ".desc"));
    }
    IJukeboxSong song = pkt.replaceRegistry(JukeboxSongs.getRegistry()).getById(server, pkt.getData());
    if (song == null || !"minecraft".equals(song.getSound().getSoundId().getNamespace())) {
      return null;
    }
    return new Song(song.getSound().getSoundId().getKey(), song.getDescription());
  }
}
