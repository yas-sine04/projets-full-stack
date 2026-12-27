package fr.pouls;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Une heure que le test déplace. */
public final class TestClock extends Clock {
  private volatile long now;
  public TestClock(long now) { this.now = now; }
  public void set(long now) { this.now = now; }
  public void advance(long ms) { now += ms; }
  @Override public long millis() { return now; }
  @Override public Instant instant() { return Instant.ofEpochMilli(now); }
  @Override public ZoneId getZone() { return ZoneOffset.UTC; }
  @Override public Clock withZone(ZoneId zone) { return this; }
}
