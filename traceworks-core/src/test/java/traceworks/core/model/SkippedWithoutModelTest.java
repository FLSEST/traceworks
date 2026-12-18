package traceworks.core.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The output of a block that did not run because its model choice picked an option that names no model is part of
 * the record: the next block reads it ({@code {{ block.<name>.output }}}) and {@code diff} compares it. What a
 * reader is shown beside the status is a sentence made from it.
 */
class SkippedWithoutModelTest {

    @Test
    void theRecordedOutput_isTheFixedText_withTheChoiceAndTheOption() {
        assertThat(SkippedWithoutModel.output("judge", "none"))
                .isEqualTo("Skipped (no model: the model choice judge picked none)");
        assertThat(SkippedWithoutModel.output("with_ai", "off-1.0"))
                .isEqualTo("Skipped (no model: the model choice with_ai picked off-1.0)");
    }

    @Test
    void theReason_saysWhichChoicePickedWhichOption_andThatItNamesNoModel() {
        assertThat(SkippedWithoutModel.reason(SkippedWithoutModel.output("judge", "none")))
                .contains("the model choice judge picked none, which names no model");
        assertThat(SkippedWithoutModel.of(SkippedWithoutModel.output("with_ai", "off-1.0")))
                .contains(new SkippedWithoutModel.Pick("with_ai", "off-1.0"));
    }

    /** Only the text the engine writes is read as one: a step's own output that resembles it is an output. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Skipped", "Skipped (run_if: exit 1)",
            "Skipped (no model: the model choice judge picked none) and more",
            " Skipped (no model: the model choice judge picked none)",
            "Skipped (no model: the model choice judge picked none)\n",
            "skipped (no model: the model choice judge picked none)",
            "Skipped (no model: the model choice  picked none)",
            "Skipped (no model: the model choice judge picked )",
            "Skipped (no model: the model choice the judge picked none)",
            "Skipped (no model: the model choice judge picked no ne)",
            "Skipped (no model: the model choice 1judge picked none)",
            "Skipped (no model: the model choice judge picked -none)",
            "Skipped (no model: the model choice j\u00fcdge picked none)"})
    void anyOtherText_hasNoReason(String output) {
        assertThat(SkippedWithoutModel.reason(output)).isEmpty();
        assertThat(SkippedWithoutModel.of(output)).isEmpty();
    }
}
