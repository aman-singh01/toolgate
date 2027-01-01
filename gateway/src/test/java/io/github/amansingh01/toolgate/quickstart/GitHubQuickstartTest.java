package io.github.amansingh01.toolgate.quickstart;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.provenance.DataLabel;
import io.github.amansingh01.toolgate.provenance.ToolLabels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;
import org.yaml.snakeyaml.Yaml;

/** Reads the settings people copy from quickstart/github/compose.yml and checks what they label. */
class GitHubQuickstartTest {

    private static final Path COMPOSE = Path.of("..", "quickstart", "github", "compose.yml");

    private static ToolgateProperties settings(String publicRepos) throws Exception {
        Map<String, Map<String, Map<String, String>>> compose = new Yaml().load(Files.readString(COMPOSE));
        // $$ is how Compose writes a single $.
        String yaml = compose.get("configs").get("toolgate").get("content").replace("$$", "$");
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("env", Map.of(
                "GITHUB_MCP_URL", "https://example.com/mcp/", "GITHUB_TOKEN", "t", "GITHUB_OWNER", "acme",
                "GITHUB_PUBLIC_REPOS", publicRepos, "TOOLGATE_RULE_OF_TWO", "STRICT")));
        new YamlPropertySourceLoader().load("quickstart", new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)))
                .forEach(environment.getPropertySources()::addLast);
        return Binder.get(environment).bind("toolgate", Bindable.of(ToolgateProperties.class)).get();
    }

    private static Set<DataLabel> labels(String publicRepos, String tool, String arguments) throws Exception {
        return new ToolLabels(settings(publicRepos)).labelsFor("github", tool,
                new ObjectMapper().readTree(arguments.replace('\'', '"')));
    }

    @Test
    void everyToolItServesHasALabel() throws Exception {
        ToolgateProperties settings = settings("website,docs");
        List<String> served = List.of(settings.upstreams().get("github").headers().get("X-MCP-Tools").split(","));
        ToolLabels labels = new ToolLabels(settings);
        assertThat(served).hasSize(10).allSatisfy(tool -> assertThat(
                labels.labelsFor("github", tool, new ObjectMapper().readTree("{}"))).isNotEmpty());
        assertThat(settings.policy().labels()).allSatisfy(rule -> assertThat(served).contains(rule.tool()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            // Your public repository: files are neither, issues are a stranger's text.
            "get_file_contents | {'owner':'acme','repo':'website','path':'README.md'} |",
            "get_file_contents | {'owner':'acme','repo':'docs','path':'guide/a.md'} |",
            "list_issues | {'owner':'acme','repo':'website','state':'OPEN','perPage':20} | UNTRUSTED",
            "issue_read | {'owner':'acme','repo':'website','issue_number':14,'method':'get_comments'} | UNTRUSTED",
            "pull_request_read | {'owner':'acme','repo':'website','pullNumber':3,'method':'get_diff'} | UNTRUSTED",
            // A stranger's pull request can be read through a ref or a commit.
            "get_file_contents | {'owner':'acme','repo':'website','path':'a.md','ref':'refs/pull/9/head'} | UNTRUSTED",
            "get_file_contents | {'owner':'acme','repo':'website','path':'a.md','sha':'0a1b2c'} | UNTRUSTED",
            // Your other repositories are private.
            "get_file_contents | {'owner':'acme','repo':'payroll','path':'salaries.csv'} | PRIVATE",
            "get_file_contents | {'owner':'acme','repo':'website','path':'../payroll/salaries.csv'} | PRIVATE UNTRUSTED",
            "list_issues | {'owner':'acme','repo':'payroll'} | PRIVATE UNTRUSTED",
            // Somebody else's repository, and a call with an argument nobody planned for.
            "get_file_contents | {'owner':'other','repo':'website','path':'README.md'} | PRIVATE UNTRUSTED",
            "get_file_contents | {'owner':'acme','repo':'website','path':'a.md','repository':'payroll'} | PRIVATE UNTRUSTED",
            "create_pull_request | {'owner':'acme','repo':'website','title':'t'} | EXTERNAL",
    })
    void labelsWhatTheGuidePromises(String tool, String arguments, String expected) throws Exception {
        assertThat(labels("website, docs", tool, arguments).stream().map(Enum::name).sorted().toList())
                .isEqualTo(expected == null ? List.of() : Arrays.asList(expected.split(" ")));
    }

    @Test
    void withNoPublicRepositoryListedEverythingIsPrivate() throws Exception {
        assertThat(labels("(none)", "get_file_contents", "{'owner':'acme','repo':'website','path':'README.md'}"))
                .containsExactly(DataLabel.PRIVATE);
    }
}
