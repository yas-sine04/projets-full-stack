package fr.pli.smtp;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.LoggerFactory;

/** Accepte des connexions, chacune servie par son fil léger, en limitant ce qu'une même adresse peut occuper. */
public final class Listener implements AutoCloseable {
  public interface Session { void run(Wire wire) throws IOException; }
  private static final int PER_IP = 50, TOTAL = 2000;

  private final ServerSocket server;
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();
  private final ConcurrentHashMap<InetAddress, Integer> byIp = new ConcurrentHashMap<>();

  public Listener(String name, int port, String busy, Session session) throws IOException {
    server = new ServerSocket(port, 200);
    Thread.ofPlatform().name(name).start(() -> {
      while (!server.isClosed()) {
        try {
          var socket = server.accept();
          Thread.ofVirtual().start(() -> serve(socket, busy, session));
        } catch (IOException e) {
          if (!server.isClosed()) LoggerFactory.getLogger(Listener.class).warn("{} : {}", name, e.getMessage());
        }
      }
    });
  }
  private void serve(Socket socket, String busy, Session session) {
    var ip = socket.getInetAddress();
    open.add(socket);
    int mine = byIp.merge(ip, 1, Integer::sum);
    try (var wire = new Wire(socket)) {
      socket.setSoTimeout(60_000);
      socket.setTcpNoDelay(true);
      if (mine > PER_IP || open.size() > TOTAL) wire.say(busy); else session.run(wire);
    } catch (IOException e) {
      // Une connexion coupée n'a rien d'anormal.
      LoggerFactory.getLogger(Listener.class).debug("{} : {}", ip, e.toString());
    } catch (RuntimeException e) {
      LoggerFactory.getLogger(Listener.class).error("Session interrompue", e);
    } finally {
      open.remove(socket);
      byIp.computeIfPresent(ip, (k, n) -> n == 1 ? null : n - 1);
    }
  }
  public int port() { return server.getLocalPort(); }
  @Override public void close() {
    try { server.close(); } catch (IOException e) { /* rien à faire */ }
    for (var s : open) try { s.close(); } catch (IOException e) { /* déjà fermée */ }
  }
}
