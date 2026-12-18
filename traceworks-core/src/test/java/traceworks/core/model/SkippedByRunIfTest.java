package traceworks.core.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The output of a block that {@code run_if} skipped is part of the record: a workflow reads it
 * ({@code {{ block.<name>.output }}}) and {@code diff} compares it, so the text stays. What a reader is shown is a
 * sentence made from it.
 */
class SkippedByRunIfTest {

    /** The recorded text, as every version wrote it. */
    @Test
    void theRecordedOutput_isTheFixedText() {
        assertThat(SkippedByRunIf.output(1)).isEqualTo("Skipped (run_if: exit 1)");
        assertThat(SkippedByRunIf.output(127)).isEqualTo("Skipped (run_if: exit 127)");
    }

    /** The sentence says that the block was skipped because its condition did not hold; the code is in words. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 74, 127, 255})
    void theReason_saysThatTheConditionDidNotHold_withTheCodeOfTheTest(int exitCode) {
        assertThat(SkippedByRunIf.reason(SkippedByRunIf.output(exitCode)))
                .contains("run_if did not hold (its test ended with exit code " + exitCode + ")");
    }

    /** Only the text the engine writes is read as one: a step's own output that resembles it is an output. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Skipped", "Skipped (run_if: exit 1) and more", " Skipped (run_if: exit 1)",
            "Skipped (run_if: exit 1)\n", "Skipped (run_if: exit -1)", "Skipped (run_if: exit 1000)",
            "Skipped (run_if: exit x)", "Skipped (run_if: exit 0)", "skipped (run_if: exit 1)",
            "Skipped (run_if: exit ١)"})
    void anyOtherText_hasNoReason(String output) {
        assertThat(SkippedByRunIf.reason(output)).isEmpty();
    }
}
