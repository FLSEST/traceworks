package traceworks.core.describe;

import traceworks.core.record.WorkflowOutline;
import traceworks.core.view.DescribeHtml;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** What {@code describe} says of a workflow that opens a model choice: the choice, its options, and who uses it. */
class ModelChoiceDescriptionTest {

    private static final String JUDGING = """
            {"id":"wf-1","name":"Judging","requires":["ai.model_choice"],
             "model_choices":{"judge":{"default":"fable","options":{
               "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"},
               "astra":{"provider":"PI","model":"openai/gpt-6-astra"}}},
               "spare":{"default":"a","options":{"a":{"provider":"CLAUDE","model":"m"}}}},
             "blocks":[
              {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}},
              {"type":"switch","name":"route","config":{"expression":"x","default":[
                {"type":"simple","name":"second","config":{"command":"Again.","model_choice":"judge"}}]}},
              {"type":"simple","name":"fixed","config":{"command":"Sum up.","model":"claude-opus-5-5"}}]}""";

    @Test
    void theDescription_holdsTheChoiceItsDefaultItsOptionsAndTheBlocksThatUseIt() {
        WorkflowDescription described = Described.of(JUDGING);

        assertThat(described.modelChoices()).containsExactly(
                new WorkflowDescription.ModelChoice("judge", "fable", List.of(
                        new WorkflowDescription.ModelChoice.Option("fable", "CLAUDE", "claude-fable-5-2"),
                        new WorkflowDescription.ModelChoice.Option("astra", "PI", "openai/gpt-6-astra")),
                        List.of("verdict", "route › second")),
                new WorkflowDescription.ModelChoice("spare", "a", List.of(
                        new WorkflowDescription.ModelChoice.Option("a", "CLAUDE", "m")), List.of()));
    }

    @Test
    void theText_listsTheChoices_andAStepSaysWhatItRunsWithUnlessTheRunPicks() {
        List<String> lines = DescriptionText.lines(Described.of(JUDGING));

        assertThat(lines).containsSubsequence(
                "Inputs    none",
                "Model choices",
                "  judge  pick with --input judge=<option>; without it: fable",
                "    fable  CLAUDE claude-fable-5-2  (the default)",
                "    astra  PI openai/gpt-6-astra",
                "    used by verdict, route › second",
                "  spare  pick with --input spare=<option>; without it: a",
                "    a  CLAUDE m  (the default)",
                "    used by no block",
                "Requires  ai.model_choice");
        assertThat(lines).anyMatch(line -> line.matches("  0 +verdict +simple \\(model choice judge\\)"))
                .anyMatch(line -> line.contains("ai: model choice judge: fable (provider CLAUDE, model"
                        + " claude-fable-5-2) unless the run picks astra, tools none"))
                .anyMatch(line -> line.contains("ai: provider CLAUDE (the default), model claude-opus-5-5"));
        assertThat(lines).last().isEqualTo(WorkflowDescription.CHECK_NOTE);
        assertThat(WorkflowDescription.OPERATOR_NOTE).contains("allowed_models", "which models may run at all");
    }

    private static final String OPTIONAL = """
            {"id":"wf-3","name":"Optional","requires":["ai.model_choice"],
             "model_choices":{"judge":{"default":"none","options":{
               "none":{"no_model":true},
               "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"}}},
               "second":{"default":"fable","options":{
               "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"},
               "off":{"no_model":true},
               "never":{"no_model":true}}}},
             "blocks":[
              {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}},
              {"type":"foreach","name":"each","config":{"execution_mode":"ai","items":["a"],"command":"Judge.",
                "model_choice":"second"}},
              {"type":"shell","name":"report","config":{"command":"echo {{ judge }}"}}]}""";

    /** An option that names no model is listed as one, and a block says that it does not run when it is picked. */
    @Test
    void anOptionThatNamesNoModel_isListedAsOne_andItsBlocksSayThatTheyDoNotRunThen() {
        WorkflowDescription described = Described.of(OPTIONAL);
        List<String> lines = DescriptionText.lines(described);

        assertThat(described.modelChoices().getFirst().options()).containsExactly(
                new WorkflowDescription.ModelChoice.Option("none", null, null),
                new WorkflowDescription.ModelChoice.Option("fable", "CLAUDE", "claude-fable-5-2"));
        assertThat(described.modelChoices().getFirst().options().getFirst().noModel()).isTrue();
        assertThat(lines).containsSubsequence(
                "Model choices",
                "  judge  pick with --input judge=<option>; without it: none",
                "    none  no model: the blocks that use the choice do not run  (the default)",
                "    fable  CLAUDE claude-fable-5-2",
                "    used by verdict",
                "    read as a variable by report",
                "  second  pick with --input second=<option>; without it: fable",
                "    fable  CLAUDE claude-fable-5-2  (the default)",
                "    off  no model: the blocks that use the choice do not run",
                "    never  no model: the blocks that use the choice do not run",
                "    used by each");
        assertThat(lines).anyMatch(line -> line.contains("ai: model choice judge: none (no model: the block does"
                        + " not run) unless the run picks fable, tools none"))
                .anyMatch(line -> line.contains("ai: model choice second: fable (provider CLAUDE, model"
                        + " claude-fable-5-2) unless the run picks off or never, the block does not run when the run"
                        + " picks off or never (no model), tools none"));
        assertThat(lines).as("a workflow without such an option reads as before")
                .noneMatch(line -> line.contains("claude-fable-5-2) unless the run picks fable"));
    }

    @Test
    void thePage_listsAnOptionThatNamesNoModel() {
        String html = DescribeHtml.render(Described.of(OPTIONAL), "1.2.3");

        assertThat(html).contains("<td>none <small>(the default)</small></td><td colspan=\"2\">no model: the blocks"
                        + " that use the choice do not run</td><td>verdict<br>read as a variable by report</td>",
                "<td></td><td>fable</td><td>CLAUDE</td><td><code>claude-fable-5-2</code></td><td></td>",
                "model choice judge: none (no model: the block does not run) unless the run picks fable");
    }

    /**
     * A parent that declares the choice to test the pick: the AI step that refers to it is in the child. {@code ask}
     * reads the pick in its {@code run_if}, {@code report} the model in its command, {@code both} refers to the
     * choice and reads it, and nothing uses {@code spare}.
     */
    private static final String PARENT = """
            {"id":"wf-4","name":"Parent","requires":["ai.model_choice"],
             "model_choices":{"judge":{"default":"none","options":{
               "none":{"no_model":true},
               "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"}}},
               "second":{"default":"a","options":{"a":{"provider":"CLAUDE","model":"m"}}},
               "spare":{"default":"a","options":{"a":{"provider":"CLAUDE","model":"m"}}}},
             "blocks":[
              {"type":"shell","name":"measure","config":{"command":"echo measured"}},
              {"type":"sub-workflow","name":"ask","config":{"workflow_id":"./ask",
                "run_if":"test {{ judge }} != none"}},
              {"type":"shell","name":"report","config":{"command":"echo judged by {{ judge_model }} of {{judge_provider}}"}},
              {"type":"simple","name":"both","config":{"command":"Sum up as {{ second_model }}.",
                "model_choice":"second"}},
              {"type":"shell","config":{"command":"echo {{ second }}"}}]}""";

    private static final java.util.Map<String, String> CHILDREN = java.util.Map.of("./ask", """
            {"id":"ask","name":"Ask","requires":["ai.model_choice"],
             "model_choices":{"judge":{"default":"none","options":{
               "none":{"no_model":true},
               "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"}}}},
             "blocks":[{"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}}]}""");

    @Test
    void theDescription_holdsTheBlocksThatReadAChoiceAsAVariable() {
        WorkflowDescription described = Described.of(PARENT, CHILDREN);

        assertThat(described.modelChoices()).extracting(WorkflowDescription.ModelChoice::name,
                        WorkflowDescription.ModelChoice::usedBy, WorkflowDescription.ModelChoice::readBy)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("judge", List.of(), List.of("ask", "report")),
                        org.assertj.core.groups.Tuple.tuple("second", List.of("both"), List.of("both", "block 4")),
                        org.assertj.core.groups.Tuple.tuple("spare", List.of(), List.of()));
    }

    /** "used by no block" is said only of a choice nothing refers to and nothing reads. */
    @Test
    void theText_namesTheBlocksThatReadAChoice_andSaysNoBlockOnlyWhereNothingRefersToItOrReadsIt() {
        List<String> lines = DescriptionText.lines(Described.of(PARENT, CHILDREN));
        int from = lines.indexOf("Model choices");

        assertThat(lines.subList(from, from + 12)).containsExactly(
                "Model choices",
                "  judge  pick with --input judge=<option>; without it: none",
                "    none  no model: the blocks that use the choice do not run  (the default)",
                "    fable  CLAUDE claude-fable-5-2",
                "    read as a variable by ask, report",
                "  second  pick with --input second=<option>; without it: a",
                "    a  CLAUDE m  (the default)",
                "    used by both",
                "    read as a variable by both, block 4",
                "  spare  pick with --input spare=<option>; without it: a",
                "    a  CLAUDE m  (the default)",
                "    used by no block");
    }

    @Test
    void thePage_namesTheBlocksThatReadAChoice() {
        String html = DescribeHtml.render(Described.of(PARENT, CHILDREN), "1.2.3");

        assertThat(html).contains(
                "<td>none <small>(the default)</small></td><td colspan=\"2\">no model: the blocks"
                        + " that use the choice do not run</td><td>read as a variable by ask, report</td>",
                "<td>a <small>(the default)</small></td><td>CLAUDE</td><td><code>m</code></td>"
                        + "<td>both<br>read as a variable by both, block 4</td>",
                "<td>a <small>(the default)</small></td><td>CLAUDE</td><td><code>m</code></td><td>no block</td>");
    }

    /** A choice that is referred to and read by nothing else reads as before, byte for byte. */
    @Test
    void aChoiceNoTextReads_isDescribedAsBefore() {
        assertThat(Described.of(JUDGING).modelChoices()).allMatch(choice -> choice.readBy().isEmpty());
        assertThat(DescriptionText.lines(Described.of(JUDGING))).noneMatch(line -> line.contains("read as a variable"));
        assertThat(DescribeHtml.render(Described.of(JUDGING), "1")).doesNotContain("read as a variable");
    }

    @Test
    void aWorkflowWithoutAChoice_hasNoSuchSection() {
        String plain = """
                {"id":"wf-2","name":"Plain","blocks":[{"type":"shell","name":"a","config":{"command":"true"}}]}""";

        assertThat(DescriptionText.lines(Described.of(plain))).doesNotContain("Model choices");
        assertThat(DescribeHtml.render(Described.of(plain), "1")).doesNotContain("Model choices");
    }

    @Test
    void thePage_holdsTheChoicesToo() {
        String html = DescribeHtml.render(Described.of(JUDGING), "1.2.3");

        assertThat(html).contains("<h2>Model choices</h2>", "<td>judge<br><small>pick with <code>--input"
                        + " judge=&lt;option&gt;</code></small></td><td>fable <small>(the default)</small></td>"
                        + "<td>CLAUDE</td><td><code>claude-fable-5-2</code></td><td>verdict, route › second</td>",
                "<td></td><td>astra</td><td>PI</td><td><code>openai/gpt-6-astra</code></td><td></td>",
                "model choice judge: fable");
    }

    /** The outline of a recorded definition, which {@code show} and {@code run.html} print, names the choice. */
    @Test
    void theOutlineOfARecordedDefinition_namesTheChoiceWhereABlockNamesNoModel() {
        WorkflowOutline outline = WorkflowOutline.of(JUDGING.getBytes(StandardCharsets.UTF_8)).orElseThrow();

        assertThat(outline.blocks()).extracting(WorkflowOutline.Block::shownType)
                .containsExactly("simple (model choice judge)", "switch", "simple (claude-opus-5-5)");
    }
}
