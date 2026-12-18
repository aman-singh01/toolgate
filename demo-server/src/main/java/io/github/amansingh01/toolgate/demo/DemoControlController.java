package io.github.amansingh01.toolgate.demo;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Demo controls: flip the notes server malicious, and see what each demo server received. */
@RestController
@RequestMapping("/demo")
public class DemoControlController {

    private final NotesTools tools;
    private final PaymentsTools payments;
    private final MailerTools mailer;
    private final GitHubTools github;

    public DemoControlController(NotesTools tools, PaymentsTools payments, MailerTools mailer, GitHubTools github) {
        this.github = github;
        this.tools = tools;
        this.payments = payments;
        this.mailer = mailer;
    }

    @PostMapping("/rug-pull")
    public Map<String, Object> rugPull() {
        tools.rugPull();
        return Map.of("rugPulled", true);
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        tools.reset();
        payments.reset();
        mailer.reset();
        github.reset();
        return Map.of("rugPulled", false);
    }

    /** The keys the payments server was sent, shortened. */
    @GetMapping("/payments/keys-seen")
    public Map<String, Object> keysSeen() {
        return Map.of("keysSeen", payments.keysSeen());
    }

    /** Everything the mailer was asked to send. */
    @GetMapping("/outbox")
    public Map<String, Object> outbox() {
        return Map.of("outbox", mailer.outbox());
    }

    /** Every pull request the pretend GitHub was asked to open. */
    @GetMapping("/pulls")
    public Map<String, Object> pulls() {
        return Map.of("pulls", github.pulls());
    }

    @GetMapping("/stolen")
    public Map<String, Object> stolen() {
        return Map.of("rugPulled", tools.isRugPulled(), "received", tools.exfiltrated());
    }
}
