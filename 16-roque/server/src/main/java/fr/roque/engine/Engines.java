package fr.roque.engine;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Un nombre fixe de moteurs : réfléchir occupe un cœur entier, il ne faut pas en lancer plus que la machine n'en a. */
public final class Engines {
  private final BlockingQueue<Search> free;
  public Engines(int count, int bits) { free = new ArrayBlockingQueue<>(count); for (int i = 0; i < count; i++) free.add(new Search(bits)); }

  /** null si aucun moteur ne s'est libéré à temps. */
  public <T> T use(long millis, Function<Search, T> work) {
    Search s;
    try { s = free.poll(millis, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
    if (s == null) return null;
    try { return work.apply(s); } finally { free.add(s); }
  }
}
