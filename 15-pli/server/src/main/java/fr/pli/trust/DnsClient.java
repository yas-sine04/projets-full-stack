package fr.pli.trust;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Client DNS : UDP, puis TCP si la réponse est tronquée, avec une courte mémoire. Celui du JDK abîme les longs TXT. */
public final class DnsClient implements Dns {
  private static final int A = 1, PTR = 12, MX = 15, TXT = 16, AAAA = 28;
  private static final SecureRandom RANDOM = new SecureRandom();
  private record Question(String name, int type) {}
  private record Answer(List<byte[]> data, long until) {}

  private final List<InetSocketAddress> servers;
  private final ConcurrentHashMap<Question, Answer> memory = new ConcurrentHashMap<>();

  public DnsClient(String server) {
    var list = new ArrayList<InetSocketAddress>();
    if (server != null && !server.isBlank()) { int colon = server.lastIndexOf(':'); list.add(new InetSocketAddress(server.substring(0, colon < 0 ? server.length() : colon), colon < 0 ? 53 : Integer.parseInt(server.substring(colon + 1)))); }
    else try {
      for (var line : Files.readAllLines(Path.of("/etc/resolv.conf"))) if (line.startsWith("nameserver ")) list.add(new InetSocketAddress(line.substring(11).strip(), 53));
    } catch (IOException e) { /* pas un système Unix */ }
    if (list.isEmpty()) list.add(new InetSocketAddress("127.0.0.1", 53));
    servers = List.copyOf(list);
  }

  @Override public List<String> txt(String name) throws Unavailable {
    return ask(name, TXT).stream().map(d -> {
      // Un enregistrement est une suite de morceaux de 255 octets au plus, à recoller sans rien entre eux.
      var out = new ByteArrayOutputStream();
      for (int i = 0; i < d.length; i += (d[i] & 0xff) + 1) out.write(d, i + 1, Math.min(d[i] & 0xff, d.length - i - 1));
      return out.toString(StandardCharsets.UTF_8);
    }).toList();
  }
  @Override public List<InetAddress> a(String name) throws Unavailable { return addresses(name, A, 4); }
  @Override public List<InetAddress> aaaa(String name) throws Unavailable { return addresses(name, AAAA, 16); }
  private List<InetAddress> addresses(String name, int type, int size) throws Unavailable {
    var out = new ArrayList<InetAddress>();
    for (var d : ask(name, type)) if (d.length == size) try { out.add(InetAddress.getByAddress(d)); } catch (IOException e) { throw new IllegalStateException(e); }
    return out;
  }
  @Override public List<Mx> mx(String name) throws Unavailable {
    return ask(name, MX).stream().map(d -> new Mx((d[0] & 0xff) << 8 | d[1] & 0xff, new String(d, 2, d.length - 2, StandardCharsets.ISO_8859_1))).sorted((a, b) -> a.preference() - b.preference()).toList();
  }
  @Override public List<String> ptr(InetAddress ip) throws Unavailable { return ask(reverse(ip), PTR).stream().map(d -> new String(d, StandardCharsets.ISO_8859_1)).toList(); }

  static String reverse(InetAddress ip) {
    var b = ip.getAddress();
    var out = new StringBuilder();
    for (int i = b.length - 1; i >= 0; i--) if (b.length == 4) out.append(b[i] & 0xff).append('.'); else out.append(Integer.toHexString(b[i] & 15)).append('.').append(Integer.toHexString(b[i] >> 4 & 15)).append('.');
    return out + (b.length == 4 ? "in-addr.arpa" : "ip6.arpa");
  }

  private List<byte[]> ask(String name, int type) throws Unavailable {
    var question = new Question(name.toLowerCase(Locale.ROOT).replaceAll("\\.$", ""), type);
    var known = memory.get(question);
    if (known != null && known.until > System.nanoTime()) return known.data;
    int id = RANDOM.nextInt(65536);
    var out = ByteBuffer.allocate(600);
    out.putShort((short) id).putShort((short) 0x0100).putShort((short) 1).putShort((short) 0).putShort((short) 0).putShort((short) 1);
    for (var label : question.name.split("\\.")) {
      var b = label.getBytes(StandardCharsets.UTF_8);
      if (b.length == 0 || b.length > 63 || out.position() + b.length > 270) return List.of();
      out.put((byte) b.length).put(b);
    }
    // EDNS : accepter des réponses de 1232 octets sans passer par TCP.
    out.put((byte) 0).putShort((short) type).putShort((short) 1).put((byte) 0).putShort((short) 41).putShort((short) 1232).putInt(0).putShort((short) 0);
    var query = java.util.Arrays.copyOf(out.array(), out.position());
    IOException last = null;
    for (int attempt = 0; attempt < 2; attempt++) for (var server : servers) {
      try {
        var answer = udp(server, query, id);
        if ((answer[2] & 2) != 0) answer = tcp(server, query);
        int code = answer[3] & 15;
        if (code != 0 && code != 3) { last = new IOException("réponse " + code); continue; }
        var ttl = new long[] {300};
        var data = read(answer, type, ttl);
        if (memory.size() > 10_000) memory.clear();
        memory.put(question, new Answer(data, System.nanoTime() + Math.clamp(ttl[0], 5, 300) * 1_000_000_000L));
        return data;
      } catch (IOException e) {
        last = e;
      } catch (IndexOutOfBoundsException e) {
        last = new IOException("réponse illisible");
      }
    }
    throw new Unavailable("Le DNS ne répond pas pour " + name + " (" + last.getMessage() + ")");
  }

  private static byte[] udp(InetSocketAddress server, byte[] query, int id) throws IOException {
    try (var socket = new DatagramSocket()) {
      socket.connect(server);
      socket.setSoTimeout(2500);
      socket.send(new DatagramPacket(query, query.length));
      var buffer = new byte[4096];
      while (true) {
        var p = new DatagramPacket(buffer, buffer.length);
        socket.receive(p);
        if (p.getLength() >= 12 && ((buffer[0] & 0xff) << 8 | buffer[1] & 0xff) == id) return java.util.Arrays.copyOf(buffer, p.getLength());
      }
    }
  }
  private static byte[] tcp(InetSocketAddress server, byte[] query) throws IOException {
    try (var socket = new Socket()) {
      socket.connect(server, 3000);
      socket.setSoTimeout(3000);
      var framed = new byte[query.length + 2];
      framed[0] = (byte) (query.length >> 8);
      framed[1] = (byte) query.length;
      System.arraycopy(query, 0, framed, 2, query.length);
      socket.getOutputStream().write(framed);
      var in = new DataInputStream(socket.getInputStream());
      var answer = new byte[in.readUnsignedShort()];
      in.readFully(answer);
      if (answer.length < 12) throw new IOException("réponse trop courte");
      return answer;
    }
  }

  private static List<byte[]> read(byte[] m, int type, long[] ttl) {
    var in = ByteBuffer.wrap(m);
    int questions = in.getShort(4), answers = in.getShort(6) & 0xffff;
    in.position(12);
    while (questions-- > 0) { name(in); in.position(in.position() + 4); }
    var out = new ArrayList<byte[]>();
    while (answers-- > 0) {
      name(in);
      int t = in.getShort();
      in.getShort();
      ttl[0] = Math.min(ttl[0], in.getInt() & 0xffffffffL);
      int size = in.getShort() & 0xffff, next = in.position() + size;
      // Les alias (CNAME) arrivent avec leur cible : il suffit de garder le type demandé.
      if (t == type) {
        if (type == PTR) out.add(name(in).getBytes(StandardCharsets.ISO_8859_1));
        else if (type == MX) { byte a = in.get(), b = in.get(); var host = name(in).getBytes(StandardCharsets.ISO_8859_1); var d = new byte[host.length + 2]; d[0] = a; d[1] = b; System.arraycopy(host, 0, d, 2, host.length); out.add(d); }
        else { var d = new byte[size]; in.get(d); out.add(d); }
      }
      in.position(next);
    }
    return out;
  }
  private static String name(ByteBuffer in) {
    var out = new StringBuilder();
    int back = -1;
    for (int hops = 0; hops < 130; hops++) {
      int n = in.get() & 0xff;
      if (n == 0) break;
      if (n >= 192) { int to = (n & 63) << 8 | in.get() & 0xff; if (back < 0) back = in.position(); in.position(to); continue; }
      var b = new byte[n];
      in.get(b);
      if (!out.isEmpty()) out.append('.');
      out.append(new String(b, StandardCharsets.ISO_8859_1));
    }
    if (back >= 0) in.position(back);
    return out.toString();
  }
}
