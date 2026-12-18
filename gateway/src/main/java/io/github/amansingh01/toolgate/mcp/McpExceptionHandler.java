package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.audit.AuditUnavailableException;
import io.github.amansingh01.toolgate.provenance.SessionStoreUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Agents always get a JSON-RPC error back, never an HTML error page or a stack trace. */
@RestControllerAdvice(assignableTypes = McpProxyController.class)
class McpExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(McpExceptionHandler.class);
    private static final int PARSE_ERROR = -32700;
    private static final int INTERNAL_ERROR = -32603;

    private final ObjectMapper mapper;

    McpExceptionHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<JsonNode> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                .body(JsonRpc.error(mapper, null, PARSE_ERROR, "Request body is not valid JSON", null));
    }

    /**
     * toolgate could not record the decision or reach the shared session state in time, so it
     * refused the call. 503 tells a load balancer to try another instance.
     */
    @ExceptionHandler({AuditUnavailableException.class, SessionStoreUnavailableException.class})
    ResponseEntity<JsonNode> unavailable(RuntimeException e) {
        log.warn("Refused an MCP message: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                .body(JsonRpc.error(mapper, null, JsonRpc.UNAVAILABLE,
                        "toolgate refused this call because it could not record or check it safely right now", null));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<JsonNode> unexpected(Exception e) {
        log.error("Unexpected error while handling an MCP message", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                .body(JsonRpc.error(mapper, null, INTERNAL_ERROR, "toolgate hit an internal error", null));
    }
}
