package fr.enclume;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "fr.enclume", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest static final ArchRule leCoeurGitIgnoreLeReste =
      noClasses().that().resideInAPackage("..git..").and().resideInAPackage("fr.enclume..").should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "fr.enclume.repo..", "fr.enclume.ticket..", "fr.enclume.ci..", "java.sql..");

  @ArchTest static final ArchRule pasDeDependanceCirculaire = slices().matching("fr.enclume.(*)..").should().beFreeOfCycles();
}
