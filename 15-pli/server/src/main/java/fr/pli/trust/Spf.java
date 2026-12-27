package fr.pli.trust;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Cette adresse IP a-t-elle le droit d'envoyer pour ce domaine ? (RFC 7208) */
public final class Spf {
  public enum Result { PASS, FAIL, SOFTFAIL, NEUTRAL, NONE, TEMPERROR, PERMERROR }

  private static final Pattern MODIFIER = Pattern.compile("([A-Za-z][A-Za-z0-9_.-]*)=(.*)", Pattern.DOTALL), CIDR = Pattern.compile("(.*?)(?:/(0|[1-9]\\d?))?(?://(0|[1-9]\\d{0,2}))?", Pattern.DOTALL);
  private static final Pattern MACRO = Pattern.compile("%(?:\\{([slodiphcrtvSLODIPHCRTV])(\\d*)([rR]?)([-.+,/_=]*)\\}|([%_-]))"), TOP = Pattern.compile("(?=.*[A-Za-z-])[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?");

  private static final class Broken extends Exception {
    private static final long serialVersionUID = 1;
    Broken() { super(null, null, false, false); }
  }
  private record Term(Result result, String name, String domain, int bits4, int bits6, InetAddress ip) {}
  private record Policy(List<Term> terms, String redirect) {}

  private final Dns dns;
  private final InetAddress ip;
  private final String sender, helo;
  private int lookups, empty;

  private Spf(Dns dns, InetAddress ip, String sender, String helo) { this.dns = dns; this.ip = ip; this.sender = sender; this.helo = helo; }

  /** Sans expéditeur (avis de non-remise), c'est le nom annoncé par le serveur qui est vérifié. */
  public static Result check(Dns dns, InetAddress ip, String sender, String helo) {
    var s = sender == null || sender.isEmpty() ? "postmaster@" + helo : sender;
    int at = s.lastIndexOf('@');
    if (at <= 0) s = "postmaster@" + s.substring(at + 1);
    try {
      return new Spf(dns, ip, s, helo).host(s.substring(s.lastIndexOf('@') + 1));
    } catch (Broken e) {
      return Result.PERMERROR;
    } catch (Dns.Unavailable e) {
      return Result.TEMPERROR;
    }
  }

  private static boolean hostname(String d) {
    if (d.endsWith(".")) d = d.substring(0, d.length() - 1);
    if (d.isEmpty() || d.length() > 253) return false;
    for (var label : d.split("\\.", -1)) if (label.isEmpty() || label.length() > 63) return false;
    return true;
  }

  private Result host(String domain) throws Broken, Dns.Unavailable {
    if (!hostname(domain) || !domain.contains(".") || domain.startsWith("[")) return Result.NONE;
    var records = dns.txt(domain).stream().filter(r -> r.toLowerCase(Locale.ROOT).matches("v=spf1(?s:$| .*)")).toList();
    if (records.isEmpty()) return Result.NONE;
    if (records.size() > 1) throw new Broken();
    // Une faute de frappe n'importe où dans la règle l'invalide en entier, même après un terme qui conviendrait.
    var policy = parse(records.getFirst());
    for (var term : policy.terms) if (matches(term, domain)) return term.result;
    if (policy.redirect == null) return Result.NEUTRAL;
    count();
    var r = host(expand(policy.redirect, domain));
    if (r == Result.NONE) throw new Broken();
    return r;
  }

  private static Policy parse(String record) throws Broken {
    if (record.chars().anyMatch(c -> c > 126 || c < 32)) throw new Broken();
    var terms = new ArrayList<Term>();
    String redirect = null;
    boolean exp = false;
    for (var word : record.substring(6).split(" +")) {
      if (word.isEmpty()) continue;
      var m = MODIFIER.matcher(word);
      if (m.matches()) {
        syntax(m.group(2), true);
        switch (m.group(1).toLowerCase(Locale.ROOT)) {
          case "redirect" -> { if (redirect != null) throw new Broken(); redirect = domainSpec(m.group(2)); }
          case "exp" -> { if (exp) throw new Broken(); exp = true; domainSpec(m.group(2)); }
          default -> {}
        }
        continue;
      }
      var result = switch (word.charAt(0)) { case '-' -> Result.FAIL; case '~' -> Result.SOFTFAIL; case '?' -> Result.NEUTRAL; default -> Result.PASS; };
      if ("+-~?".indexOf(word.charAt(0)) >= 0) word = word.substring(1);
      int cut = 0;
      while (cut < word.length() && word.charAt(cut) != ':' && word.charAt(cut) != '/') cut++;
      String name = word.substring(0, cut).toLowerCase(Locale.ROOT), rest = word.substring(cut);
      switch (name) {
        case "all" -> { if (!rest.isEmpty()) throw new Broken(); terms.add(new Term(result, name, null, 0, 0, null)); }
        case "include", "exists" -> { if (!rest.startsWith(":")) throw new Broken(); terms.add(new Term(result, name, domainSpec(rest.substring(1)), 0, 0, null)); }
        case "ptr" -> { if (rest.startsWith("/")) throw new Broken(); terms.add(new Term(result, name, rest.isEmpty() ? null : domainSpec(rest.substring(1)), 0, 0, null)); }
        case "a", "mx" -> {
          var c = CIDR.matcher(rest);
          if (!c.matches()) throw new Broken();
          int b4 = c.group(2) == null ? 32 : Integer.parseInt(c.group(2)), b6 = c.group(3) == null ? 128 : Integer.parseInt(c.group(3));
          if (b4 > 32 || b6 > 128) throw new Broken();
          terms.add(new Term(result, name, c.group(1).isEmpty() ? null : domainSpec(c.group(1).substring(1)), b4, b6, null));
        }
        case "ip4", "ip6" -> {
          var parts = rest.isEmpty() ? new String[] {""} : rest.substring(1).split("/", -1);
          int max = name.equals("ip4") ? 32 : 128;
          if (!rest.startsWith(":") || parts.length > 2 || parts.length == 2 && !parts[1].matches("0|[1-9]\\d{0,2}")) throw new Broken();
          int bits = parts.length == 2 ? Integer.parseInt(parts[1]) : max;
          var ip = max == 32 ? ip4(parts[0]) : ip6(parts[0]);
          if (bits > max || ip == null) throw new Broken();
          terms.add(new Term(result, name, null, bits, bits, ip));
        }
        default -> throw new Broken();
      }
    }
    return new Policy(terms, redirect);
  }

  private static void syntax(String s, boolean spaces) throws Broken {
    var rest = MACRO.matcher(s).replaceAll("");
    if (rest.contains("%")) throw new Broken();
    for (var m = MACRO.matcher(s); m.find(); ) if (m.group(2) != null && !m.group(2).isEmpty() && m.group(2).matches("0+")) throw new Broken();
  }
  private static String domainSpec(String s) throws Broken {
    syntax(s, false);
    for (var m = MACRO.matcher(s); m.find(); ) if (m.group(1) != null && "crt".contains(m.group(1).toLowerCase(Locale.ROOT))) throw new Broken();
    if (s.isEmpty()) throw new Broken();
    if (s.endsWith("}") || s.matches("(?s).*%[%_-]")) return s;
    var d = s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    int dot = d.lastIndexOf('.');
    if (dot < 0 || !TOP.matcher(d.substring(dot + 1)).matches()) throw new Broken();
    return s;
  }

  static InetAddress ip4(String s) {
    return s.matches("(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?!$)|$)){4}") ? literal(s) : null;
  }
  static InetAddress ip6(String s) {
    if (!s.contains(":") || !s.matches("[0-9A-Fa-f:.]+")) return null;
    try {
      var a = InetAddress.getByName(s);
      if (!(a instanceof Inet4Address)) return a;
      // Java replie ::ffff:1.2.3.4 en IPv4 ; ici, un ip6: ne doit pas désigner une adresse IPv4.
      var b = new byte[16];
      b[10] = b[11] = -1;
      System.arraycopy(a.getAddress(), 0, b, 12, 4);
      return java.net.Inet6Address.getByAddress(null, b, 0);
    } catch (UnknownHostException e) {
      return null;
    }
  }
  private static InetAddress literal(String s) { try { return InetAddress.getByName(s); } catch (UnknownHostException e) { return null; } }

  private void count() throws Broken { if (++lookups > 10) throw new Broken(); }
  /** Plus de deux questions sans réponse : la règle est à l'abandon, ou sert à faire travailler les autres. */
  private <T> List<T> some(List<T> found) throws Broken { if (found.isEmpty() && ++empty > 2) throw new Broken(); return found; }

  private boolean matches(Term t, String domain) throws Broken, Dns.Unavailable {
    switch (t.name) {
      case "all": return true;
      case "ip4", "ip6": return within(t.ip, t.bits4);
      default: count();
    }
    var target = t.domain == null ? domain : expand(t.domain, domain);
    switch (t.name) {
      case "include": {
        var r = host(target);
        if (r == Result.NONE) throw new Broken();
        return r == Result.PASS;
      }
      case "exists": return hostname(target) && !some(dns.a(target)).isEmpty();
      case "a": return hostname(target) && address(some(own(target)), t);
      case "mx": {
        if (!hostname(target)) return false;
        var hosts = some(dns.mx(target));
        if (hosts.size() > 10) throw new Broken();
        for (var h : hosts) if (hostname(h.host()) && address(some(own(h.host())), t)) return true;
        return false;
      }
      default: {
        var low = target.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
        for (var n : names()) if (n.equals(low) || n.endsWith("." + low)) return true;
        return false;
      }
    }
  }
  private List<InetAddress> own(String name) throws Dns.Unavailable { return ip instanceof Inet4Address ? dns.a(name) : dns.aaaa(name); }
  private boolean address(List<InetAddress> list, Term t) { return list.stream().anyMatch(a -> within(a, ip instanceof Inet4Address ? t.bits4 : t.bits6)); }
  private boolean within(InetAddress net, int bits) {
    byte[] a = net.getAddress(), b = ip.getAddress();
    if (a.length != b.length) return false;
    for (int i = 0; i < bits; i++) if (((a[i / 8] ^ b[i / 8]) >> 7 - i % 8 & 1) != 0) return false;
    return true;
  }
  /** Les noms de cette adresse qui, dans l'autre sens, ramènent bien à elle. */
  private List<String> names() {
    var out = new ArrayList<String>();
    try {
      for (var n : dns.ptr(ip).stream().limit(10).toList()) try { if (own(n).contains(ip)) out.add(n.toLowerCase(Locale.ROOT).replaceAll("\\.$", "")); } catch (Dns.Unavailable e) { /* au suivant */ }
    } catch (Dns.Unavailable e) { /* aucun nom */ }
    return out;
  }

  private String expand(String s, String domain) {
    var out = new StringBuilder();
    var m = MACRO.matcher(s);
    while (m.find()) {
      if (m.group(5) != null) { m.appendReplacement(out, switch (m.group(5)) { case "_" -> " "; case "-" -> "%20"; default -> "%"; }); continue; }
      int at = sender.lastIndexOf('@');
      var value = switch (Character.toLowerCase(m.group(1).charAt(0))) {
        case 's' -> sender;
        case 'l' -> sender.substring(0, at);
        case 'o' -> sender.substring(at + 1);
        case 'd' -> domain;
        case 'i' -> dotted();
        case 'v' -> ip instanceof Inet4Address ? "in-addr" : "ip6";
        case 'h' -> helo;
        default -> { var n = names(); var low = domain.toLowerCase(Locale.ROOT); yield n.contains(low) ? low : n.stream().filter(x -> x.endsWith("." + low)).findFirst().orElse(n.isEmpty() ? "unknown" : n.getFirst()); }
      };
      var parts = new ArrayList<>(List.of(value.split("[" + Pattern.quote(m.group(4).isEmpty() ? "." : m.group(4)) + "]", -1)));
      if (!m.group(3).isEmpty()) java.util.Collections.reverse(parts);
      int keep = m.group(2).isEmpty() ? parts.size() : (int) Math.min(parts.size(), Long.parseLong(m.group(2).length() > 9 ? "999999999" : m.group(2)));
      var text = String.join(".", parts.subList(parts.size() - keep, parts.size()));
      if (Character.isUpperCase(m.group(1).charAt(0))) text = escape(text);
      m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(text));
    }
    var name = m.appendTail(out).toString();
    while (name.length() > 253 && name.indexOf('.') >= 0) name = name.substring(name.indexOf('.') + 1);
    return name;
  }
  private String dotted() {
    if (ip instanceof Inet4Address) return ip.getHostAddress();
    var out = new ArrayList<String>();
    for (byte b : ip.getAddress()) { out.add(Integer.toHexString(b >> 4 & 15)); out.add(Integer.toHexString(b & 15)); }
    return String.join(".", out);
  }
  private static String escape(String s) {
    var out = new StringBuilder();
    for (byte b : s.getBytes(StandardCharsets.UTF_8)) out.append((b & 0x80) == 0 && (Character.isLetterOrDigit(b) || "-._~".indexOf(b) >= 0) ? Character.toString(b) : String.format("%%%02X", b & 0xff));
    return out.toString();
  }
}
