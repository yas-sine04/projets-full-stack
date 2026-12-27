package fr.pli.trust;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L'adresse affichée est-elle couverte par SPF ou DKIM, et que demande son domaine sinon ? Le domaine principal est trouvé
 * en remontant le DNS (RFC 9989), sans liste de suffixes à tenir à jour.
 */
public final class Dmarc {
  private Dmarc() {}
  public enum Policy { NONE, QUARANTINE, REJECT }
  /** published : le domaine a une politique. */
  public record Verdict(boolean published, boolean pass, Policy policy) {}

  public static Verdict check(Dns dns, String from, Spf.Result spf, String spfDomain, List<Dkim.Check> dkim) throws Dns.Unavailable {
    from = from.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
    var walk = walk(dns, from);
    var own = walk.get(from);
    var top = organization(from, walk);
    var record = own != null ? own : walk.get(top);
    // Rien au nom du domaine principal : la politique du suffixe public, s'il en a une.
    if (record == null && !walk.isEmpty()) record = walk.values().stream().filter(r -> "y".equals(r.get("psd"))).findFirst().orElse(null);
    if (record == null) return new Verdict(false, false, Policy.NONE);
    boolean pass = spf == Spf.Result.PASS && aligned(dns, from, top, spfDomain, "s".equals(record.get("aspf")));
    for (var c : dkim) if (!pass && c.result() == Dkim.Result.PASS) pass = aligned(dns, from, top, c.domain(), "s".equals(record.get("adkim")));
    var wanted = record.get("p");
    if (own == null) {
      if (record.containsKey("sp")) wanted = record.get("sp");
      if (record.containsKey("np") && missing(dns, from)) wanted = record.get("np");
    }
    var policy = switch (wanted == null ? "" : wanted.toLowerCase(Locale.ROOT)) { case "reject" -> Policy.REJECT; case "quarantine" -> Policy.QUARANTINE; default -> Policy.NONE; };
    // Politique à l'essai : un cran en dessous.
    if ("y".equals(record.get("t")) && policy != Policy.NONE) policy = Policy.values()[policy.ordinal() - 1];
    return new Verdict(true, pass, policy);
  }

  private static boolean missing(Dns dns, String d) throws Dns.Unavailable { return dns.a(d).isEmpty() && dns.aaaa(d).isEmpty() && dns.mx(d).isEmpty(); }

  private static boolean aligned(Dns dns, String from, String top, String other, boolean strict) throws Dns.Unavailable {
    other = other.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
    if (other.equals(from)) return true;
    return !strict && !other.isEmpty() && organization(other, walk(dns, other)).equals(top);
  }

  /** Les politiques trouvées en remontant, au plus huit questions quelle que soit la longueur du nom. */
  private static Map<String, Map<String, String>> walk(Dns dns, String domain) throws Dns.Unavailable {
    var out = new LinkedHashMap<String, Map<String, String>>();
    var labels = domain.split("\\.");
    for (int i = 0, asked = 0; i < labels.length && asked < 8; asked++) {
      var name = String.join(".", List.of(labels).subList(i, labels.length));
      Map<String, String> found = null;
      int count = 0;
      for (var r : dns.txt("_dmarc." + name)) if (r.matches("(?s)v\\s*=\\s*DMARC1\\s*(;.*)?")) { found = Dkim.tags(r); count++; }
      if (count == 1 && found != null) { out.put(name, found); if (found.containsKey("psd") && !"u".equals(found.get("psd"))) break; }
      i = i == 0 && labels.length > 8 ? labels.length - 7 : i + 1;
    }
    return out;
  }
  private static String organization(String domain, Map<String, Map<String, String>> walk) {
    String top = domain;
    for (var e : walk.entrySet()) {
      if ("n".equals(e.getValue().get("psd"))) return e.getKey();
      if ("y".equals(e.getValue().get("psd")) && !e.getKey().equals(domain)) {
        var below = domain.substring(0, domain.length() - e.getKey().length() - 1);
        return below.substring(below.lastIndexOf('.') + 1) + "." + e.getKey();
      }
      top = e.getKey();
    }
    return top;
  }
}
