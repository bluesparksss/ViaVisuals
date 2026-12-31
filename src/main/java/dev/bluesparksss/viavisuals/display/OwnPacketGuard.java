package dev.bluesparksss.viavisuals.display;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;

/** Keeps packets that the plugin made itself away from its own listeners, which would take them for server packets. */
public final class OwnPacketGuard extends PacketListenerAbstract {

  private final PacketListenerAbstract listener;

  public OwnPacketGuard(PacketListenerAbstract listener) {
    super(listener.getPriority());
    this.listener = listener;
  }

  @Override
  public void onPacketReceive(PacketReceiveEvent event) {
    listener.onPacketReceive(event);
  }

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (!ProxyEntities.writingOwn()) {
      listener.onPacketSend(event);
    }
  }
}
