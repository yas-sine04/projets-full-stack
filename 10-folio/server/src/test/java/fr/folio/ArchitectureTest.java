package fr.folio;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "fr.folio", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest static final ArchRule lesReglesNeDependentQueDeJava = classes().that().resideInAnyPackage("fr.folio.books", "fr.folio.bank").should().onlyDependOnClassesThat().resideInAnyPackage("java..", "javax.xml.stream..", "fr.folio.books", "fr.folio.bank");
  @ArchTest static final ArchRule leStockageIgnoreHttp = noClasses().that().resideInAPackage("fr.folio.store").should().dependOnClassesThat().resideInAnyPackage("io.micronaut.http..", "fr.folio.web");
  @ArchTest static final ArchRule pasDeDependanceCirculaire = slices().matching("fr.folio.(*)..").should().beFreeOfCycles();
}
