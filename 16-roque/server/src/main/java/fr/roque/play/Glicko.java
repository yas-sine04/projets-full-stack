package fr.roque.play;

/** Classement Glicko-2 (Mark Glickman) : une force, l'incertitude sur cette force, et sa régularité. Chaque partie compte aussitôt. */
public record Glicko(double rating, double deviation, double volatility) {
  public static final Glicko NEW = new Glicko(1500, 350, 0.06);
  private static final double SCALE = 173.7178, TAU = 0.5;
  /** score : 1 gagné, 0,5 nul, 0 perdu. */
  public record Result(Glicko against, double score) {}

  public boolean uncertain() { return deviation > 110; }

  /** Sans jouer, on redevient incertain : de 60 à 350 en un an environ. */
  public Glicko after(double days) {
    double phi = deviation / SCALE;
    return new Glicko(rating, Math.min(350, SCALE * Math.sqrt(phi * phi + 0.0108 * Math.max(0, days))), volatility);
  }

  public Glicko play(Result... results) {
    double mu = (rating - 1500) / SCALE, phi = deviation / SCALE, inverse = 0, sum = 0;
    for (var r : results) {
      double other = r.against.deviation / SCALE, g = 1 / Math.sqrt(1 + 3 * other * other / (Math.PI * Math.PI)), e = 1 / (1 + Math.exp(-g * (mu - (r.against.rating - 1500) / SCALE)));
      inverse += g * g * e * (1 - e);
      sum += g * (r.score - e);
    }
    double v = 1 / inverse, delta = v * sum, a = Math.log(volatility * volatility);
    // La nouvelle volatilité est le zéro de f, cherché par la méthode de l'Illinois.
    double low = a, high;
    if (delta * delta > phi * phi + v) high = Math.log(delta * delta - phi * phi - v);
    else { int k = 1; while (f(a - k * TAU, delta, phi, v, a) < 0) k++; high = a - k * TAU; }
    double fl = f(low, delta, phi, v, a), fh = f(high, delta, phi, v, a);
    while (Math.abs(high - low) > 1e-6) {
      double c = low + (low - high) * fl / (fh - fl), fc = f(c, delta, phi, v, a);
      if (fc * fh <= 0) { low = high; fl = fh; } else fl /= 2;
      high = c; fh = fc;
    }
    double sigma = Math.exp(low / 2), star = Math.sqrt(phi * phi + sigma * sigma), after = 1 / Math.sqrt(1 / (star * star) + 1 / v);
    return new Glicko(Math.max(100, 1500 + SCALE * (mu + after * after * sum)), Math.clamp(SCALE * after, 45, 350), sigma);
  }
  private static double f(double x, double delta, double phi, double v, double a) {
    double e = Math.exp(x), d = phi * phi + v + e;
    return e * (delta * delta - d) / (2 * d * d) - (x - a) / (TAU * TAU);
  }
}
