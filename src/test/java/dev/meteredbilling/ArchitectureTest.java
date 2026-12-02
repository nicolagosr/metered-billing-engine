package dev.meteredbilling;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Package boundaries, checked on the compiled classes. */
class ArchitectureTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("dev.meteredbilling");

    @Test
    @DisplayName("feature packages do not depend on each other in a cycle")
    void noCycles() {
        slices().matching("dev.meteredbilling.(*)..").should().beFreeOfCycles().check(CLASSES);
    }

    @Test
    @DisplayName("Money depends on nothing but the JDK")
    void moneyIsPure() {
        classes().that().resideInAPackage("..shared.money..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("..shared.money..", "java..")
                .check(CLASSES);
    }

    @Test
    @DisplayName("the shared kernel does not know about any feature")
    void sharedKernel() {
        noClasses().that().resideInAPackage("dev.meteredbilling.shared..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..readings..", "..consumption..", "..tariffs..", "..billing..", "..payments..",
                        "..ledger..", "..outbox..", "..accounts..", "..web..")
                .check(CLASSES);
    }

    @Test
    @DisplayName("the ledger and the outbox are infrastructure: they never call back into billing or payments")
    void infrastructureDoesNotDependOnCallers() {
        noClasses().that().resideInAnyPackage("..ledger..", "..outbox..")
                .should().dependOnClassesThat().resideInAnyPackage("..billing..", "..payments..")
                .check(CLASSES);
    }

    @Test
    @DisplayName("no ORM: persistence is JdbcTemplate and SQL")
    void noOrm() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("jakarta.persistence..", "org.hibernate.annotations..")
                .check(CLASSES);
    }

    @Test
    @DisplayName("JDBC implementations are package-private: a module is entered through its interface")
    void jdbcImplementationsAreHidden() {
        classes().that().haveSimpleNameStartingWith("Jdbc").should().notBePublic().check(CLASSES);
    }

    @Test
    @DisplayName("no floating point anywhere in production code: no double or float fields, parameters, "
            + "return values or conversions")
    void noFloatingPoint() {
        classes().should(notUseFloatingPoint()).check(CLASSES);
    }

    private static ArchCondition<JavaClass> notUseFloatingPoint() {
        return new ArchCondition<>("not use double or float") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaField field : javaClass.getFields()) {
                    if (isFloating(field.getRawType())) {
                        events.add(SimpleConditionEvent.violated(field, field.getFullName() + " is floating point"));
                    }
                }
                for (JavaCodeUnit code : javaClass.getCodeUnits()) {
                    boolean floating = isFloating(code.getRawReturnType())
                            || code.getRawParameterTypes().stream().anyMatch(ArchitectureTest::isFloating);
                    if (floating) {
                        events.add(SimpleConditionEvent.violated(code, code.getFullName() + " takes or returns floating point"));
                    }
                }
                for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                    String name = call.getTarget().getName();
                    if (name.equals("doubleValue") || name.equals("floatValue")) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                }
            }
        };
    }

    private static boolean isFloating(JavaClass type) {
        return Set.of("double", "float", "java.lang.Double", "java.lang.Float").contains(type.getName());
    }
}
