package fr.guichet.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Mise en forme utilisée par les gabarits, sous le nom « show ». */
@Component("show")
public class Display {
  private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("EEE d MMM yyyy 'à' HH:mm", Locale.FRENCH);

  public String moment(Instant at, ZoneId zone) {
    return MOMENT.format(at.atZone(zone));
  }

  public String day(DayOfWeek day) {
    var name = day.getDisplayName(TextStyle.FULL, Locale.FRENCH);
    return name.substring(0, 1).toUpperCase(Locale.FRENCH) + name.substring(1);
  }

  /** « 18:00 » ; minuit en fin de journée s'écrit « 24:00 ». */
  public String time(int minutes) {
    return "%02d:%02d".formatted(minutes / 60, minutes % 60);
  }

  /** Minutes en heures : « 4 », « 1,5 ». */
  public String hours(int minutes) {
    return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',');
  }
}
