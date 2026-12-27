package fr.comptoir.web;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/** Page de résultats, indépendante du format interne de Spring Data. */
public record PageOf<T>(List<T> items, int page, int pages, long total) {
  public static <E, T> PageOf<T> of(Page<E> page, Function<E, T> map) {
    return new PageOf<>(page.map(map).getContent(), page.getNumber(), page.getTotalPages(), page.getTotalElements());
  }
}
