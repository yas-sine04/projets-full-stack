package fr.folio.books;

/** Codes de lettrage : A, B… Z, AA, AB… */
public final class Letters {
  private Letters() {}

  public static String after(String last) {
    if (last == null) return "A";
    var letters = new StringBuilder(last);
    for (int i = letters.length() - 1; i >= 0; i--) {
      if (letters.charAt(i) != 'Z') {
        letters.setCharAt(i, (char) (letters.charAt(i) + 1));
        return letters.toString();
      }
      letters.setCharAt(i, 'A');
    }
    return "A" + letters;
  }
}
