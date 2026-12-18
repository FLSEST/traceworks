package traceworks.core.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** How a pick of a model choice reads on one line, with a model and without one. */
class ModelPickTest {

    /** The lines of a pick with a model, as every version printed them. */
    @Test
    void aPickWithAModel_namesItsProviderAndModel() {
        ModelPick picked = new ModelPick("judge", "astra", "PI", "openai/gpt-6-astra", false);
        ModelPick standard = new ModelPick("judge", "fable", "CLAUDE", "claude-fable-5-2", true);

        assertThat(picked.noModel()).isFalse();
        assertThat(picked.summary()).isEqualTo("judge = astra (picked): PI openai/gpt-6-astra");
        assertThat(standard.picked()).isEqualTo("fable (the default): CLAUDE claude-fable-5-2");
    }

    @Test
    void aPickOfAnOptionThatNamesNoModel_saysSo() {
        ModelPick standard = new ModelPick("judge", "none", null, null, true);
        ModelPick picked = new ModelPick("judge", "off", null, null, false);

        assertThat(standard.noModel()).isTrue();
        assertThat(standard.summary()).isEqualTo("judge = none (the default): no model");
        assertThat(picked.picked()).isEqualTo("off (picked): no model");
    }
}
