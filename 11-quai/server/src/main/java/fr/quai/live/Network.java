package fr.quai.live;

import fr.quai.gtfs.GtfsReader;
import fr.quai.plan.Changes;
import fr.quai.plan.Day;
import fr.quai.plan.Timetable;
import fr.quai.store.Disruptions;
import fr.quai.store.Disruptions.Disruption;
import fr.quai.store.Disruptions.Kind;
import fr.quai.store.Feeds;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Le réseau en service, perturbations comprises. Toujours complet : un nouvel état remplace l'ancien d'un seul geste. */
public final class Network {
  private static final int KEPT = 8;

  private record Key(LocalDate date, boolean accessible) {}

  /** État figé. Une recherche garde le même du début à la fin. */
  public static final class State {
    public final long feed;
    public final Timetable timetable;
    public final List<Disruption> disruptions;
    private final Changes changes;
    private final Map<Key, Day> days = new ConcurrentHashMap<>();

    private State(long feed, Timetable timetable, List<Disruption> disruptions) {
      this.feed = feed;
      this.timetable = timetable;
      this.disruptions = disruptions;
      this.changes = changes(timetable, disruptions);
    }

    public Day day(LocalDate date, boolean accessible) {
      var key = new Key(date, accessible);
      var known = days.get(key);
      if (known != null) return known;
      if (days.size() >= KEPT) days.clear();
      return days.computeIfAbsent(key, k -> new Day(timetable, date, accessible, changes));
    }
  }

  private final Feeds feeds;
  private final Disruptions disruptions;
  private final Runnable changed;
  private volatile State state;

  /** changed : appelé après chaque remplacement. */
  public Network(Feeds feeds, Disruptions disruptions, Runnable changed) {
    this.feeds = feeds;
    this.disruptions = disruptions;
    this.changed = changed;
  }

  /** null tant qu'aucun horaire n'est en service. */
  public State state() {
    return state;
  }

  /** Relit la base, et ne fait rien si l'état en mémoire est déjà le bon. */
  public synchronized void refresh() {
    var active = feeds.active();
    if (active.isEmpty()) return;
    var old = state;
    var list = disruptions.current();
    boolean same = old != null && old.feed == active.getAsLong();
    if (same && old.disruptions.equals(list)) return;
    var next = new State(active.getAsLong(), same ? old.timetable : load(active.getAsLong()), list);
    // Prépare d'avance les jours déjà demandés : les voyageurs n'attendent pas.
    if (old != null) old.days.keySet().forEach(k -> next.day(k.date, k.accessible));
    state = next;
    changed.run();
  }

  private Timetable load(long feed) {
    try {
      var file = Files.createTempFile("quai", ".zip");
      try {
        Files.write(file, feeds.file(feed));
        return GtfsReader.read(file).timetable();
      } finally {
        Files.delete(file);
      }
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** Traduit les identifiants du fichier. Ceux que les horaires en service ne connaissent pas sont sans effet. */
  static Changes changes(Timetable t, List<Disruption> list) {
    var cancelled = new HashSet<Changes.TripDay>();
    var delays = new HashMap<Changes.TripDay, Changes.Delay>();
    var closures = new ArrayList<Changes.Closure>();
    for (var d : list) {
      if (d.kind() == Kind.CLOSE && t.station(d.station()) >= 0) {
        var stops = new BitSet();
        for (int s : t.stations[t.station(d.station())].stops()) stops.set(s);
        closures.add(new Changes.Closure(stops, d.starts(), d.ends()));
      }
      if (d.trip() == null || t.trip(d.trip()) < 0) continue;
      var key = new Changes.TripDay(t.trip(d.trip()), d.day());
      if (d.kind() == Kind.CANCEL) cancelled.add(key);
      if (d.kind() == Kind.DELAY) delays.put(key, new Changes.Delay(call(t, key.trip(), d.fromStop()), d.minutes() * 60));
    }
    return new Changes(cancelled, delays, closures);
  }

  /** Premier passage à ce quai, ou 0. */
  public static int call(Timetable t, int trip, String stop) {
    int[] stops = t.trips[trip].stops();
    for (int i = 0; i < stops.length; i++) if (t.stops[stops[i]].id().equals(stop)) return i;
    return 0;
  }
}
