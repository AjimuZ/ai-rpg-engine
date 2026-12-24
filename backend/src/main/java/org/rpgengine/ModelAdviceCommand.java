package org.rpgengine;

import java.io.PrintStream;
import java.util.Map;
import java.util.OptionalInt;
import org.rpgengine.inference.catalog.AdviceReport;
import org.rpgengine.inference.catalog.ModelCatalog;

/**
 * Terminal form of the hardware advice for {@code ./start.sh --models advise} (P21.3-F.7, docs/34 section 5). The host
 * has no JSON parser (ADR 0009), so the launcher runs the engine image once with this command as its argument. It reads
 * the profile and the bundled catalog, prints, and ends: no Spring context, network, database or file is used.
 */
final class ModelAdviceCommand {
    static final String NAME = "models-advise";
    /** The variable in which the launcher hands over the profile; the application reads the same one as a setting. */
    static final String PROFILE = "ENGINE_INFERENCE_HARDWARE_PROFILE";

    private ModelAdviceCommand() {
    }

    /**
     * Run the command when the arguments name it.
     *
     * @param args command line of the process
     * @param environment environment of the process
     * @param out receives the advice
     * @param err receives the reason when there is none
     * @return the exit status: 0 printed, 1 no usable profile, 2 an argument too many; empty when the arguments name
     *         something else, so that the application starts
     */
    static OptionalInt run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
        if (args.length == 0 || !args[0].equals(NAME)) {
            return OptionalInt.empty();
        }
        if (args.length > 1) {
            err.println(NAME + " takes no argument.");
            return OptionalInt.of(2);
        }
        AdviceReport report = AdviceReport.of(ModelCatalog.bundled(), environment.get(PROFILE));
        return switch (report.state()) {
            case READY -> {
                report.lines().forEach(out::println);
                out.flush();
                yield OptionalInt.of(0);
            }
            case MISSING -> {
                err.println("There is no hardware profile. Run ./start.sh --models profile first.");
                yield OptionalInt.of(1);
            }
            case INVALID -> {
                err.println("The hardware profile could not be read. Run ./start.sh --models profile again.");
                yield OptionalInt.of(1);
            }
        };
    }
}
