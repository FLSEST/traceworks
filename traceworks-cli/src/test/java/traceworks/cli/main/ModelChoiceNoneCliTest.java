package traceworks.cli.main;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import traceworks.cli.RuntimeSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A package whose model choice has an option that names no model, through the command line (docs/cli.md, "Model
 * choices"): a run that picks it starts on a machine without a container runtime and without a credential, and the
 * live lines, {@code show}, {@code run.html}, {@code describe}, {@code diff} and {@code check} say what happened.
 *
 * <p>Host runs, with no container runtime and no credential: what an AI step needs is exactly what is missing here.
 */
class ModelChoiceNoneCliTest {

    private static final Pattern RUN_ID = Pattern.compile("(?m)^run ([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-"
            + "[0-9a-f]{12}) [A-Z_]+$");

    private static final String CHOICE = """
            "requires":["ai.model_choice"],
            "model_choices":{"judge":{"default":"none","options":{
              "none":{"no_model":true},
              "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"}}}},""";

    @TempDir
    Path temp;
    private Path home;
    private Path work;

    private record Result(int code, String out, String err) {
    }

    @BeforeEach
    void directories() throws IOException {
        home = Files.createDirectories(temp.resolve("home"));
        work = Files.createDirectories(temp.resolve("work"));
    }

    private Result exec(String... args) {
        List<String> all = new ArrayList<>(List.of(args));
        all.add("--home");
        all.add(home.toString());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = Main.run(all.toArray(String[]::new), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), Map.of("TRACEWORKS_ACTOR", "tester"), work, null,
                RuntimeSource.NONE);
        return new Result(code, traceworks.cli.Unbroken.of(out.toString(StandardCharsets.UTF_8)),
                traceworks.cli.Unbroken.of(err.toString(StandardCharsets.UTF_8)));
    }

    /** Writes {@code dir/workflow.json}: the fields before the blocks, and the blocks, a JSON list without brackets. */
    private Path workflow(String dir, String top, String blocks) throws IOException {
        Path at = Files.createDirectories(temp.resolve(dir));
        Files.writeString(at.resolve("workflow.json"), "{\"id\":\"" + dir.replace('/', '-') + "\",\"name\":\"" + dir
                + "\"," + top + "\"blocks\":[" + blocks + "]}");
        return at;
    }

    private Path optional() throws IOException {
        return workflow("optional", CHOICE, """
                {"type":"shell","name":"before","config":{"command":"echo before"}},
                {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge",
                 "run_if":"exit 7"}},
                {"type":"shell","name":"mimic","config":{"command":
                 "echo 'Skipped (no model: the model choice judge picked none)'"}},
                {"type":"shell","name":"reader","config":{"values":{"VERDICT":"{{ block.verdict.output }}"},
                 "command":"echo got {{ judge }} [{{ judge_model }}] \\"$VERDICT\\""}}""");
    }

    private String runId(Result run) {
        Matcher id = RUN_ID.matcher(run.out());
        assertThat(id.find()).as(run.out() + run.err()).isTrue();
        return id.group(1);
    }

    private static List<String> steps(String shown) {
        List<String> lines = shown.lines().toList();
        int from = lines.indexOf("Steps");
        assertThat(from).as(shown).isNotNegative();
        List<String> section = new ArrayList<>();
        for (int i = from + 1; i < lines.size() && !lines.get(i).isEmpty(); i++) {
            section.add(lines.get(i));
        }
        return section;
    }

    /**
     * No runtime, no credential, and the run starts and completes: its AI step is skipped, and the live lines and
     * {@code show} say so in words. The record keeps the fixed text, which the next block reads; a step that only
     * prints the same words is shown with its output.
     */
    @Test
    void aRunThatPicksNoModel_startsWithoutARuntimeAndACredential_andSaysWhatWasSkipped() throws IOException {
        Path pkg = optional();

        Result run = exec("run", pkg.toString(), "--allow-host-execution", "--no-input");
        String id = runId(run);
        String shown = exec("show", id).out();
        String outputs = exec("show", id, "--outputs").out();
        String full = exec("show", id, "--full").out();

        assertThat(run.code()).as(run.out() + run.err()).isZero();
        assertThat(run.out()).contains("step 1  verdict [simple] started")
                .containsPattern("step 1  skipped: the model choice judge picked none, which names no model\\n"
                        + "[0-9:]{8} step 1  verdict SKIPPED after ")
                .contains("step 2  output: Skipped (no model: the model choice judge picked none)")
                .contains("step 3  output: got none [] Skipped (no model: the model choice judge picked none)")
                .doesNotContain("step 1  output:").doesNotContain("exit 7");
        assertThat(shown).contains("Model     judge = none (the default): no model");
        String said = "      skipped: the model choice judge picked none, which names no model";
        String recorded = "      | Skipped (no model: the model choice judge picked none)";
        assertThat(steps(outputs)).contains(said, recorded,
                "      | got none [] Skipped (no model: the model choice judge picked none)");
        assertThat(steps(outputs).get(steps(outputs).indexOf(said) + 1)).as("the reason stands in place of the"
                + " recorded output").startsWith("  2   mimic");
        assertThat(steps(full).get(steps(full).indexOf(said) + 1)).as("--full adds the output as recorded")
                .isEqualTo(recorded);
        String html;
        try (java.util.stream.Stream<Path> files = Files.walk(home.resolve("runs"))) {
            html = Files.readString(files.filter(file -> file.endsWith(Path.of(id, "run.html"))).findFirst()
                    .orElseThrow());
        }
        assertThat(html).contains("<th>model choice judge</th><td>none (the default): no model</td>")
                .contains("status <strong>SKIPPED</strong>: the model choice judge picked none, which names no model");
        assertThat(html.split("which names no model", -1)).as("only the skipped step says so").hasSize(2);
    }

    /** The same package with the model picked asks for what the model needs, and is refused before a run exists. */
    @Test
    void theSamePackageWithAModelPicked_isRefused_asBefore() throws IOException {
        Path pkg = optional();

        Result run = exec("run", pkg.toString(), "--allow-host-execution", "--no-input", "--input", "judge=fable");

        assertThat(run.code()).as(run.out() + run.err()).isEqualTo(6);
        assertThat(run.err()).contains("The run is refused");
        assertThat(exec("runs").out()).doesNotContain("optional");
    }

    /** Two runs that picked no model, one by the default and one by its name: the same pick, the same skipped step. */
    @Test
    void diff_namesThePickOfNoModel() throws IOException {
        Path pkg = optional();
        String a = runId(exec("run", pkg.toString(), "--allow-host-execution", "--no-input", "--quiet"));
        String b = runId(exec("run", pkg.toString(), "--allow-host-execution", "--no-input", "--quiet",
                "--input", "judge=none"));

        Result diff = exec("diff", a, b);

        assertThat(diff.code()).as(diff.out() + diff.err()).isEqualTo(11);
        assertThat(diff.out()).contains("the inputs differ")
                .containsPattern("same: .*model choice judge")
                .containsPattern("\\| verdict +SKIPPED +same output")
                .doesNotContain("the model choice judge differs");
    }

    @Test
    void describe_listsTheOptionAsOneThatNamesNoModel_andMarksTheBlock() throws IOException {
        Result described = exec("describe", optional().toString());

        assertThat(described.code()).as(described.err()).isZero();
        assertThat(described.out().lines().toList()).containsSubsequence(
                "Model choices",
                "  judge  pick with --input judge=<option>; without it: none",
                "    none  no model: the blocks that use the choice do not run  (the default)",
                "    fable  CLAUDE claude-fable-5-2",
                "    used by verdict");
        assertThat(described.out()).contains("model choice judge: none (no model: the block does not run) unless the"
                + " run picks fable");
    }

    /**
     * {@code check} needs no home for any of it: the declaration is fine, a parent that only tests the pick in a
     * {@code run_if} uses its choice, and a declaration that cannot be used is an error.
     */
    @Test
    void check_takesTheDeclaration_andReportsOneThatCannotBeUsed() throws IOException {
        workflow("family/ask", CHOICE, """
                {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}}""");
        Path family = workflow("family", CHOICE, """
                {"type":"sub-workflow","name":"ask","config":{"workflow_id":"./ask",
                 "run_if":"test {{ judge }} != none"}}""");
        Path broken = workflow("broken", CHOICE.replace("{\"no_model\":true}", "{\"no_model\":true,\"model\":\"m\"}"),
                """
                {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}}""");

        Result checked = exec("check", family.toString());
        Result refused = exec("check", broken.toString());

        assertThat(checked.code()).as(checked.out() + checked.err()).isZero();
        assertThat(checked.out()).doesNotContain("unused-model-choice").doesNotContain("ERROR");
        assertThat(refused.code()).isEqualTo(6);
        assertThat(refused.out()).contains("invalid-model-choice",
                "model_choices.judge.options.none has no_model next to model");
    }

    /**
     * A parent that tests the pick in a {@code run_if}, with the AI step in its child: without a pick the run starts
     * with nothing of a provider, and the child is not started. A child that is started anyway skips its AI step by
     * the same pick; the parent's step, which ran the child and hands on its output, is not said to be skipped.
     */
    @Test
    void aParentWhoseChildHoldsTheAiStep_runsWithoutACredential() throws IOException {
        workflow("parent/ask", CHOICE, """
                {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}}""");
        Path parent = workflow("parent", CHOICE, """
                {"type":"shell","name":"before","config":{"command":"echo before"}},
                {"type":"sub-workflow","name":"ask","config":{"workflow_id":"./ask",
                 "run_if":"test {{ judge }} != none"}},
                {"type":"sub-workflow","name":"anyway","config":{"workflow_id":"./ask"}},
                {"type":"shell","name":"after","config":{"command":"echo after"}}""");

        Result run = exec("run", parent.toString(), "--allow-host-execution", "--no-input");
        String shown = exec("show", runId(run), "--outputs").out();

        assertThat(run.code()).as(run.out() + run.err()).isZero();
        assertThat(run.out()).contains("step 1  skipped: run_if did not hold (its test ended with exit code 1)",
                "   step 0  skipped: the model choice judge picked none, which names no model",
                " step 2  output: Skipped (no model: the model choice judge picked none)",
                "step 3  output: after")
                .containsPattern("step 2  anyway COMPLETED after ")
                .doesNotContain(" step 2  skipped:");
        assertThat(steps(shown)).containsSubsequence(
                "      | Skipped (no model: the model choice judge picked none)",
                "            skipped: the model choice judge picked none, which names no model");
    }
}
