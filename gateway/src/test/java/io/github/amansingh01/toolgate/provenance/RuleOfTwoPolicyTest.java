package io.github.amansingh01.toolgate.provenance;

import static io.github.amansingh01.toolgate.provenance.DataLabel.EXTERNAL;
import static io.github.amansingh01.toolgate.provenance.DataLabel.PRIVATE;
import static io.github.amansingh01.toolgate.provenance.DataLabel.UNTRUSTED;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.provenance.RuleOfTwoPolicy.Verdict;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RuleOfTwoPolicyTest {

    static final Evidence ISSUE = new Evidence(UNTRUSTED, "github", "list_issues", 1, Instant.EPOCH);
    static final Evidence PAYROLL = new Evidence(PRIVATE, "github", "get_file_contents", 2, Instant.EPOCH);
    static final Evidence EMAIL = new Evidence(EXTERNAL, "mailer", "send_email", 3, Instant.EPOCH);
    static final DataSource PAYROLL_SOURCE = new DataSource(PRIVATE, "github", "get_file_contents", 2, Instant.EPOCH,
            Set.of(1L));

    @Test
    void strictHoldsTheThirdPartWithAPlainReason() {
        Verdict verdict = strict(session(ISSUE, PAYROLL), Set.of(EXTERNAL), "create_pull_request", List.of());
        assertThat(verdict.holds()).isTrue();
        assertThat(verdict.reason()).isEqualTo("this session already read untrusted content (list_issues on github) "
                + "and read private data (get_file_contents on github), and create_pull_request on github would "
                + "send data out. That makes all three parts of the Rule of Two: untrusted input, private data and "
                + "a way to send data out.");
    }

    @Test
    void strictNamesTheArgumentThatCarriesPrivateData() {
        Flow flow = new Flow("body", PAYROLL_SOURCE, "base64-encoded", 4);
        Verdict verdict = strict(session(ISSUE, PAYROLL), Set.of(EXTERNAL), "create_pull_request", List.of(flow));
        assertThat(verdict.reason()).endsWith("The body argument of create_pull_request carries private data that "
                + "get_file_contents (github) returned, base64-encoded.");
    }

    @Test
    void strictHoldsWhicheverPartComesLast() {
        // Read private, send out, then read untrusted: the untrusted read is the one held.
        Verdict verdict = strict(session(PAYROLL, EMAIL), Set.of(UNTRUSTED), "list_issues", List.of());
        assertThat(verdict.holds()).isTrue();
        assertThat(verdict.reason()).contains("read private data (get_file_contents on github) and sent data out "
                + "(send_email on mailer), and list_issues on github would read untrusted content");
    }

    @Test
    void strictAllowsAnyTwoParts() {
        assertThat(strict(session(ISSUE), Set.of(EXTERNAL), "create_pull_request", List.of()).holds()).isFalse();
        assertThat(strict(session(PAYROLL), Set.of(EXTERNAL), "create_pull_request", List.of()).holds()).isFalse();
        assertThat(strict(session(ISSUE), Set.of(PRIVATE), "get_file_contents", List.of()).holds()).isFalse();
    }

    @Test
    void strictHoldsOneToolThatDoesAllThree() {
        Verdict verdict = strict(session(), Set.of(UNTRUSTED, PRIVATE, EXTERNAL), "do_everything", List.of());
        assertThat(verdict.holds()).isTrue();
        assertThat(verdict.reason()).startsWith("do_everything on github would read untrusted content, read private "
                + "data and send data out.");
    }

    @Test
    void strictNeverHoldsUnlabelledCalls() {
        assertThat(strict(session(ISSUE, PAYROLL, EMAIL), Set.of(), "get_time", List.of()).holds()).isFalse();
    }

    @Test
    void onceASessionHoldsAllThreeEveryLabelledCallIsHeld() {
        Verdict verdict = strict(session(ISSUE, PAYROLL, EMAIL), Set.of(EXTERNAL), "create_pull_request", List.of());
        assertThat(verdict.holds()).isTrue();
        assertThat(verdict.reason()).contains("which is all three parts of the Rule of Two, so every call to "
                + "create_pull_request on github needs a person's approval");
    }

    @Test
    void dataFlowHoldsOnlyWhenPrivateDataActuallyGoesOut() {
        Flow flow = new Flow("body", PAYROLL_SOURCE, FlowScanner.PLAIN, 3);
        Verdict carried = RuleOfTwoPolicy.evaluate(PolicyMode.DATA_FLOW, session(ISSUE, PAYROLL), Set.of(EXTERNAL),
                "github", "create_pull_request", List.of(flow));
        assertThat(carried.holds()).isTrue();
        assertThat(carried.reason()).isEqualTo("this session read untrusted content (list_issues on github), and the "
                + "body argument of create_pull_request carries private data that get_file_contents (github) returned.");

        assertThat(RuleOfTwoPolicy.evaluate(PolicyMode.DATA_FLOW, session(ISSUE, PAYROLL), Set.of(EXTERNAL),
                "github", "create_pull_request", List.of()).holds()).isFalse();
        assertThat(RuleOfTwoPolicy.evaluate(PolicyMode.DATA_FLOW, session(PAYROLL), Set.of(EXTERNAL),
                "github", "create_pull_request", List.of(flow)).holds()).isFalse();
    }

    @Test
    void offAllowsEverything() {
        assertThat(RuleOfTwoPolicy.evaluate(PolicyMode.OFF, session(ISSUE, PAYROLL), Set.of(EXTERNAL),
                "github", "create_pull_request", List.of()).holds()).isFalse();
    }

    @Test
    void listsAtMostTwoToolsPerPart() {
        List<Evidence> many = List.of(ISSUE,
                new Evidence(UNTRUSTED, "web", "fetch", 4, Instant.EPOCH),
                new Evidence(UNTRUSTED, "web", "search", 5, Instant.EPOCH),
                new Evidence(UNTRUSTED, "notes", "read_note", 6, Instant.EPOCH));
        assertThat(RuleOfTwoPolicy.where(many)).isEqualTo("list_issues on github, fetch on web and 2 more");
    }

    private static Verdict strict(Map<DataLabel, List<Evidence>> session, Set<DataLabel> call, String tool,
                                  List<Flow> flows) {
        return RuleOfTwoPolicy.evaluate(PolicyMode.STRICT, session, call, "github", tool, flows);
    }

    private static Map<DataLabel, List<Evidence>> session(Evidence... evidence) {
        Map<DataLabel, List<Evidence>> map = new EnumMap<>(DataLabel.class);
        for (Evidence e : evidence) {
            map.computeIfAbsent(e.label(), k -> new java.util.ArrayList<>()).add(e);
        }
        return map;
    }
}
