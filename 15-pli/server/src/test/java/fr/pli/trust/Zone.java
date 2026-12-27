package fr.pli.trust;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Un DNS de papier. */
public final class Zone implements Dns {
  private final Map<String, List<String>> records = new HashMap<>();

  public Zone add(String name, String type, String value) { records.computeIfAbsent(key(name, type), k -> new ArrayList<>()).add(value); return this; }
  private static String key(String name, String type) { return name.toLowerCase(Locale.ROOT).replaceAll("\\.$", "") + " " + type; }
  private List<String> get(String name, String type) throws Unavailable {
    for (int i = 0; i < 10; i++) {
      if (records.containsKey(key(name, "TIMEOUT")) && !records.containsKey(key(name, type))) throw new Unavailable(name);
      var alias = records.get(key(name, "CNAME"));
      if (alias == null) return records.getOrDefault(key(name, type), List.of());
      name = alias.getFirst();
    }
    return List.of();
  }
  private List<InetAddress> ips(String name, String type) throws Unavailable { return get(name, type).stream().map(Zone::ip).toList(); }
  static InetAddress ip(String s) { try { return InetAddress.getByName(s); } catch (java.net.UnknownHostException e) { throw new IllegalArgumentException(e); } }

  @Override public List<String> txt(String name) throws Unavailable { return get(name, "TXT"); }
  @Override public List<InetAddress> a(String name) throws Unavailable { return ips(name, "A"); }
  @Override public List<InetAddress> aaaa(String name) throws Unavailable { return ips(name, "AAAA"); }
  @Override public List<Mx> mx(String name) throws Unavailable { return get(name, "MX").stream().map(v -> v.split(" ", 2)).map(v -> new Mx(Integer.parseInt(v[0]), v[1])).toList(); }
  @Override public List<String> ptr(InetAddress ip) throws Unavailable { return get(DnsClient.reverse(ip), "PTR"); }
}
