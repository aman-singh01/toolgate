package io.github.amansingh01.toolgate.provenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Audit;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Pinning;
import io.github.amansingh01.toolgate.config.ToolgateProperties.PinMode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.KnownArgument;
import io.github.amansingh01.toolgate.config.ToolgateProperties.LabelRule;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Policy;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Secrets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ToolLabelsTest {

    @Test
    void unionsExactAndWildcardRules() {
        ToolLabels labels = labels(
                new LabelRule("web", null, Set.of(DataLabel.UNTRUSTED)),
                new LabelRule("crm", "*", Set.of(DataLabel.PRIVATE)),
                new LabelRule("crm", "send_campaign", Set.of(DataLabel.EXTERNAL)));

        assertThat(labels.labelsFor("web", "fetch", null)).containsExactly(DataLabel.UNTRUSTED);
        assertThat(labels.labelsFor("crm", "send_campaign", null)).containsExactlyInAnyOrder(DataLabel.PRIVATE, DataLabel.EXTERNAL);
        assertThat(labels.labelsFor("crm", "lookup", null)).containsExactly(DataLabel.PRIVATE);
        assertThat(labels.labelsFor("notes", "read_note", null)).isEmpty();
    }

    private static final List<KnownArgument> WEBSITE = List.of(
            new KnownArgument("repo", Set.of("acme/website")), new KnownArgument("path", null));

    private static Set<DataLabel> reading(String arguments) throws Exception {
        return labels(new LabelRule("github", "get_file_contents", Set.of(DataLabel.PRIVATE), WEBSITE))
                .labelsFor("github", "get_file_contents", arguments == null ? null : new ObjectMapper().readTree(arguments));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{'repo':'acme/website','path':'README.md'}",
            "{'repo':'acme/website','path':'docs/guide v2.md'}",
            "{'repo':'acme/website','path':'.github/workflows/ci.yml'}",
            "{'repo':'acme/website'}"})
    void aListedRepositoryIsNotPrivate(String arguments) throws Exception {
        assertThat(reading(arguments.replace('\'', '"'))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{'repo':'acme/payroll','path':'salaries.csv'}",
            "{'repo':'ACME/website','path':'README.md'}",
            "{'repo':'acme/website ','path':'README.md'}",
            "{'repo':'acme/website/../payroll','path':'salaries.csv'}",
            "{'repo':['acme/website'],'path':'README.md'}",
            "{'repo':null,'path':'README.md'}",
            "{'path':'README.md'}",
            "{}",
            "[]",
            // the repository is right, but the path leaves it
            "{'repo':'acme/website','path':'../payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'docs/../../payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'..\\\\payroll\\\\salaries.csv'}",
            "{'repo':'acme/website','path':'%2e%2e/payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'https://github.com/acme/payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'acme/payroll:salaries.csv'}",
            "{'repo':'acme/website','path':'/acme/payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'~/.ssh/id_rsa'}",
            "{'repo':'acme/website','path':'README.md\\n../payroll/salaries.csv'}",
            "{'repo':'acme/website','path':'\uff0e\uff0e/payroll/salaries.csv'}",
            "{'repo':'acme/website','path':['../payroll/salaries.csv']}",
            "{'repo':'acme/website','path':{'repo':'acme/payroll'}}",
            // an argument nobody vouched for might choose another repository
            "{'repo':'acme/website','path':'salaries.csv','repository':'acme/payroll'}",
            "{'repo':'acme/website','path':'salaries.csv','Repo':'acme/payroll'}"})
    void anythingElseStaysPrivate(String arguments) throws Exception {
        assertThat(reading(arguments.replace('\'', '"'))).containsExactly(DataLabel.PRIVATE);
    }

    @Test
    void aCallWithoutArgumentsStaysPrivate() throws Exception {
        assertThat(reading(null)).containsExactly(DataLabel.PRIVATE);
    }

    @Test
    void anExceptionOnlyLiftsItsOwnRule() throws Exception {
        ToolLabels labels = labels(
                new LabelRule("github", "get_file_contents", Set.of(DataLabel.PRIVATE), WEBSITE),
                new LabelRule("github", "*", Set.of(DataLabel.UNTRUSTED)));
        var arguments = new ObjectMapper().readTree("{\"repo\":\"acme/website\",\"path\":\"README.md\"}");
        assertThat(labels.labelsFor("github", "get_file_contents", arguments)).containsExactly(DataLabel.UNTRUSTED);
    }

    @Test
    void anExceptionThatWouldAlwaysApplyIsRefusedAtStartup() {
        assertThatThrownBy(() -> new LabelRule("github", "get_file_contents", Set.of(DataLabel.PRIVATE),
                List.of(new KnownArgument("repo", null)))).hasMessageContaining("at least one argument with values");
    }

    private static ToolLabels labels(LabelRule... rules) {
        Policy policy = new Policy(PolicyMode.STRICT, null, null, List.of(rules));
        ToolgateProperties properties = new ToolgateProperties(Map.of(), new Pinning(PinMode.TRUST_ON_FIRST_USE), new Audit(true, 4096, null, 0, 0, null, null),
                null,
                new Secrets("bWFzdGVy", null), policy, null, null);
        return new ToolLabels(properties);
    }
}
