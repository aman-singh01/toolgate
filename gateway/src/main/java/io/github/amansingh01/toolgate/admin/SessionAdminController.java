package io.github.amansingh01.toolgate.admin;

import io.github.amansingh01.toolgate.provenance.SessionLedger;
import io.github.amansingh01.toolgate.provenance.SessionState;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shows what each live agent session has touched so far: its labels and where they came from. */
@RestController
@RequestMapping("/admin/sessions")
public class SessionAdminController {

    private final SessionLedger ledger;

    public SessionAdminController(SessionLedger ledger) {
        this.ledger = ledger;
    }

    @GetMapping
    public List<SessionState.View> list() {
        return ledger.views();
    }

    @GetMapping("/{id}")
    public SessionState.View get(@PathVariable String id) {
        return ledger.view(id).orElseThrow(() -> new NoSuchElementException("no live session '" + id + "'"));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }
}
