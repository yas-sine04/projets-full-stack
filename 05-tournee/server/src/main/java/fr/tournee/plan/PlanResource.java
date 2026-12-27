package fr.tournee.plan;

import fr.tournee.ApiException;
import fr.tournee.account.CurrentAccount;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.mutiny.Multi;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import org.jboss.resteasy.reactive.ResponseStatus;
import org.jboss.resteasy.reactive.RestStreamElementType;

@Path("/api/plans")
class PlanResource {
  record Replacement(long version, @NotNull @Valid PlanContent content) {}

  record Optimisation(@Min(value = 1, message = "Au moins une seconde.") @Max(value = 120, message = "Deux minutes au plus.") int seconds) {}

  private final Plans plans;
  private final Jobs jobs;
  private final CurrentAccount account;

  PlanResource(Plans plans, Jobs jobs, CurrentAccount account) {
    this.plans = plans;
    this.jobs = jobs;
    this.account = account;
  }

  @GET
  public List<Plans.Summary> list() {
    return plans.list(account.require());
  }

  @POST
  @ResponseStatus(201)
  public Plan create(@Valid @NotNull PlanContent content) {
    return plans.create(account.require(), content);
  }

  @GET
  @Path("/{id}")
  public Plan get(long id) {
    return plans.get(account.require(), id);
  }

  @PUT
  @Path("/{id}")
  public Plan replace(long id, @Valid @NotNull Replacement body) {
    var plan = plans.replace(account.require(), id, body.version(), body.content());
    jobs.stop(id); // un calcul en cours porte sur l'ancienne version : inutile de continuer
    return plan;
  }

  @DELETE
  @Path("/{id}")
  public void delete(long id) {
    plans.delete(account.require(), id);
    jobs.stop(id);
  }

  @POST
  @Path("/{id}/optimisation")
  @ResponseStatus(202)
  public void optimise(long id, @Valid @NotNull Optimisation body) {
    var plan = plans.get(account.require(), id);
    if (plan.content().stops().isEmpty() || plan.content().vehicles().isEmpty()) {
      throw new ApiException(409, "NOTHING_TO_DO", "Ajoutez au moins une livraison et un véhicule.");
    }
    jobs.start(account.require(), plan, body.seconds() * 1000L);
  }

  @DELETE
  @Path("/{id}/optimisation")
  public void stop(long id) {
    plans.get(account.require(), id);
    jobs.stop(id);
  }

  /** Avancement en direct. Le flux se termine avec le calcul. */
  @GET
  @Path("/{id}/optimisation")
  @Produces(MediaType.SERVER_SENT_EVENTS)
  @RestStreamElementType(MediaType.APPLICATION_JSON)
  @Blocking
  public Multi<Progress> follow(long id) {
    plans.get(account.require(), id);
    return jobs.follow(id);
  }
}
