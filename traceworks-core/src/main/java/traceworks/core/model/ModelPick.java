package traceworks.core.model;

/**
 * The option a run picked of one model choice its workflow declares ({@code model_choices}): what the steps that
 * refer to the choice run with.
 *
 * @param choice     the name of the choice, which is also the name of the run input that picks
 * @param option     the name of the picked option
 * @param provider   the option's AI provider id, as declared; {@code null} for an option that names no model
 * @param model      the option's model, as declared; {@code null} for an option that names no model
 * @param theDefault whether the picked option is the choice's default
 */
public record ModelPick(String choice, String option, String provider, String model, boolean theDefault) {

    /**
     * Whether the picked option names no model ({@code {"no_model": true}}): the blocks that refer to the choice do
     * not run in this run.
     */
    public boolean noModel() {
        return provider == null && model == null;
    }

    /** The pick on one line, such as {@code judge = astra (picked): PI openai/gpt-6-astra}. */
    public String summary() {
        return choice + " = " + picked();
    }

    /**
     * The picked option without the choice's name, such as {@code fable (the default): CLAUDE claude-fable-5-2}, or
     * {@code none (the default): no model} for an option that names none.
     */
    public String picked() {
        return option + (theDefault ? " (the default)" : " (picked)") + ": "
                + (noModel() ? "no model" : provider + " " + model);
    }
}
