package fr.comptoir.catalog;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

record ProductForm(
    @NotBlank(message = "Le nom est requis.") @Size(max = 120, message = "Le nom est trop long.") String name,
    @NotBlank(message = "La catégorie est requise.") @Size(max = 40, message = "La catégorie est trop longue.") String category,
    @NotNull @Size(max = 1000, message = "La description est trop longue.") String description,
    @Min(value = 1, message = "Le prix doit être supérieur à zéro.") @Max(value = 100_000_00, message = "Le prix est trop élevé.")
        long priceCents,
    boolean active,
    long version) {}
