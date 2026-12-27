package fr.loupe.index;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Découpe un texte français en termes : sans accents, sans majuscules, sans mots vides, sans marques de pluriel ni de genre. */
public final class Analyzer {
  /** position compte aussi les mots vides, pour que « chef de projet » ne corresponde pas à « chef projet ». */
  public record Token(String term, String word, int position, int start, int end) {}

  static final int MAX_TERM = 64;
  private static final Set<String> ELISIONS = Set.of("l", "d", "j", "m", "n", "s", "t", "c", "qu", "lorsqu", "puisqu", "jusqu", "quoiqu");
  private static final Set<String> EMPTY = Set.of("a", "au", "aux", "avec", "ce", "ces", "cet", "cette", "dans", "de", "des", "du", "elle", "elles", "en", "est", "et", "eux", "il", "ils", "je", "la", "le", "les", "leur", "leurs", "lui", "ma",
      "mais", "me", "mes", "moi", "mon", "ne", "nos", "notre", "nous", "on", "ou", "par", "pas", "pour", "qu", "que", "qui", "sa", "se", "ses", "si", "son", "sont", "sur", "ta", "te", "tes", "toi", "ton", "tu", "un", "une", "vos", "votre", "vous", "y");
  private static final Map<String, String> IRREGULAR = Map.of("travaux", "travail", "baux", "bail", "vitraux", "vitrail", "coraux", "corail", "emaux", "email", "yeux", "oeil");

  private Analyzer() {}

  public static List<Token> analyze(String text) {
    var tokens = new ArrayList<Token>();
    int position = 0;
    int i = 0;
    while (i < text.length()) {
      int c = text.codePointAt(i);
      if (!Character.isLetterOrDigit(c)) {
        i += Character.charCount(c);
        continue;
      }
      int start = i;
      while (i < text.length() && inside(c = text.codePointAt(i))) i += Character.charCount(c);
      var word = fold(text.substring(start, i));
      // « l'eau » : l'article élidé n'est pas un mot. Sa place non plus, pour que « prix de l'eau » vaille « prix de eau ».
      if (i < text.length() && apostrophe(text.charAt(i)) && ELISIONS.contains(word)) continue;
      if (!word.isEmpty() && word.length() <= MAX_TERM && !EMPTY.contains(word)) tokens.add(new Token(stem(word), text.substring(start, i), position, start, i));
      position++;
    }
    return tokens;
  }

  private static boolean inside(int c) {
    // Certains PDF écrivent « é » en deux signes : e puis accent.
    return Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK;
  }

  private static boolean apostrophe(char c) {
    return c == '\'' || c == '’' || c == 'ʼ';
  }

  static String fold(String word) {
    boolean plain = true;
    for (int i = 0; i < word.length() && plain; i++) {
      char c = word.charAt(i);
      plain = c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }
    if (plain) return word;
    // NFKD défait aussi les ligatures « ﬁ » que laissent certains PDF.
    var split = Normalizer.normalize(word, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
    var result = new StringBuilder(split.length());
    for (int i = 0; i < split.length(); i++) {
      char c = split.charAt(i);
      if (c == 'œ') result.append("oe");
      else if (c == 'æ') result.append("ae");
      else if (Character.getType(c) != Character.NON_SPACING_MARK) result.append(c);
    }
    return result.toString();
  }

  /** Réduction prudente : pluriel, féminin, infinitif et participe. Garde toujours quatre lettres au moins. */
  static String stem(String word) {
    int n = word.length();
    if (n < 4) return word;
    for (int i = 0; i < n; i++) if (Character.isDigit(word.charAt(i))) return word;
    var irregular = IRREGULAR.get(word);
    if (irregular != null) return irregular;
    var s = word;
    if (s.endsWith("aux") && !s.endsWith("eaux") && n > 4) s = s.substring(0, n - 3) + "al";
    else if (s.endsWith("s") || s.endsWith("x")) s = s.substring(0, n - 1);
    if (s.length() > 4 && s.endsWith("r")) s = s.substring(0, s.length() - 1);
    while (s.length() > 4 && s.endsWith("e")) s = s.substring(0, s.length() - 1);
    if (s.length() > 4 && s.charAt(s.length() - 1) == s.charAt(s.length() - 2)) s = s.substring(0, s.length() - 1);
    return s;
  }
}
