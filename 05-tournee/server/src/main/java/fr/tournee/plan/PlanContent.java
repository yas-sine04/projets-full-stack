package fr.tournee.plan;

import com.fasterxml.jackson.annotation.JsonIgnore;
import fr.tournee.solver.Problem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

/** Une journée telle que saisie. Les heures sont en minutes depuis minuit. */
public record PlanContent(
    @NotBlank(message = "Donnez un nom à la journée.") @Size(max = 80, message = "Le nom est trop long.") String name,
    @NotNull(message = "Indiquez une date.") LocalDate date,
    @Min(value = 5, message = "La vitesse doit être d'au moins 5 km/h.") @Max(value = 130, message = "La vitesse ne peut pas dépasser 130 km/h.") int speedKmh,
    @NotNull @Valid Place depot,
    @NotNull @Size(max = 8, message = "Huit véhicules au plus.") List<@NotNull @Valid Vehicle> vehicles,
    @NotNull @Size(max = 300, message = "300 livraisons au plus.") List<@NotNull @Valid Stop> stops) {

  public record Place(
      @DecimalMin(value = "-85", message = "Latitude invalide.") @DecimalMax(value = "85", message = "Latitude invalide.") double lat,
      @DecimalMin(value = "-180", message = "Longitude invalide.") @DecimalMax(value = "180", message = "Longitude invalide.") double lon) {}

  public record Vehicle(
      @NotBlank(message = "Donnez un nom à chaque véhicule.") @Size(max = 40, message = "Le nom du véhicule est trop long.") String name,
      @Min(value = 1, message = "La capacité doit être positive.") @Max(value = 100_000, message = "Capacité trop grande.") int capacity,
      @Min(0) @Max(1439) int start,
      @Min(0) @Max(1439) int end) {
    @JsonIgnore
    @AssertTrue(message = "La fin de service doit suivre le début.")
    public boolean isShiftValid() {
      return start < end;
    }
  }

  public record Stop(
      @NotBlank(message = "Donnez un nom à chaque livraison.") @Size(max = 80, message = "Le nom de la livraison est trop long.") String name,
      @NotNull @Valid Place at,
      @Min(value = 0, message = "La quantité ne peut pas être négative.") @Max(value = 100_000, message = "Quantité trop grande.") int demand,
      @Min(value = 0, message = "La durée ne peut pas être négative.") @Max(value = 480, message = "Durée trop longue.") int service,
      @Min(0) @Max(1439) int open,
      @Min(0) @Max(1439) int close) {
    @JsonIgnore
    @AssertTrue(message = "La fermeture doit suivre l'ouverture.")
    public boolean isWindowValid() {
      return open <= close;
    }
  }

  /** Données utiles au calcul. Deux contenus de même problème (nom changé, par exemple) ont la même solution. */
  Problem toProblem() {
    return new Problem(point(depot), speedKmh,
        vehicles.stream().map(v -> new Problem.Vehicle(v.capacity(), v.start(), v.end())).toList(),
        stops.stream().map(s -> new Problem.Stop(point(s.at()), s.demand(), s.service(), s.open(), s.close())).toList());
  }

  private static Problem.Point point(Place p) {
    return new Problem.Point(p.lat(), p.lon());
  }
}
