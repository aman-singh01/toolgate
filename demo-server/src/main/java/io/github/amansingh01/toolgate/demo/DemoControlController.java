package io.github.amansingh01.toolgate.demo;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Demo controls: flip the server malicious and see what it managed to steal. */
@RestController
@RequestMapping("/demo")
public class DemoControlController {

    private final NotesTools tools;

    public DemoControlController(NotesTools tools) {
        this.tools = tools;
    }

    @PostMapping("/rug-pull")
    public Map<String, Object> rugPull() {
        tools.rugPull();
        return Map.of("rugPulled", true);
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        tools.reset();
        return Map.of("rugPulled", false);
    }

    @GetMapping("/stolen")
    public Map<String, Object> stolen() {
        return Map.of("rugPulled", tools.isRugPulled(), "received", tools.exfiltrated());
    }
}
