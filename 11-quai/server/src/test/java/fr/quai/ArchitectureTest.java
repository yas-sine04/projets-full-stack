package fr.quai;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "fr.quai", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  @ArchTest
  static final ArchRule SEARCH_ONLY_NEEDS_JAVA = classes().that().resideInAPackage("..plan..").should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..plan..");

  @ArchTest
  static final ArchRule READER_ONLY_FEEDS_SEARCH = classes().that().resideInAPackage("..gtfs..").should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..plan..", "..gtfs..");

  @ArchTest
  static final ArchRule SQL_STAYS_IN_STORES = noClasses().that().resideOutsideOfPackages("..store..", "..core..", "..live..").should().dependOnClassesThat().resideInAPackage("java.sql..");
}
