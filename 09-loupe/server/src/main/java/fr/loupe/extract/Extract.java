package fr.loupe.extract;

import java.time.LocalDate;
import java.util.List;

/** Contenu lu dans un fichier. title et day sont null s'il ne les donne pas ; note dit ce qu'il faut savoir du résultat. */
public record Extract(Type type, String title, LocalDate day, List<String> pages, String note) {}
