package fr.comptoir;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("comptoir")
public record ComptoirProperties(
    @NotNull Duration paymentWindow,
    @NotNull Duration expiryCheck,
    @NotNull @Size(min = 16, message = "doit contenir au moins 16 caractères") String webhookSecret,
    boolean paymentSimulator,
    String adminEmail,
    String adminPassword,
    boolean demoData) {}
