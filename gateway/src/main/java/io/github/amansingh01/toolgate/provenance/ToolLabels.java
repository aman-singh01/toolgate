package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.LabelRule;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Which labels each tool carries, from {@code toolgate.policy.labels}. A rule with tool {@code *}
 * applies to every tool on its upstream; labels from matching rules add up. A tool no rule
 * mentions is neutral. A rule with {@code unless} skips the calls described there.
 */
@Component
public class ToolLabels {

    private final java.util.List<LabelRule> rules;

    public ToolLabels(ToolgateProperties properties) {
        this.rules = properties.policy().labels();
    }

    public Set<DataLabel> labelsFor(String upstream, String tool, JsonNode arguments) {
        EnumSet<DataLabel> labels = EnumSet.noneOf(DataLabel.class);
        for (LabelRule rule : rules) {
            if (rule.upstream().equals(upstream) && ("*".equals(rule.tool()) || rule.tool().equals(tool))
                    && !LabelException.covers(rule.unless(), arguments)) {
                labels.addAll(rule.labels());
            }
        }
        return labels;
    }
}
