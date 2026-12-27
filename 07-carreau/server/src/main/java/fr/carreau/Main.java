package fr.carreau;

public final class Main {
  private Main() {}

  public static void main(String[] args) {
    var app = App.start(Config.fromEnvironment());
    Runtime.getRuntime().addShutdownHook(new Thread(app::close));
  }
}
