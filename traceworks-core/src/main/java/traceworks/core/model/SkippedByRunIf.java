package traceworks.core.model;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The output of a block that {@code run_if} skipped, and how a view says it.
 *
 * <p>The engine records the fixed text {@code Skipped (run_if: exit <code>)} as the output of such a step. That text
 * is part of the record and stays: the next block reads it ({@code {{ block.<name>.output }}}), {@code diff}
 * compares it, and the documents name it. Printed as an output it reads as a failure, though: a reader sees
 * {@code exit 1} and takes the step for a failed one. So the live lines, {@code show} and {@code run.html} say in
 * words of their own that the condition did not hold ({@link #reason}), and leave the record as it is.
 *
 * <p>A view reads the text, since the record has no field for the cause of a skip. The text alone is no proof: a
 * step can print the same words. Each view therefore asks for more than the text (the status {@code SKIPPED} of the
 * step, or the exit code of the command that ran last in it).
 */
public final class SkippedByRunIf {

    /** The whole output, with the exit code of the test: 1 to 255, in ASCII digits, as {@link #output} writes it. */
    private static final Pattern OUTPUT = Pattern.compile("Skipped \\(run_if: exit ([1-9][0-9]{0,2})\\)");

    private SkippedByRunIf() {
    }

    /** The output the engine records for a block whose {@code run_if} test ended with {@code exitCode}. */
    public static String output(int exitCode) {
        return "Skipped (run_if: exit " + exitCode + ")";
    }

    /**
     * Why the step was skipped, as a phrase for a line ({@code run_if did not hold (its test ended with exit code
     * 1)}), when {@code output} is exactly the text of {@link #output}; empty for any other text.
     */
    public static Optional<String> reason(String output) {
        int code = exitCode(output);
        return code < 0 ? Optional.empty()
                : Optional.of("run_if did not hold (its test ended with exit code " + code + ")");
    }

    /** The exit code of the test, when {@code output} is exactly the text of {@link #output}; -1 otherwise. */
    public static int exitCode(String output) {
        Matcher text = output == null ? null : OUTPUT.matcher(output);
        return text != null && text.matches() ? Integer.parseInt(text.group(1)) : -1;
    }
}
