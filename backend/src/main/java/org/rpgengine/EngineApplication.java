package org.rpgengine;

import java.util.OptionalInt;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Bootstrap the modular engine shell without adventure content or runtime access.
 * Configuration comes from Spring's environment; startup failures abort the process.
 */
@SpringBootApplication
public class EngineApplication {
    /** Construct the framework entry point without inputs, output, or side effects. */
    public EngineApplication() {
    }

    /**
     * Start the HTTP application from command-line configuration arguments.
     * Returns on successful startup; invalid configuration or database failures propagate.
     * The single argument {@value ModelAdviceCommand#NAME} prints the model advice and exits instead.
     *
     * @param args Spring Boot command-line configuration arguments, or the name of that command
     */
    public static void main(String[] args) {
        OptionalInt finished = ModelAdviceCommand.run(args, System.getenv(), System.out, System.err);
        if (finished.isPresent()) {
            System.exit(finished.getAsInt());
        }
        SpringApplication.run(EngineApplication.class, args);
    }
}
