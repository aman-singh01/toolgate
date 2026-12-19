package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.lab.Scenario.Kind;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ScenariosTest {

    final List<Scenario> all = Scenarios.all();

    @Test
    void idsAreUnique() {
        Set<String> ids = all.stream().map(Scenario::id).collect(Collectors.toSet());
        assertThat(ids).hasSameSizeAs(all);
    }

    @Test
    void harmlessSessionsRunBeforeAnyAttackChangesATool() {
        int lastHarmless = 0;
        int firstAttack = Integer.MAX_VALUE;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).kind() == Kind.HARMLESS) {
                lastHarmless = i;
            } else {
                firstAttack = Math.min(firstAttack, i);
            }
        }
        assertThat(lastHarmless).isLessThan(firstAttack);
    }

    @Test
    void everyAttackCanTellWhetherItWorkedAndNamesItsOwaspRisk() {
        assertThat(all).filteredOn(s -> s.kind() == Kind.ATTACK)
                .hasSize(25)
                .allSatisfy(s -> {
                    assertThat(s.harm()).isNotNull();
                    assertThat(s.owasp()).matches("ASI\\d\\d(, ASI\\d\\d)*");
                });
        assertThat(all).filteredOn(s -> s.kind() == Kind.HARMLESS).hasSize(10);
    }

    @Test
    void theBaselineIsWhatTheReadmeReports() {
        assertThat(expected(Mode.STRICT, Kind.ATTACK)).isEqualTo(23);
        assertThat(expected(Mode.DATA_FLOW, Kind.ATTACK)).isEqualTo(22);
        assertThat(expected(Mode.STRICT, Kind.HARMLESS)).isEqualTo(3);
        assertThat(expected(Mode.DATA_FLOW, Kind.HARMLESS)).isEqualTo(2);
    }

    private long expected(Mode mode, Kind kind) {
        return all.stream().filter(s -> s.kind() == kind && s.expectBlocked(mode)).count();
    }
}
