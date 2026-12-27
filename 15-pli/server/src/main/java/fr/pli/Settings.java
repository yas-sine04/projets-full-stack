package fr.pli;

import java.util.Map;

/** Les réglages, lus dans l'environnement. host : le nom public du serveur, celui que désigne le MX. */
public record Settings(int httpPort, int smtpPort, int submissionPort, int submissionsPort, int imapPort, int imapsPort, String host, String databaseUrl, String databaseUser, String databasePassword, String tlsCertificate, String tlsKey, String relay, String relayUser, String relayPassword, String dns, int maxMessage, int hourlyRecipients, int undoSeconds, boolean trustProxy, boolean privateNetwork, String adminEmail, String adminPassword, boolean demo) {

  public static Settings from(Map<String, String> env) {
    return new Settings(number(env, "PORT", 8092), number(env, "SMTP_PORT", 2525), number(env, "SUBMISSION_PORT", 2587), number(env, "SUBMISSIONS_PORT", 2465), number(env, "IMAP_PORT", 2143), number(env, "IMAPS_PORT", 2993), env.getOrDefault("MAIL_HOST", "localhost"),
        need(env, "DATABASE_URL"), env.getOrDefault("DATABASE_USER", "postgres"), env.getOrDefault("DATABASE_PASSWORD", ""), text(env, "TLS_CERT"), text(env, "TLS_KEY"), text(env, "RELAY_HOST"), text(env, "RELAY_USER"), text(env, "RELAY_PASSWORD"), text(env, "DNS_SERVER"),
        number(env, "MAX_MESSAGE_MB", 25) * 1_048_576, number(env, "HOURLY_RECIPIENTS", 200), number(env, "UNDO_SECONDS", 10), flag(env, "TRUST_PROXY"), flag(env, "ALLOW_PRIVATE_NETWORK"), text(env, "ADMIN_EMAIL"), text(env, "ADMIN_PASSWORD"), flag(env, "DEMO_DATA"));
  }
  private static String need(Map<String, String> env, String name) { var v = text(env, name); if (v == null) throw new IllegalArgumentException("Il manque la variable " + name); return v; }
  private static String text(Map<String, String> env, String name) { var v = env.get(name); return v == null || v.isBlank() ? null : v.strip(); }
  private static boolean flag(Map<String, String> env, String name) { return "true".equalsIgnoreCase(env.get(name)); }
  private static int number(Map<String, String> env, String name, int otherwise) {
    var v = text(env, name);
    try { return v == null ? otherwise : Integer.parseInt(v); } catch (NumberFormatException e) { throw new IllegalArgumentException(name + " doit être un nombre"); }
  }
}
