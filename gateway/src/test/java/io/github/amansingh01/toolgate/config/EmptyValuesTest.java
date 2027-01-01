package io.github.amansingh01.toolgate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.amansingh01.toolgate.config.ToolgateProperties.LabelRule;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** A list of public repositories that turns out empty must not mean "every repository is public". */
class EmptyValuesTest {

    private static LabelRule bind(String repos) {
        return new Binder(new MapConfigurationPropertySource(Map.of(
                "rule.upstream", "github", "rule.tool", "get_file_contents", "rule.labels", "PRIVATE",
                "rule.unless[0].argument", "owner", "rule.unless[0].values", "acme",
                "rule.unless[1].argument", "repo", "rule.unless[1].values", repos,
                "rule.unless[2].argument", "path"))).bind("rule", LabelRule.class).get();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", ",", "website,,docs"})
    void anEmptyListOrValueIsRefused(String repos) {
        assertThatThrownBy(() -> bind(repos)).rootCause().hasMessageContaining("repo").hasMessageContaining("empty");
    }

    @Test
    void aCommaSeparatedListWorksAndLeavingValuesOutMeansAnyPlainValue() {
        LabelRule rule = bind("website, docs");
        assertThat(rule.unless().get(1).values()).containsExactlyInAnyOrder("website", "docs");
        assertThat(rule.unless().get(2).values()).isEmpty();
    }
}
