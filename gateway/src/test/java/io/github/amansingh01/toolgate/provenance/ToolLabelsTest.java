package io.github.amansingh01.toolgate.provenance;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Admin;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Audit;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Pinning;
import io.github.amansingh01.toolgate.config.ToolgateProperties.PinMode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.LabelRule;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Policy;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Secrets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ToolLabelsTest {

    @Test
    void unionsExactAndWildcardRules() {
        ToolLabels labels = labels(
                new LabelRule("web", null, Set.of(DataLabel.UNTRUSTED)),
                new LabelRule("crm", "*", Set.of(DataLabel.PRIVATE)),
                new LabelRule("crm", "send_campaign", Set.of(DataLabel.EXTERNAL)));

        assertThat(labels.labelsFor("web", "fetch")).containsExactly(DataLabel.UNTRUSTED);
        assertThat(labels.labelsFor("crm", "send_campaign")).containsExactlyInAnyOrder(DataLabel.PRIVATE, DataLabel.EXTERNAL);
        assertThat(labels.labelsFor("crm", "lookup")).containsExactly(DataLabel.PRIVATE);
        assertThat(labels.labelsFor("notes", "read_note")).isEmpty();
    }

    private static ToolLabels labels(LabelRule... rules) {
        Policy policy = new Policy(PolicyMode.STRICT, null, null, List.of(rules));
        ToolgateProperties properties = new ToolgateProperties(Map.of(), new Pinning(PinMode.TRUST_ON_FIRST_USE), new Audit(true, 4096, null, 0, 0, null, null),
                new Admin("k", null, null),
                new Secrets("bWFzdGVy", null), policy, null);
        return new ToolLabels(properties);
    }
}
