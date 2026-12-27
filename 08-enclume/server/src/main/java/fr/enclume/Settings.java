package fr.enclume;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("enclume")
public record Settings(Path dataDir, int attemptsPerMinute, int bcryptCost, int maxPushMegabytes, String runnerToken, int leaseSeconds, boolean demoData) {}
