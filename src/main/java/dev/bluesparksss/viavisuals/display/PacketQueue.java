package dev.bluesparksss.viavisuals.display;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Packets of one server tick, written together per player and per moment within that tick. */
public final class PacketQueue {

  private static final int TICK_MS = 50;
  private static final int REMEMBER_TICKS = 100;

  /** {@code written} belongs to the network thread of the player. */
  private static final class Batch {
    final List<PacketWrapper<?>> packets = new ArrayList<>();
    boolean written;
  }

  private final Map<User, TreeMap<Integer, Batch>> waiting = new HashMap<>();
  private Map<User, List<Batch>> last = Map.of();
  private volatile Set<Integer> gone = ConcurrentHashMap.newKeySet();
  private volatile Set<Integer> goneBefore = Set.of();
  private int flushes;

  public void add(User user, PacketWrapper<?> pkt) {
    add(user, 0, 1, pkt);
  }

  /** {@code step} of {@code steps} equal parts of the tick. */
  public void add(User user, int step, int steps, PacketWrapper<?> pkt) {
    waiting.computeIfAbsent(user, k -> new TreeMap<>()).computeIfAbsent(step * TICK_MS / steps, k -> new Batch()).packets.add(pkt);
  }

  /** A spawn that is still waiting must not follow the removal of its entity. */
  public void gone(int... ids) {
    for (int id : ids) {
      gone.add(id);
    }
  }

  public void flush() {
    if (++flushes % REMEMBER_TICKS == 0) {
      goneBefore = gone;
      gone = ConcurrentHashMap.newKeySet();
    }
    if (waiting.isEmpty()) {
      last = Map.of();
      return;
    }
    Map<User, List<Batch>> sent = new HashMap<>();
    waiting.forEach((user, moments) -> {
      List<Batch> late = last.getOrDefault(user, List.of());
      if (!late.isEmpty()) {
        ChannelHelper.runInEventLoop(user.getChannel(), () -> late.forEach(batch -> write(user, batch)));
      }
      moments.forEach((delay, batch) -> {
        Runnable write = () -> ChannelHelper.runInEventLoop(user.getChannel(), () -> write(user, batch));
        if (delay == 0) {
          write.run();
        } else {
          CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS).execute(write);
        }
      });
      sent.put(user, new ArrayList<>(moments.values()));
    });
    last = sent;
    waiting.clear();
  }

  private void write(User user, Batch batch) {
    if (batch.written || !ChannelHelper.isOpen(user.getChannel())) {
      return;
    }
    batch.written = true;
    List<PacketWrapper<?>> wanted = new ArrayList<>(batch.packets);
    wanted.removeIf(pkt -> pkt instanceof WrapperPlayServerSpawnEntity spawn
        && (gone.contains(spawn.getEntityId()) || goneBefore.contains(spawn.getEntityId())));
    ProxyEntities.write(user, wanted);
    user.flushPackets();
  }
}
