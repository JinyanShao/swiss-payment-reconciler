package ch.jinyanshao.reconciler.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

class HexagonalArchitectureTest {

    private static final String BASE_PACKAGE = "ch.jinyanshao.reconciler";
    private static JavaClasses importedClasses;

    @BeforeAll
    static void importProductionClasses() {
        importedClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(BASE_PACKAGE);
    }

    @Test
    @DisplayName("Domain layer must stay completely independent of Spring, JPA, Jackson, and adapters")
    void domainShouldBeFrameworkFree() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "jakarta.servlet..",
                        "com.fasterxml.jackson..",
                        "tools.jackson..",
                        "net.codecrete.qrbill..",
                        "com.prowidesoftware..",
                        "..application..",
                        "..adapter.."
                );
        rule.check(importedClasses);
    }

    @Test
    @DisplayName("Application layer must not depend on adapter implementations")
    void applicationShouldNotDependOnAdapters() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..application..")
                .should().dependOnClassesThat().resideInAPackage("..adapter..")
                .allowEmptyShould(true);
        rule.check(importedClasses);
    }

    @Test
    @DisplayName("Web adapters must not bypass application layer to access persistence adapters directly")
    void webAdaptersShouldNotAccessPersistenceAdapters() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..adapter.in..")
                .should().dependOnClassesThat().resideInAPackage("..adapter.out..")
                .allowEmptyShould(true);
        rule.check(importedClasses);
    }

    @Test
    @DisplayName("Domain and persistence layers must never use float or double for monetary values")
    void noFloatingPointFieldsInDomainOrPersistence() {
        ArchRule rule = fields()
                .that().areDeclaredInClassesThat().resideInAnyPackage("..domain..", "..adapter.out.persistence..")
                .should(new ArchCondition<>("not be float or double") {
                    @Override
                    public void check(JavaField field, ConditionEvents events) {
                        String rawType = field.getRawType().getName();
                        if ("double".equals(rawType)
                                || "float".equals(rawType)
                                || Double.class.getName().equals(rawType)
                                || Float.class.getName().equals(rawType)) {
                            events.add(SimpleConditionEvent.violated(
                                    field,
                                    "Floating-point field '%s' in %s is forbidden in financial domain/persistence"
                                            .formatted(field.getName(), field.getOwner().getName())));
                        }
                    }
                })
                .allowEmptyShould(true);
        rule.check(importedClasses);
    }

    @Test
    @DisplayName("Top-level architectural packages must have no cyclic dependencies")
    void topLevelPackagesMustBeFreeOfCycles() {
        slices().matching(BASE_PACKAGE + ".(*)..")
                .should().beFreeOfCycles()
                .check(importedClasses);
    }
}
