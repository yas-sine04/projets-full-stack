package fr.loupe;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "fr.loupe", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest static final ArchRule leMoteurNeDependQueDeJava = classes().that().resideInAPackage("fr.loupe.index").should().onlyDependOnClassesThat().resideInAnyPackage("java..", "fr.loupe.index");
  @ArchTest static final ArchRule pasDeDependanceCirculaire = slices().matching("fr.loupe.(*)..").should().beFreeOfCycles();
}
