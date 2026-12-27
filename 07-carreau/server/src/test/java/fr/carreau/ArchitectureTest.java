package fr.carreau;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "fr.carreau", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest
  static final ArchRule leMoteurNeDependDeRien = classes().that().resideInAPackage("..engine..").should().onlyDependOnClassesThat().resideInAnyPackage("java..", "fr.carreau.engine..");

  @ArchTest
  static final ArchRule lesClasseursIgnorentLeWeb = noClasses().that().resideInAnyPackage("..book..", "..account..").should().dependOnClassesThat().resideInAnyPackage("io.javalin..", "org.eclipse.jetty..", "tools.jackson..");
}
