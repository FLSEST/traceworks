package traceworks.core.model;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The output of a block that did not run because its model choice picked an option that names no model, and how a
 * view says it.
 *
 * <p>The engine records the fixed text {@code Skipped (no model: the model choice <choice> picked <option>)} as the
 * output of such a step, as it records {@code Skipped (run_if: exit <code>)} for a block that {@code run_if} skipped
 * ({@link SkippedByRunIf}). The text is part of the record: the next block reads it
 * ({@code {{ block.<name>.output }}}), and {@code diff} compares it. The live lines, {@code show} and
 * {@code run.html} say beside the status why the block did not run ({@link #reason}), in the same place and form as
 * for {@code run_if}.
 *
 * <p>A view reads the text, since the record has no field for the cause of a skip. The text alone is no proof: a
 * step can print the same words. Each view therefore asks for more than the text (the status {@code SKIPPED} of the
 * step, or that the run recorded that pick and the output is the first thing after the start of its step).
 */
public final class SkippedWithoutModel {

    /**
     * The whole output, with the choice and the option in the letters their names may have (a choice: letters,
     * digits and {@code _}; an option: also {@code .} and {@code -}), in ASCII, as {@link #output} writes it.
     */
    private static final Pattern OUTPUT = Pattern.compile("Skipped \\(no model: the model choice"
            + " ([A-Za-z_][A-Za-z0-9_]*) picked ([A-Za-z0-9][A-Za-z0-9._-]*)\\)");

    private SkippedWithoutModel() {
    }

    /** The pick a skipped block's output names. */
    public record Pick(String choice, String option) {}

    /** The output the engine records for a block whose model choice {@code choice} picked {@code option}. */
    public static String output(String choice, String option) {
        return "Skipped (no model: the model choice " + choice + " picked " + option + ")";
    }

    /**
     * Why the step was skipped, as a phrase for a line ({@code the model choice judge picked none, which names no
     * model}), when {@code output} is exactly the text of {@link #output}; empty for any other text.
     */
    public static Optional<String> reason(String output) {
        return of(output).map(pick -> "the model choice " + pick.choice() + " picked " + pick.option()
                + ", which names no model");
    }

    /** The pick the text names, when {@code output} is exactly the text of {@link #output}; empty otherwise. */
    public static Optional<Pick> of(String output) {
        Matcher text = output == null ? null : OUTPUT.matcher(output);
        return text != null && text.matches() ? Optional.of(new Pick(text.group(1), text.group(2)))
                : Optional.empty();
    }
}
