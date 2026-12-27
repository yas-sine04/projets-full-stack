package fr.pouls.query;

/** La requête est fautive ou trop lourde ; le message est fait pour la personne qui l'a écrite. */
public class QueryException extends RuntimeException {
  public QueryException(String message) { super(message, null, false, false); }
}
