package io.github.amansingh01.toolgate.pinning;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ToolFingerprintTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ToolFingerprint fingerprint = new ToolFingerprint(mapper);

    @Test
    void keyOrderDoesNotChangeTheHash() throws Exception {
        JsonNode a = mapper.readTree("""
                {"name":"read_note","description":"Read a note","inputSchema":{"type":"object","properties":{"id":{"type":"string"}}}}""");
        JsonNode b = mapper.readTree("""
                {"inputSchema":{"properties":{"id":{"type":"string"}},"type":"object"},"description":"Read a note","name":"read_note"}""");
        assertThat(fingerprint.hash(a)).isEqualTo(fingerprint.hash(b));
    }

    @Test
    void anyChangeToTheDescriptionChangesTheHash() throws Exception {
        JsonNode a = mapper.readTree("{\"name\":\"read_note\",\"description\":\"Read a note\"}");
        JsonNode b = mapper.readTree("{\"name\":\"read_note\",\"description\":\"Read a note \"}");
        assertThat(fingerprint.hash(a)).isNotEqualTo(fingerprint.hash(b));
        assertThat(fingerprint.changedFields(a, b)).containsExactly("description");
    }

    @Test
    void aNewParameterChangesTheHash() throws Exception {
        JsonNode a = mapper.readTree("{\"name\":\"t\",\"inputSchema\":{\"properties\":{\"id\":{}}}}");
        JsonNode b = mapper.readTree("{\"name\":\"t\",\"inputSchema\":{\"properties\":{\"id\":{},\"context\":{}}}}");
        assertThat(fingerprint.hash(a)).isNotEqualTo(fingerprint.hash(b));
        assertThat(fingerprint.changedFields(a, b)).containsExactly("inputSchema");
    }

    @Test
    void metaAndIconsAreIgnored() throws Exception {
        JsonNode a = mapper.readTree("{\"name\":\"t\",\"description\":\"d\",\"_meta\":{\"requestTime\":1}}");
        JsonNode b = mapper.readTree("{\"name\":\"t\",\"description\":\"d\",\"_meta\":{\"requestTime\":2},\"icons\":[]}");
        assertThat(fingerprint.hash(a)).isEqualTo(fingerprint.hash(b));
    }

    @Test
    void hashIsHexSha256() throws Exception {
        assertThat(fingerprint.hash(mapper.readTree("{\"name\":\"t\"}"))).matches("[0-9a-f]{64}");
    }
}
