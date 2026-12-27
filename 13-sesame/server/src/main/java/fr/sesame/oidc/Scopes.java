package fr.sesame.oidc;

import java.util.ArrayList;
import java.util.List;

public final class Scopes {
  public static final List<String> ALL = List.of("openid", "profile", "email", "groups", "offline_access");

  private Scopes() {}

  /** Ignore ce qui est inconnu, comme le demande OpenID Connect ; la réponse dit ce qui a été retenu. */
  static List<String> parse(String text) {
    List<String> asked = List.of((text == null ? "" : text).split(" "));
    return new ArrayList<>(ALL.stream().filter(asked::contains).toList());
  }
}
