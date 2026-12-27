package fr.sesame;

import java.time.Clock;

public final class Main {
  private Main() {}

  public static void main(String[] args) throws Exception {
    new App(Clock.systemUTC()).run("server", "sesame.yml");
  }
}
