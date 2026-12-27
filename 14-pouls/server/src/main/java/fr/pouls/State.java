package fr.pouls;

import java.util.List;
import java.util.Map;

/** Tout ce qui n'est pas une mesure : réglages, tableaux, alertes en cours. Tient dans un fichier, réécrit à chaque changement. */
public record State(String cookieKey, List<Target> targets, List<Rule> rules, List<Hook> hooks, List<Dashboard> dashboards, List<Token> tokens,
    List<Alert> alerts, List<Incident> incidents, List<Notice> notices) {

  /** Une adresse relevée régulièrement. bearer : jeton à présenter, facultatif. */
  public record Target(String id, String job, String url, int seconds, Map<String, String> labels, String bearer) {}
  public enum Severity { CRITICAL, WARNING, INFO }
  /** message peut contenir {etiquette} et {value}. mutedUntil : 0 si l'alerte n'est pas en sourdine. */
  public record Rule(String id, String name, String query, int seconds, Severity severity, String message, long mutedUntil) {}
  public record Hook(String id, String name, String url, String secret) {}
  public enum Look { LINES, STACK, STAT, BARS }
  public record Query(String expr, String legend) {}
  /** width : de 1 à 3 colonnes. limit : trait d'alerte sur le graphique, facultatif. */
  public record Panel(String id, String title, Look look, List<Query> queries, String unit, int width, Double limit) {}
  /** Une liste de choix en haut du tableau, remplie avec les valeurs d'une étiquette et utilisable avec $nom. */
  public record Variable(String name, String label, String metric) {}
  public record Dashboard(String id, String name, int version, List<Variable> variables, List<Panel> panels) {}
  /** Seule l'empreinte du jeton est gardée. */
  public record Token(String id, String name, boolean write, String hash, long createdAt) {}
  /** Une série qui remplit la condition d'une règle. firing : depuis assez longtemps pour prévenir. */
  public record Alert(String rule, Map<String, String> labels, long since, boolean firing, double value) {}
  /** Une alerte déclenchée, en cours si end vaut 0. */
  public record Incident(String id, String rule, String name, Severity severity, String message, Map<String, String> labels, long start, long end, double value) {}
  public record Notice(String id, String hook, String body, int attempts, long nextAt) {}

  static State empty(String cookieKey) { return new State(cookieKey, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()); }

  public State withTargets(List<Target> v) { return new State(cookieKey, v, rules, hooks, dashboards, tokens, alerts, incidents, notices); }
  public State withRules(List<Rule> v) { return new State(cookieKey, targets, v, hooks, dashboards, tokens, alerts, incidents, notices); }
  public State withHooks(List<Hook> v) { return new State(cookieKey, targets, rules, v, dashboards, tokens, alerts, incidents, notices); }
  public State withDashboards(List<Dashboard> v) { return new State(cookieKey, targets, rules, hooks, v, tokens, alerts, incidents, notices); }
  public State withTokens(List<Token> v) { return new State(cookieKey, targets, rules, hooks, dashboards, v, alerts, incidents, notices); }
  public State withAlerts(List<Alert> a, List<Incident> i, List<Notice> n) { return new State(cookieKey, targets, rules, hooks, dashboards, tokens, a, i, n); }
}
