package dev.bluesparksss.viavisuals.version;

import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.protocol.version.VersionType;
import dev.bluesparksss.viavisuals.compat.RegistrySince;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

public final class ClientProfiles {

  public enum Source { VIA, PROXY, MOD, OVERRIDE }

  public enum Pack { NONE, PENDING, LOADED, FAILED }

  public enum Tier { NATIVE, UNSUPPORTED, VISUAL, PLAIN }

  public record Profile(ProtocolVersion connection, ProtocolVersion client, ProtocolVersion real, Source source,
                        Pack pack, Tier tier) {
  }

  private record Details(ProtocolVersion version, Source source) {
  }

  private record Known(ProtocolVersion connection, Optional<Profile> profile, Optional<ProtocolVersion> client,
                       Optional<ProtocolVersion> visual) {
  }

  /** What was reported about a player. A change makes a new one, so {@code known} never outlives its inputs. */
  private static final class State {
    private static final State EMPTY = new State(null, null, Pack.NONE);

    private final Details details;
    private final ProtocolVersion forced;
    private final Pack pack;
    private volatile Known known;

    private State(Details details, ProtocolVersion forced, Pack pack) {
      this.details = details;
      this.forced = forced;
      this.pack = pack;
    }
  }

  private static final Known UNKNOWN = new Known(null, Optional.empty(), Optional.empty(), Optional.empty());
  private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();
  private static final Map<ProtocolVersion, Known> PLAIN = new ConcurrentHashMap<>();

  private ClientProfiles() {
  }

  public static Optional<Profile> of(UUID id) {
    return known(id).profile();
  }

  static Optional<ProtocolVersion> client(UUID id) {
    return known(id).client();
  }

  static Optional<ProtocolVersion> visual(UUID id) {
    return known(id).visual();
  }

  private static Known known(UUID id) {
    ProtocolVersion conn = id == null ? null : connection(id);
    if (conn == null) {
      return UNKNOWN;
    }
    State state = STATES.get(id);
    if (state == null) {
      Known known = PLAIN.get(conn);
      return known != null ? known : PLAIN.computeIfAbsent(conn, ver -> resolve(ver, State.EMPTY));
    }
    Known known = state.known;
    if (known == null || known.connection() != conn) {
      known = resolve(conn, state);
      state.known = known;
    }
    return known;
  }

  private static Known resolve(ProtocolVersion conn, State state) {
    ProtocolVersion client = conn;
    ProtocolVersion real = conn;
    Source source = Source.VIA;
    Details det = state.details;
    if (det != null) {
      if (det.version().olderThan(conn)) {
        client = det.version();
        real = det.version();
        source = det.source();
      } else if (det.source() == Source.MOD) {
        real = det.version();
        source = Source.MOD;
      }
    }
    if (state.forced != null) {
      client = state.forced;
      real = state.forced;
      source = Source.OVERRIDE;
    }
    Tier tier = tier(client, state.pack);
    return new Known(conn, Optional.of(new Profile(conn, client, real, source, state.pack, tier)), Optional.of(client),
        tier == Tier.VISUAL || tier == Tier.NATIVE ? Optional.of(client) : Optional.empty());
  }

  private static Tier tier(ProtocolVersion client, Pack pack) {
    if (!client.olderThan(RegistrySince.serverVersion())) {
      return Tier.NATIVE;
    }
    if (!VersionManager.isSupported(client)) {
      return Tier.UNSUPPORTED;
    }
    return pack == Pack.FAILED ? Tier.PLAIN : Tier.VISUAL;
  }

  private static ProtocolVersion connection(UUID id) {
    try {
      ProtocolVersion version = Via.getAPI().getPlayerProtocolVersion(id);
      if (!version.isKnown() || version.equalTo(ProtocolVersion.unknown)) {
        return null;
      }
      return version;
    } catch (RuntimeException ign) {
      return null;
    }
  }

  public static boolean setDetails(UUID id, ProtocolVersion version, Source source) {
    ProtocolVersion before = of(id).map(Profile::client).orElse(null);
    Details prev = change(id, old -> new State(new Details(version, source), old.forced, old.pack)).details;
    if (prev != null && prev.version().equalTo(version) && prev.source() == source) {
      return false;
    }
    ProtocolVersion after = of(id).map(Profile::client).orElse(null);
    return before == null || after == null || !before.equalTo(after);
  }

  public static void setOverride(UUID id, ProtocolVersion version) {
    change(id, old -> new State(old.details, version, old.pack));
  }

  private static State change(UUID id, UnaryOperator<State> edit) {
    State[] prev = {State.EMPTY};
    STATES.compute(id, (key, old) -> {
      prev[0] = old == null ? State.EMPTY : old;
      return edit.apply(prev[0]);
    });
    return prev[0];
  }

  public static boolean setPack(UUID id, Pack pack) {
    Tier before = of(id).map(Profile::tier).orElse(null);
    change(id, old -> new State(old.details, old.forced, pack));
    Tier after = of(id).map(Profile::tier).orElse(null);
    return before != after;
  }

  public static Pack pack(UUID id) {
    State state = STATES.get(id);
    return state == null ? Pack.NONE : state.pack;
  }

  public static void forget(UUID id) {
    STATES.remove(id);
  }

  public static ProtocolVersion parse(int version, String type) {
    ProtocolVersion found = null;
    if (type != null) {
      try {
        found = ProtocolVersion.getProtocol(VersionType.valueOf(type), version);
      } catch (IllegalArgumentException | NullPointerException ex) {
        found = null;
      }
    }
    if (found == null || !found.isKnown()) {
      found = ProtocolVersion.getProtocol(version);
    }
    return found != null && found.isKnown() ? found : null;
  }
}
