package traceworks.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A model choice of a workflow, against the fake CLIs (package {@code ai-model-choice}, docs/cli.md "Model
 * choices"): the run's input picks the option, the step's CLI is started with the picked provider's image and the
 * picked model, the start check asks for the credential of the picked option only, a pick outside the options and a
 * model the operator does not allow start no run, and the record, {@code show} and {@code diff} name the pick. An
 * option that names no model (package {@code ai-model-choice-none}) starts a run without a credential and without
 * the provider's image, and its AI step is skipped. The
 * fake CLIs answer with the arguments they got, so the answer shows the model the CLI was started with.
 */
class AiModelChoiceIT extends AiIntegrationTest {

    private static final String OPENAI_FAKE = "sk-it-fake-openai-9876543210";

    /** About which model a call runs with, not about the network: no proxy and no network per run. */
    @Override
    boolean behindTheEgressProxy() {
        return false;
    }

    @Test
    void withoutAPick_theDefaultOptionAnswers_andNoCredentialOfTheOtherProviderIsNeeded() {
        // The sandbox holds ANTHROPIC_API_KEY only: the Pi option's backend, openai, has no credential here
        Result run = traceworks.run("ai-model-choice");

        assertThat(run.code()).as(run.describe()).isZero();
        RunFolder folder = traceworks.folder(run);
        assertThat(folder.output("verdict")).startsWith("fake-claude answered").contains("claude-fable-5-2");
        assertThat(folder.output("who").strip()).isEqualTo("fable CLAUDE claude-fable-5-2");
        JsonNode request = folder.ofStep("ai.request", folder.stepIndex("verdict")).getFirst();
        assertThat(request.path("provider").asText()).isEqualTo("CLAUDE");
        assertThat(request.path("model").asText()).isEqualTo("claude-fable-5-2");
        JsonNode judge = folder.only("run.started").path("model_choices").path("judge");
        assertThat(judge.path("option").asText()).isEqualTo("fable");
        assertThat(judge.path("default").asBoolean()).isTrue();
        assertThat(judge.path("provider").asText()).isEqualTo("CLAUDE");
        assertThat(judge.path("model").asText()).isEqualTo("claude-fable-5-2");
        Result show = traceworks.exec("show", folder.id());
        assertThat(show.out()).contains("Model     judge = fable (the default): CLAUDE claude-fable-5-2");
        assertThat(folder.html()).contains("model choice judge", "fable (the default): CLAUDE claude-fable-5-2");
    }

    @Test
    void thePickedOptionAnswers_withItsProvidersCliAndItsModel_andDiffNamesTheTwoPicks() {
        Result refused = traceworks.run("ai-model-choice", "--input", "judge=astra");
        assertThat(refused.code()).as(refused.describe()).isEqualTo(6);
        assertThat(refused.out() + refused.err()).contains("AI provider PI has no credential for the model openai/gpt-6-astra",
                "OPENAI_API_KEY");
        assertThat(traceworks.folders()).as("the start check refused before a run existed").isEmpty();

        traceworks.credentials(Map.of("OPENAI_API_KEY", OPENAI_FAKE));   // and no Anthropic key: Claude is not asked
        Result run = traceworks.run("ai-model-choice", "--input", "judge=astra");

        assertThat(run.code()).as(run.describe()).isZero();
        RunFolder astra = traceworks.folder(run);
        assertThat(astra.output("verdict")).startsWith("fake-pi answered").contains("gpt-6-astra");
        assertThat(astra.output("who").strip()).isEqualTo("astra PI openai/gpt-6-astra");
        JsonNode request = astra.ofStep("ai.request", astra.stepIndex("verdict")).getFirst();
        assertThat(request.path("provider").asText()).isEqualTo("PI");
        assertThat(request.path("model").asText()).isEqualTo("openai/gpt-6-astra");
        JsonNode judge = astra.only("run.started").path("model_choices").path("judge");
        assertThat(judge.path("option").asText()).isEqualTo("astra");
        assertThat(judge.path("default").asBoolean()).isFalse();
        for (JsonNode command : astra.events("step.command")) {
            assertThat(command.path("image").asText("")).as("no command of the run ran in Claude's image")
                    .doesNotContain("claude");
        }

        traceworks.credentials(Map.of("ANTHROPIC_API_KEY", FAKE_KEY));
        Result standard = traceworks.run("ai-model-choice");
        assertThat(standard.code()).as(standard.describe()).isZero();
        Result diff = traceworks.exec("diff", astra.id(), traceworks.folder(standard).id());
        assertThat(diff.code()).as(diff.describe()).isEqualTo(11);
        assertThat(diff.out()).contains("the inputs differ", "the model choice judge differs: astra (picked): PI"
                + " openai/gpt-6-astra in run A, fable (the default): CLAUDE claude-fable-5-2 in run B");
    }

    @Test
    void aPickOutsideTheOptions_andAModelTheOperatorDoesNotAllow_startNoRun() {
        Result unknown = traceworks.run("ai-model-choice", "--input", "judge=gpt");

        assertThat(unknown.code()).as(unknown.describe()).isEqualTo(6);
        assertThat(unknown.out() + unknown.err()).contains("the model choice \"judge\" has no option \"gpt\": the input judge picks"
                + " one of fable, astra (the default is fable)");

        traceworks.configure(Map.of("allowed_models", List.of(Map.of("provider", "CLAUDE", "model", "claude-*"))));
        traceworks.credentials(Map.of("ANTHROPIC_API_KEY", FAKE_KEY, "OPENAI_API_KEY", OPENAI_FAKE));
        Result notAllowed = traceworks.run("ai-model-choice", "--input", "judge=astra");

        assertThat(notAllowed.code()).as(notAllowed.describe()).isEqualTo(6);
        assertThat(notAllowed.out() + notAllowed.err()).contains("the model openai/gpt-6-astra of PI may not run in this home:"
                + " allowed_models in traceworks.json allows CLAUDE claude-*");
        assertThat(traceworks.folders()).as("neither refusal left a run").isEmpty();
        Result allowed = traceworks.run("ai-model-choice");
        assertThat(allowed.code()).as(allowed.describe()).isZero();
    }

    @Test
    void describe_listsTheChoice_andCheckHasNothingToSay() {
        Result described = traceworks.exec("describe", traceworks.packageDir("ai-model-choice").toString());
        assertThat(described.code()).as(described.describe()).isZero();
        assertThat(described.out()).contains("Model choices", "  judge  pick with --input judge=<option>; without it:"
                + " fable", "    astra  PI openai/gpt-6-astra", "    used by verdict");

        Result check = traceworks.exec("check", traceworks.packageDir("ai-model-choice").toString());
        assertThat(check.code()).as(check.describe()).isZero();
        // As AiCheckIT allows for every AI package: the last block does not read the output of the one before it
        assertThat(check.out()).doesNotContainPattern("(?m)^ERROR ");
        assertThat(check.out()).doesNotContainPattern("(?m)^WARNING +(?!unwired-output)");
    }

    /**
     * An option that names no model (package {@code ai-model-choice-none}; docs/cli.md, "Model choices"): a run that
     * picks it, here by the default, starts without a credential and without the image of the provider, runs its
     * shell steps in containers and skips its AI step; the same package with the model picked asks for both.
     */
    @Test
    void aRunThatPicksNoModel_runsWithoutACredentialAndWithoutTheProvidersImage() {
        traceworks.credentials(Map.of());   // no credential of any provider
        traceworks.aiImages(Map.of("claude", "traceworks-it/not-there:1", "pi", "traceworks-it/not-there:1"));

        Result run = traceworks.run("ai-model-choice-none");

        assertThat(run.code()).as(run.describe()).isZero();
        RunFolder folder = traceworks.folder(run);
        assertThat(folder.status()).isEqualTo("COMPLETED");
        assertThat(folder.output("facts").strip()).isEqualTo("3 files measured");
        assertThat(folder.output("verdict")).isEqualTo("Skipped (no model: the model choice judge picked none)");
        assertThat(folder.output("who").strip()).isEqualTo("judge=none provider=[] model=[]\n"
                + "Skipped (no model: the model choice judge picked none)");
        JsonNode judge = folder.only("run.started").path("model_choices").path("judge");
        assertThat(judge.toString()).isEqualTo("{\"option\":\"none\",\"default\":true,\"no_model\":true}");
        assertThat(folder.only("run.started").path("images")).as("the images the run needs, and no provider's")
                .extracting(image -> image.path("reference").asText()).containsExactly("shell");
        assertThat(folder.events("ai.request")).as("no model was asked").isEmpty();
        assertThat(folder.events("step.command")).as("the two shell steps, each in a container").hasSize(2);
        assertThat(folder.stepStatus("verdict")).isEqualTo("SKIPPED");
        assertThat(run.out()).contains("skipped: the model choice judge picked none, which names no model");
        Result show = traceworks.exec("show", folder.id(), "--outputs");
        assertThat(show.out()).contains("Model     judge = none (the default): no model",
                "skipped: the model choice judge picked none, which names no model");
        assertThat(folder.html()).contains("none (the default): no model",
                "status <strong>SKIPPED</strong>: the model choice judge picked none, which names no model");

        // The build for the defaults is the build for this run: the shell image, which the suite has built
        Result build = traceworks.exec("images", "build", traceworks.packageDir("ai-model-choice-none").toString());
        assertThat(build.code()).as(build.describe()).isZero();
        assertThat(build.out()).matches("built traceworks/shell:[0-9a-f]{12}\\R");
        Result noOption = traceworks.exec("images", "build",
                traceworks.packageDir("ai-model-choice-none").toString(), "--input", "judge=opus");
        assertThat(noOption.code()).as(noOption.describe()).isEqualTo(6);
        assertThat(noOption.err()).contains("The build is refused: the model choice \"judge\" has no option \"opus\"");

        Result refused = traceworks.run("ai-model-choice-none", "--input", "judge=fable");

        assertThat(refused.code()).as(refused.describe()).isEqualTo(6);
        assertThat(refused.out() + refused.err()).contains("image traceworks-it/not-there:1 is missing",
                "AI provider CLAUDE has no credential");
        assertThat(traceworks.folders()).as("the refused start left no run").hasSize(1);

        // With the fake CLI's image and a credential the same package runs its AI step, as any model choice does
        ItEnvironment environment = traceworks.environment();
        traceworks.aiImages(Map.of("claude", environment.fakeImage("claude"), "pi", environment.fakeImage("pi")));
        traceworks.credentials(Map.of("ANTHROPIC_API_KEY", FAKE_KEY));
        Result judged = traceworks.run("ai-model-choice-none", "--input", "judge=fable");

        assertThat(judged.code()).as(judged.describe()).isZero();
        RunFolder fable = traceworks.folder(judged);
        assertThat(fable.output("verdict")).startsWith("fake-claude answered").contains("claude-fable-5-2");
        assertThat(fable.only("run.started").path("model_choices").path("judge").toString()).isEqualTo(
                "{\"option\":\"fable\",\"default\":false,\"provider\":\"CLAUDE\",\"model\":\"claude-fable-5-2\"}");
        assertThat(fable.only("run.started").path("images")).as("a run with a model lists every built-in image")
                .extracting(image -> image.path("reference").asText())
                .containsExactly("shell", "claude", "pi", "egress");
        Result diff = traceworks.exec("diff", folder.id(), fable.id());
        assertThat(diff.code()).as(diff.describe()).isEqualTo(11);
        assertThat(diff.out()).contains("the model choice judge differs: none (the default): no model in run A,"
                + " fable (picked): CLAUDE claude-fable-5-2 in run B");
    }

    /**
     * A choice of a child workflow (package {@code combo-model-choice}; docs/cli.md, "Model choices"): the parent
     * declares none, and the input of the run picks the option of the child its {@code sub-workflow} starts. The
     * start check follows the pick into the child: it asks for the credential of the picked option's provider.
     */
    @Test
    void aModelChoiceInAChild_isPickedByTheParentsInput() {
        // The sandbox holds ANTHROPIC_API_KEY only. A start check that judged the child by its default option
        // would let this run start, and its step would fail later
        Result refused = traceworks.run("combo-model-choice", "--input", "judge=astra");
        assertThat(refused.code()).as(refused.describe()).isEqualTo(6);
        assertThat(refused.out() + refused.err()).contains(
                "AI provider PI has no credential for the model openai/gpt-6-astra", "OPENAI_API_KEY");
        assertThat(traceworks.folders()).as("the start check refused before a run existed").isEmpty();

        traceworks.credentials(Map.of("OPENAI_API_KEY", OPENAI_FAKE));   // and no Anthropic key: Claude is not asked
        Result run = traceworks.run("combo-model-choice", "--input", "judge=astra");

        assertThat(run.code()).as(run.describe()).isZero();
        RunFolder folder = traceworks.folder(run);
        // The child's call went to the fake Pi with the picked model: a child that ignored its parent's input would
        // answer as the fake Claude, with the default's model
        assertThat(folder.output("judged")).startsWith("fake-pi answered").contains("gpt-6-astra");
        String child = folder.metadata("judged").path("subRunId").asText();
        JsonNode request = folder.eventsOf(child, "ai.request").getFirst();
        assertThat(request.path("provider").asText()).isEqualTo("PI");
        assertThat(request.path("model").asText()).isEqualTo("openai/gpt-6-astra");
        for (JsonNode command : folder.events("step.command")) {
            assertThat(command.path("image").asText("")).as("no command of the run ran in Claude's image")
                    .doesNotContain("claude");
        }
        // The pick of a child stands in no run.started: the parent declares no choice, and a child run has none
        assertThat(folder.only("run.started").path("model_choices").path("judge").isMissingNode()).isTrue();
    }
}
