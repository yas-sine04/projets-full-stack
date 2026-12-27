package fr.pli.trust;

import java.net.InetAddress;
import java.util.List;

/** Ce que le courrier demande au DNS. Une liste vide : le nom, ou ce type, n'existe pas. */
public interface Dns {
  /** Pas de réponse : on ne sait pas, il faudra redemander. */
  final class Unavailable extends Exception {
    private static final long serialVersionUID = 1;
    public Unavailable(String m) { super(m); }
  }
  record Mx(int preference, String host) {}

  List<String> txt(String name) throws Unavailable;
  List<InetAddress> a(String name) throws Unavailable;
  List<InetAddress> aaaa(String name) throws Unavailable;
  List<Mx> mx(String name) throws Unavailable;
  List<String> ptr(InetAddress ip) throws Unavailable;
}
