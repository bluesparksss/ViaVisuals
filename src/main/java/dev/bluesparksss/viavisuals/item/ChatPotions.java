package dev.bluesparksss.viavisuals.item;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.nbt.NBTByte;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTInt;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.util.adventure.NbtTagHolder;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import dev.bluesparksss.viavisuals.version.VersionManager;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.DataComponentValue;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.entity.Player;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A 1.20.5+ client disconnects on a chat message whose hovered item has a potion it does not know. */
public final class ChatPotions extends PacketListenerAbstract {

  private static final Key CONTENTS = Key.key("minecraft", "potion_contents");
  private static final Key NAME = Key.key("minecraft", "custom_name");

  @Override
  public void onPacketSend(PacketSendEvent event) {
    if (event.getPacketType() != PacketType.Play.Server.SYSTEM_CHAT_MESSAGE || !NewPotions.SUPPORTED
        || !(event.getPlayer() instanceof Player player)) {
      return;
    }
    Optional<ProtocolVersion> client = VersionManager.tryGetProtocolVersion(player);
    if (client.isEmpty() || !NewPotions.anyUnknownTo(client.get())) {
      return;
    }
    Object buf = event.getByteBuf();
    String raw = ByteBufHelper.toString(buf, ByteBufHelper.readerIndex(buf), ByteBufHelper.readableBytes(buf),
        StandardCharsets.ISO_8859_1);
    if (!raw.contains(CONTENTS.value())) {
      return;
    }
    WrapperPlayServerSystemChatMessage pkt = new WrapperPlayServerSystemChatMessage(event);
    Component fixed = fix(pkt.getMessage(), client.get());
    if (fixed != pkt.getMessage()) {
      pkt.setMessage(fixed);
      event.markForReEncode(true);
    }
  }

  private static Component fix(Component msg, ProtocolVersion client) {
    Component out = msg;
    HoverEvent<?> hover = msg.hoverEvent();
    if (hover != null && hover.value() instanceof HoverEvent.ShowItem item) {
      HoverEvent.ShowItem known = fix(item, client);
      if (known != item) {
        out = out.hoverEvent(HoverEvent.showItem(known));
      }
    }
    if (out instanceof TranslatableComponent text && !text.arguments().isEmpty()) {
      List<Component> args = new ArrayList<>();
      boolean dirty = false;
      for (var arg : text.arguments()) {
        Component old = arg.asComponent();
        Component neu = fix(old, client);
        dirty |= neu != old;
        args.add(neu);
      }
      if (dirty) {
        out = text.arguments(args);
      }
    }
    List<Component> kids = new ArrayList<>();
    boolean dirty = false;
    for (Component old : out.children()) {
      Component neu = fix(old, client);
      dirty |= neu != old;
      kids.add(neu);
    }
    return dirty ? out.children(kids) : out;
  }

  private static HoverEvent.ShowItem fix(HoverEvent.ShowItem item, ProtocolVersion client) {
    if (!(item.dataComponents().get(CONTENTS) instanceof NbtTagHolder holder)) {
      return item;
    }
    NBTCompound contents = holder.getTag() instanceof NBTCompound tag ? tag : null;
    String potion = contents != null ? contents.getStringTagValueOrNull("potion")
        : holder.getTag() instanceof NBTString text ? text.getValue() : null;
    NewPotions.Look look = potion == null ? null : NewPotions.unknown(Key.key(potion).value(), client);
    if (look == null) {
      return item;
    }
    Map<Key, DataComponentValue> comps = new HashMap<>(item.dataComponents());
    NBTCompound color = new NBTCompound();
    color.setTag("custom_color", new NBTInt(look.color()));
    comps.put(CONTENTS, new NbtTagHolder(color));
    if (!comps.containsKey(NAME)) {
      NBTCompound name = new NBTCompound();
      name.setTag("translate", new NBTString(NewPotions.nameKey(item.item().value(), Key.key(potion).value())));
      name.setTag("italic", new NBTByte((byte) 0));
      comps.put(NAME, new NbtTagHolder(name));
    }
    return HoverEvent.ShowItem.showItem(item.item(), item.count(), comps);
  }
}
