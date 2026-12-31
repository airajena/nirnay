package io.github.airajena.nirnay.sim;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    private static final JavaClasses SIMULATION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.github.airajena.nirnay.sim");

    private static final DescribedPredicate<JavaClass> RULES = DescribedPredicate.describe(
            "rules of the core",
            type -> type.getPackageName().equals("io.github.airajena.nirnay.core")
                    && !type.isEquivalentTo(Money.class)
                    && !type.isEquivalentTo(Account.class));

    /** Shared code can be wrong in the same way on both sides (docs/08 §2). */
    @Test
    void theCheckerUsesNoRuleOfTheCore() {
        noClasses()
                .that()
                .haveSimpleName("Checker")
                .should()
                .dependOnClassesThat(RULES)
                .orShould()
                .dependOnClassesThat()
                .belongToAnyOf(Nirnay.class, Judgement.class)
                .check(SIMULATION);
    }

    @Test
    void onlyTheSchedulerKnowsTheTime() {
        noClasses().should().callMethod(Instant.class, "now").check(SIMULATION);
    }
}
