package traceworks.cli.main;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import traceworks.adapters.images.BuiltInImages;
import traceworks.cli.RuntimeSource;
import traceworks.core.app.Images;
import traceworks.core.testing.FakeContainerRuntime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code traceworks images build <package>} builds for the run the operator names (docs/cli.md, "images"): without
 * anything the run in which every model choice takes its default, with {@code --input <choice>=<option>} the run
 * that picks so, and with {@code --every-option} every run the package allows. The start check of a run names the
 * build for its picks.
 *
 * <p>With a fake container runtime: nothing is built, and the lines say what would be.
 */
class ImagesBuildByPickCliTest {

    /** No model by default; {@code fable} through Claude. */
    private static final String OPTIONAL = """
            "requires":["ai.model_choice"],
            "model_choices":{"judge":{"default":"none","options":{
              "none":{"no_model":true},
              "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"}}}},""";

    /** {@code fable} through Claude by default; {@code astra} through Pi. */
    private static final String TWO_PROVIDERS = """
            "requires":["ai.model_choice"],
            "model_choices":{"judge":{"default":"fable","options":{
              "fable":{"provider":"CLAUDE","model":"claude-fable-5-2"},
              "astra":{"provider":"PI","model":"openai/gpt-6-astra"}}}},""";

    private static final String BLOCKS = """
            {"type":"shell","name":"before","config":{"command":"echo before"}},
            {"type":"simple","name":"verdict","config":{"command":"Judge it.","model_choice":"judge"}}""";

    @TempDir
    Path temp;
    private Path home;
    private Path work;
    private final FakeContainerRuntime runtime = new FakeContainerRuntime();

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
                RuntimeSource.of(runtime));
        return new Result(code, traceworks.cli.Unbroken.of(out.toString(StandardCharsets.UTF_8)),
                traceworks.cli.Unbroken.of(err.toString(StandardCharsets.UTF_8)));
    }

    private Path workflow(String dir, String top) throws IOException {
        Path at = Files.createDirectories(temp.resolve(dir));
        Files.writeString(at.resolve("workflow.json"), "{\"id\":\"" + dir + "\",\"name\":\"" + dir + "\"," + top
                + "\"blocks\":[" + BLOCKS + "]}");
        return at;
    }

    private static String tag(String name) {
        return Images.builtInTag(new BuiltInImages().all().stream().filter(image -> image.name().equals(name))
                .findFirst().orElseThrow());
    }

    private static String built(String... names) {
        StringBuilder lines = new StringBuilder();
        for (String name : names) {
            lines.append("built ").append(tag(name)).append('\n');
        }
        return lines.toString();
    }

    @Test
    void withoutAPick_aPackageWhoseDefaultNamesNoModel_buildsNoImageOfAProvider() throws IOException {
        Result build = exec("images", "build", workflow("optional", OPTIONAL).toString());

        assertThat(build.code()).as(build.err()).isZero();
        assertThat(build.out()).isEqualTo(built("shell"));
    }

    @Test
    void withoutAPick_theImageOfAProviderThatOnlyAnotherOptionNames_isNotBuilt() throws IOException {
        Result build = exec("images", "build", workflow("two", TWO_PROVIDERS).toString());

        assertThat(build.code()).as(build.err()).isZero();
        assertThat(build.out()).isEqualTo(built("shell", "claude", "egress"));
    }

    /** The pick is named as {@code run} takes it. */
    @Test
    void withAnInput_buildsForTheRunThatPicksSo() throws IOException {
        Result fable = exec("images", "build", workflow("optional", OPTIONAL).toString(), "--input", "judge=fable");
        Result astra = exec("images", "build", workflow("two", TWO_PROVIDERS).toString(), "--input", "judge=astra");

        assertThat(fable.code()).as(fable.err()).isZero();
        assertThat(fable.out()).isEqualTo(built("shell", "claude", "egress"));
        assertThat(astra.code()).as(astra.err()).isZero();
        assertThat(astra.out()).isEqualTo(built("shell", "pi", "egress"));
    }

    @Test
    void withEveryOption_buildsForEveryOptionOfEveryChoice() throws IOException {
        Result optional = exec("images", "build", workflow("optional", OPTIONAL).toString(), "--every-option");
        Result two = exec("images", "build", workflow("two", TWO_PROVIDERS).toString(), "--every-option");

        assertThat(optional.code()).as(optional.err()).isZero();
        assertThat(optional.out()).isEqualTo(built("shell", "claude", "egress"));
        assertThat(two.code()).as(two.err()).isZero();
        assertThat(two.out()).isEqualTo(built("shell", "claude", "pi", "egress"));
    }

    /** As {@code run} refuses it: exit 6, the options there are, and nothing is built. */
    @Test
    void aValueThatIsNoOption_isRefused_asARunRefusesIt() throws IOException {
        Path pkg = workflow("optional", OPTIONAL);

        Result build = exec("images", "build", pkg.toString(), "--input", "judge=opus");
        Result run = exec("run", pkg.toString(), "--input", "judge=opus", "--no-input");

        String why = "the model choice \"judge\" has no option \"opus\": the input judge picks one of none, fable (the"
                + " default is none)";
        assertThat(build.code()).isEqualTo(6);
        assertThat(build.err()).isEqualTo("traceworks: The build is refused: " + why + "\n");
        assertThat(build.out()).isEmpty();
        assertThat(run.code()).isEqualTo(6);
        assertThat(run.err()).contains("The run is refused: " + why);
        assertThat(runtime.built()).isEmpty();
    }

    @Test
    void anInputThatNamesNoModelChoice_isRefused() throws IOException {
        Result build = exec("images", "build", workflow("optional", OPTIONAL).toString(), "--input", "jugde=fable");

        assertThat(build.code()).isEqualTo(6);
        assertThat(build.err()).isEqualTo("traceworks: The build is refused: the input jugde names no model choice of"
                + " the package: its model choices are judge\n");
        assertThat(runtime.built()).isEmpty();
    }

    @Test
    void aPickWithoutAPackage_aPickBesideEveryOption_andAnInputWithoutAValue_areUsageErrors() throws IOException {
        String pkg = workflow("optional", OPTIONAL).toString();

        Result noPackage = exec("images", "build", "--input", "judge=fable");
        Result everyWithoutPackage = exec("images", "build", "--every-option");
        Result both = exec("images", "build", pkg, "--input", "judge=fable", "--every-option");
        Result noValue = exec("images", "build", pkg, "--input", "judge");

        assertThat(noPackage.code()).isEqualTo(2);
        assertThat(noPackage.err()).contains("--input picks an option of a model choice of a package: name the"
                + " package, 'images build <package> --input judge=fable'");
        assertThat(everyWithoutPackage.code()).isEqualTo(2);
        assertThat(everyWithoutPackage.err()).contains("--every-option is for the model choices of a package: name"
                + " the package; 'images build' alone builds every built-in image");
        assertThat(both.code()).isEqualTo(2);
        assertThat(both.err()).contains("--every-option builds for every option, so it takes no --input");
        assertThat(noValue.code()).isEqualTo(2);
        assertThat(noValue.err()).contains("--input takes NAME=VALUE, got 'judge'");
        assertThat(runtime.built()).isEmpty();
    }

    /** A run that lacks the image of the provider it picked is told the build for that pick. */
    @Test
    void theStartCheck_namesTheBuildForThePickOfTheRun() throws IOException {
        Path pkg = workflow("optional", OPTIONAL);
        runtime.present(tag("shell"), "sha256:" + "5".repeat(64));

        Result run = exec("run", pkg.toString(), "--input", "judge=fable", "--no-input");

        assertThat(run.code()).isEqualTo(6);
        assertThat(run.err()).contains("image " + tag("claude") + " is missing: run 'traceworks images build " + pkg
                + " --input judge=fable'", "image " + tag("egress") + " is missing: run 'traceworks images build "
                + pkg + " --input judge=fable'");
    }
}
