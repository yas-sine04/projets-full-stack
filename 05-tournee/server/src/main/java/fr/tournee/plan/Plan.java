package fr.tournee.plan;

import fr.tournee.solver.Solution;

/** Une journée enregistrée ; solution est nulle tant que rien n'a été calculé pour ces données. */
public record Plan(long id, long version, PlanContent content, Solution solution) {}
