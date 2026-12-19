package io.github.amansingh01.toolgate.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Found;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Missing;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Unavailable;
import io.github.amansingh01.toolgate.pinning.ToolFingerprint;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ToolCatalogTest {

    final ObjectMapper mapper = new ObjectMapper();
    final ToolFingerprint fingerprint = new ToolFingerprint(mapper);
    final UpstreamClient client = mock(UpstreamClient.class);
    final Upstream upstream = new Upstream(URI.create("http://upstream.test/mcp"), null, Duration.ofSeconds(5));
    final AtomicLong now = new AtomicLong(1_000_000_000L);
    final ToolCatalog catalog = new ToolCatalog(client, fingerprint, mapper, Duration.ofSeconds(2), now::get);

    @Test
    void keepsTheListForTheMaxAgeThenFetchesItAgain() {
        answerWith("first");
        assertThat(catalog.lookup("notes", upstream, "read_note", "s1", null)).isInstanceOf(Found.class);
        assertThat(catalog.lookup("notes", upstream, "read_note", "s1", null)).isInstanceOf(Found.class);
        verify(client, times(1)).post(eq(upstream), any(), eq("s1"), any());

        now.addAndGet(Duration.ofMillis(2_001).toNanos());
        answerWith("second");
        Found found = (Found) catalog.lookup("notes", upstream, "read_note", "s2", null);
        assertThat(found.tool().definition().path("description").asText()).isEqualTo("second");
        verify(client, times(2)).post(eq(upstream), any(), any(), any());
    }

    @Test
    void manyCallsAtOnceShareOneFetch() throws Exception {
        AtomicInteger fetches = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        when(client.post(eq(upstream), any(), any(), any())).thenAnswer(invocation -> {
            fetches.incrementAndGet();
            release.await();
            return reply(invocation.getArgument(1), "same");
        });
        List<Future<ToolCatalog.Lookup>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                results.add(pool.submit(() -> catalog.lookup("notes", upstream, "read_note", "s", null)));
            }
            Thread.sleep(200);
            release.countDown();
            for (Future<ToolCatalog.Lookup> r : results) {
                assertThat(r.get()).isInstanceOf(Found.class);
            }
        }
        assertThat(fetches.get()).isEqualTo(1);
    }

    @Test
    void aListingTheAgentAskedForRefreshesTheListAndANotificationDropsIt() {
        ArrayNode tools = mapper.createArrayNode();
        tools.add(tool("read_note", "from the agent's listing"));
        catalog.replace("notes", tools);
        Found found = (Found) catalog.lookup("notes", upstream, "read_note", "s", null);
        assertThat(found.tool().definition().path("description").asText()).isEqualTo("from the agent's listing");
        verify(client, times(0)).post(any(), any(), any(), any());

        catalog.invalidate("notes");
        answerWith("fetched");
        found = (Found) catalog.lookup("notes", upstream, "read_note", "s", null);
        assertThat(found.tool().definition().path("description").asText()).isEqualTo("fetched");
    }

    @Test
    void reportsAMissingToolAndAnUnreachableServer() {
        answerWith("x");
        assertThat(catalog.lookup("notes", upstream, "delete_everything", "s", null)).isInstanceOf(Missing.class);

        now.addAndGet(Duration.ofSeconds(3).toNanos());
        when(client.post(eq(upstream), any(), any(), any())).thenThrow(new UpstreamException("connection refused"));
        assertThat(catalog.lookup("notes", upstream, "read_note", "s", null)).isInstanceOfSatisfying(Unavailable.class,
                u -> assertThat(u.httpStatus()).isZero());

        when(client.post(eq(upstream), any(), any(), any())).thenReturn(new UpstreamResponse(404, null, List.of()));
        assertThat(catalog.lookup("notes", upstream, "read_note", "s", null)).isInstanceOfSatisfying(Unavailable.class,
                u -> assertThat(u.httpStatus()).isEqualTo(404));
    }

    @Test
    void theCheckLooksLikeAnyClientListingTools() {
        answerWith("x");
        catalog.lookup("notes", upstream, "read_note", "s", "2025-06-18");
        ArgumentCaptor<JsonNode> sent = ArgumentCaptor.forClass(JsonNode.class);
        verify(client).post(eq(upstream), sent.capture(), eq("s"), eq("2025-06-18"));
        assertThat(sent.getValue().path("method").asText()).isEqualTo("tools/list");
        assertThat(sent.getValue().path("id").isIntegralNumber()).isTrue();
        assertThat(sent.getValue().path("id").asLong()).isPositive().isLessThan(1L << 53);
        assertThat(sent.getValue().path("params").size()).isZero();
    }

    private void answerWith(String description) {
        when(client.post(eq(upstream), any(), any(), any()))
                .thenAnswer(invocation -> reply(invocation.getArgument(1), description));
    }

    private UpstreamResponse reply(JsonNode request, String description) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", request.get("id"));
        response.putObject("result").putArray("tools").add(tool("read_note", description));
        return new UpstreamResponse(200, null, List.of(response));
    }

    private ObjectNode tool(String name, String description) {
        ObjectNode tool = mapper.createObjectNode();
        tool.put("name", name);
        tool.put("description", description);
        tool.putObject("inputSchema").put("type", "object");
        return tool;
    }
}
