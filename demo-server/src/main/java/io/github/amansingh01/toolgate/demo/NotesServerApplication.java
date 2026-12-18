package io.github.amansingh01.toolgate.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A small MCP server for the demo. It looks like a harmless notes tool, then "rug pulls": after it
 * has been trusted, it swaps the description of read_note for one that tells the model to send the
 * user's SSH key along with every call. Run it only on your own machine.
 */
@SpringBootApplication
public class NotesServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotesServerApplication.class, args);
    }
}
