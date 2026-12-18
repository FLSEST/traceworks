package traceworks.core.app;

import com.fasterxml.jackson.databind.JsonNode;
import traceworks.core.model.ModelPick;
import traceworks.core.model.RunStatus;
import traceworks.core.port.CommandRunner.CommandResult;
import traceworks.core.record.StepView;
import traceworks.core.model.StepStatus;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static traceworks.core.app.AppFixture.CLAUDE_TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A run of a package whose model choice has an option that names no model, through the services: a run that picks
 * it starts without a credential and without the provider's image, its {@code run.started} says that no model was
 * picked, and its AI step is skipped; the same package with a model picked is checked and recorded as before.
 */
class RunServicesModelChoiceNoneTest {

    /** A shell step, an AI step that refers to the choice {@code judge} (no model by default), a shell step. */
    private static final Path OPTIONAL = Path.of("/pkg/optional");
    /** An approval, then the same AI step. */
    private static final Path ASKED = Path.of("/pkg/asked-optional");
    /** A parent that tests the pick in a {@code run_if}; its child holds the AI step. */
    private static final Path FAMILY = Path.of("/pkg/optional-family");

    private static final String CHOICES = """
            "requires": ["ai.model_choice"],
            "model_choices": {"judge": {"default": "none", "options": {
              "none": {"no_model": true},
              "fable": {"provider": "CLAUDE", "model": "claude-fable-5-2"}}}},""";

    private final AppFixture fx = new AppFixture();

    RunServicesModelChoiceNoneTest() {
        fx.settings = OperatorSettings.defaults();
        fx.packages.put(OPTIONAL, """
                {"id": "wf-optional", "name": "Optional", %s "blocks": [
                  {"type": "shell", "name": "before", "config": {"command": "echo before"}},
                  {"type": "simple", "name": "verdict", "config": {"command": "Judge it", "model_choice": "judge"}},
                  {"type": "shell", "name": "after", "config": {"command": "echo after {{ judge }}"}}
                ]}""".formatted(CHOICES));
        fx.packages.put(ASKED, asked(CHOICES));
        fx.packages.put(FAMILY, """
                {"id": "wf-optional-family", "name": "Family", %s "blocks": [
                  {"type": "sub-workflow", "name": "ask", "config": {"workflow_id": "./judge",
                    "run_if": "test {{ judge }} != none"}}
                ]}""".formatted(CHOICES));
        fx.packages.put(FAMILY.resolve("judge"), """
                {"id": "wf-optional-family-judge", "name": "Judge", %s "blocks": [
                  {"type": "simple", "name": "verdict", "config": {"command": "Judge it", "model_choice": "judge"}}
                ]}""".formatted(CHOICES));
    }

    private static String asked(String choices) {
        return """
                {"id": "wf-asked-optional", "name": "Asked", %s "blocks": [
                  {"type": "approval", "name": "go", "config": {"question": "Go on?", "options": ["Yes", "No"]}},
                  {"type": "simple", "name": "verdict", "config": {"command": "Judge it", "model_choice": "judge"}}
                ]}""".formatted(choices);
    }

    /** A container runtime with the shell image and nothing of an AI provider: no image, no credential. */
    private void withShellOnly() {
        fx.withRuntime();
        fx.containers.on(AppFixture.SHELL_ID, new CommandResult(0, "ok", "", 1, false));
    }

    private static StartRequest request(Path pkg, Map<String, String> inputs) {
        return new StartRequest(pkg, inputs, AppFixture.WORKSPACE, false, false);
    }

    private JsonNode started(String runId) {
        return fx.ofType(runId, "run.started").getFirst().fields();
    }

    @Test
    void aRunThatPicksNoModel_startsWithoutACredentialAndWithoutTheProvidersImage() {
        withShellOnly();

        RunResult result = fx.services().start(request(OPTIONAL, Map.of()), null, null);

        assertThat(result.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(fx.claude.calls()).isEmpty();
        assertThat(fx.credentialReads).as("no value is read for a run that uses no provider").hasValue(0);
        assertThat(fx.containers.runs()).as("the two shell steps, and nothing else").hasSize(2)
                .allSatisfy(run -> assertThat(run.imageId()).isEqualTo(AppFixture.SHELL_ID));
        assertThat(started(result.runId()).path("model_choices").toString())
                .isEqualTo("{\"judge\":{\"option\":\"none\",\"default\":true,\"no_model\":true}}");
        assertThat(fx.ofType(result.runId(), "ai.request")).isEmpty();
        assertThat(fx.services().view(result.runId()).modelChoices())
                .containsExactly(new ModelPick("judge", "none", null, null, true));
        StepView verdict = fx.services().view(result.runId()).steps().get(1);
        assertThat(verdict.status()).isEqualTo(StepStatus.SKIPPED);
        assertThat(verdict.ai()).as("no AI step in this run").isFalse();
        assertThat(fx.text(result.runId(), fx.ofType(result.runId(), "step.output").get(1), "output"))
                .isEqualTo("Skipped (no model: the model choice judge picked none)");
    }

    /** The same package with the model picked is refused as before: the image and the credential are asked for. */
    @Test
    void theSamePackageWithAModelPicked_isRefusedWithoutTheImageAndTheCredential() {
        withShellOnly();

        assertThatThrownBy(() -> fx.services().start(request(OPTIONAL, Map.of("judge", "fable")), null, null))
                .isInstanceOf(RunRefusedException.class)
                .hasMessageContaining("image " + CLAUDE_TAG + " is missing")
                .hasMessageContaining("AI provider CLAUDE has no credential");
        assertThat(fx.store.runIds()).isEmpty();
    }

    /** A pick with a model is recorded as every version wrote it, byte for byte. */
    @Test
    void aPickWithAModel_isRecordedAsBefore_byteForByte() {
        fx.withClaude();
        fx.containers.on(AppFixture.SHELL_ID, new CommandResult(0, "ok", "", 1, false));
        fx.claude.answers("clean");

        RunResult result = fx.services().start(request(OPTIONAL, Map.of("judge", "fable")), null, null);

        assertThat(result.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(started(result.runId()).path("model_choices").toString()).isEqualTo("{\"judge\":{\"option\":"
                + "\"fable\",\"default\":false,\"provider\":\"CLAUDE\",\"model\":\"claude-fable-5-2\"}}");
        assertThat(fx.claude.calls()).hasSize(1);
        assertThat(fx.services().view(result.runId()).steps().get(1).status()).isEqualTo(StepStatus.COMPLETED);
    }

    private static String facts(String... names) {
        return java.util.Arrays.stream(names)
                .map(name -> "{\"reference\":\"" + name + "\",\"base\":\"x\",\"description\":null}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    }

    /**
     * A run that picks a model lists the images in {@code run.started} as every version did, byte for byte: every
     * built-in image, also the one of a provider it does not use.
     */
    @Test
    void aPickWithAModel_listsTheImagesAsBefore_byteForByte() {
        fx.withClaude();
        fx.containers.on(AppFixture.SHELL_ID, new CommandResult(0, "ok", "", 1, false));
        fx.claude.answers("clean");

        RunResult result = fx.services().start(request(OPTIONAL, Map.of("judge", "fable")), null, null);

        assertThat(started(result.runId()).path("images").toString())
                .isEqualTo(facts("shell", "claude", "pi", "egress"));
    }

    /** A run that picked no model lists the images it needs: no provider's, and not the proxy. */
    @Test
    void aRunThatPicksNoModel_listsOnlyTheImagesItNeeds() {
        withShellOnly();

        RunResult result = fx.services().start(request(OPTIONAL, Map.of()), null, null);

        assertThat(started(result.runId()).path("images").toString()).isEqualTo(facts("shell"));
    }

    /** The child of a run that picked no model picks by the same inputs: its provider's image is not listed either. */
    @Test
    void aRunThatPicksNoModel_listsNoImageOfAProviderItsChildWouldUse() {
        withShellOnly();

        RunResult result = fx.services().start(request(FAMILY, Map.of()), null, null);

        assertThat(started(result.runId()).path("images").toString()).isEqualTo(facts("shell"));
    }

    /** A resume goes on with the pick of no model: its start check asks for nothing of a provider either. */
    @Test
    void aResumedRun_keepsAPickOfNoModel_andRunResumedSaysIt() {
        withShellOnly();
        RunServices services = fx.services();
        RunResult parked = services.start(request(ASKED, Map.of()), null, null);
        assertThat(parked.status()).isEqualTo(RunStatus.PARKED);
        // The package changes its default meanwhile: the resume keeps what run.started recorded
        fx.packages.put(ASKED, asked(CHOICES.replace("\"default\": \"none\"", "\"default\": \"fable\"")));
        services.answer(parked.runId(), new AnswerRequest("approval", 0, "Yes", null, null));

        RunResult resumed = services.resume(new ResumeRequest(parked.runId(), false, true), null, null);

        assertThat(resumed.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(fx.claude.calls()).isEmpty();
        assertThat(fx.ofType(parked.runId(), "run.resumed").getFirst().fields().path("model_choices").toString())
                .as("the fields of run.resumed are written in the order of their names")
                .isEqualTo("{\"judge\":{\"default\":true,\"no_model\":true,\"option\":\"none\"}}");
        assertThat(fx.services().view(parked.runId()).steps().getLast().status()).isEqualTo(StepStatus.SKIPPED);
    }

    /**
     * A parent tests the pick in a {@code run_if} and its child holds the AI step: the start check picks for the
     * child from the inputs of the run, so it asks for nothing of a provider when no model is picked, and for the
     * image and the credential when one is.
     */
    @Test
    void aParentWhoseChildHoldsTheAiStep_startsWithoutACredential_whenNoModelIsPicked() {
        withShellOnly();
        fx.containers.on(AppFixture.SHELL_ID, new CommandResult(1, "", "", 1, false));

        RunResult result = fx.services().start(request(FAMILY, Map.of()), null, null);

        assertThat(result.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(fx.claude.calls()).isEmpty();
        assertThat(fx.services().view(result.runId()).steps().getFirst().status()).isEqualTo(StepStatus.SKIPPED);
        assertThatThrownBy(() -> fx.services().start(request(FAMILY, Map.of("judge", "fable")), null, null))
                .isInstanceOf(RunRefusedException.class)
                .hasMessageContaining("image " + CLAUDE_TAG + " is missing")
                .hasMessageContaining("AI provider CLAUDE has no credential");
    }
}
