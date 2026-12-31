package dev.bluesparksss.viavisuals.version;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.configuration.client.WrapperConfigClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.configuration.server.WrapperConfigServerKeepAlive;
import io.netty.channel.Channel;

/**
 * Clients below 1.20.2 have no configuration phase. Their answer to a keepalive of that phase arrives after it, when
 * Paper no longer accepts it and kicks the player with "Timed out".
 */
public final class LoginKeepAlive extends PacketListenerAbstract {

  public LoginKeepAlive() {
    super(PacketListenerPriority.LOWEST);
  }

  @Override
  public void onPacketSend(PacketSendEvent ev) {
    if (ev.getPacketType() != PacketType.Configuration.Server.KEEP_ALIVE) {
      return;
    }
    User user = ev.getUser();
    ClientVersion version = user.getClientVersion();
    if (version == null || !version.isOlderThan(ClientVersion.V_1_20_2)) {
      return;
    }
    long id = new WrapperConfigServerKeepAlive(ev).getId();
    ev.setCancelled(true);
    ((Channel) user.getChannel()).eventLoop().execute(() -> {
      if (user.getDecoderState() == ConnectionState.CONFIGURATION) {
        user.receivePacketSilently(new WrapperConfigClientKeepAlive(id));
      }
    });
  }
}
