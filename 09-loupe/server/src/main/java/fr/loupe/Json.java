package fr.loupe;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

public final class Json {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private Json() {}

  static String write(Object value) {
    return MAPPER.writeValueAsString(value);
  }

  static <T> T read(String text, Class<T> type) {
    try {
      var value = MAPPER.readValue(text, type);
      if (value != null) return value;
    } catch (JacksonException e) {
      // même réponse que pour un contenu vide
    }
    throw new ApiException(400, "BAD_REQUEST", "Requête illisible.");
  }
}
