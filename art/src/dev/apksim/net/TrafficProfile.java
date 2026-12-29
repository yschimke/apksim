package dev.apksim.net;

import java.util.Locale;

/** A standalone guest uses the same profile constants, jitter and loss distributions as the default engine. */
public final class TrafficProfile {
  public static final TrafficProfile ONLINE = new TrafficProfile(Conditions.ONLINE);
  public static final TrafficProfile OFFLINE = new TrafficProfile(Conditions.OFFLINE);
  private final Conditions conditions;

  private TrafficProfile(Conditions conditions) { this.conditions = conditions; }

  public static TrafficProfile parse(String spec) {
    String s = spec.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", ":");
    if (!s.matches("online|offline|3g|lossy|(?:latency|bandwidth):[0-9]+"))
      throw new IllegalArgumentException("expected online, offline, 3g, lossy, latency:MS or bandwidth:KBPS");
    Conditions c = Conditions.parse(s);
    if (c.offline()) return OFFLINE;
    return c.shaped() ? new TrafficProfile(c) : ONLINE;
  }

  public String describe() { return conditions.describe(); }
  public int rate(boolean down) { return down ? conditions.downKbps() : conditions.upKbps(); }
  public int rtt() { return conditions.rtt(); }
  public boolean refuse() { return conditions.refuse(); }
  public boolean reset() { return conditions.reset(); }
}
