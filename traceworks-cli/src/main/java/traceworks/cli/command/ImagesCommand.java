package traceworks.cli.command;

import traceworks.cli.Args.Parsed;
import traceworks.cli.Args.Spec;
import traceworks.cli.Command;
import traceworks.cli.Context;
import traceworks.cli.ExitCodes;
import traceworks.cli.TerminalText;
import traceworks.cli.UsageException;
import traceworks.core.app.Images;
import traceworks.core.util.Message;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@code traceworks images build [<package>] [--input K=V]... [--every-option]}: builds the built-in images, or
 * those a run of a package uses and the package's own. Of a package with a model choice it builds for the run in
 * which every choice takes its default; {@code --input <choice>=<option>} names another pick, as for {@code run},
 * and {@code --every-option} builds for every option of every choice. One line per image built or pulled on
 * standard output, one per failure on standard error; a failure does not stop the other images, and exits 6.
 */
public final class ImagesCommand implements Command {

    private static final Spec SPEC = Spec.of("images", "Builds the images steps run in: 'images build [<package>]'.",
            "build [<package>]")
            .repeated("input", "K=V", "with a package: build for the run that picks this option of a model choice,"
                    + " as 'run' takes it (repeatable; default: every choice at its default)")
            .flag(Images.EVERY_OPTION, "with a package: build for every option of every model choice")
            .positionals(1, 2);

    @Override
    public Spec spec() {
        return SPEC;
    }

    @Override
    public int run(Context context, Parsed args) {
        List<String> words = args.positionals();
        if (!words.getFirst().equals("build")) {
            throw new UsageException(Message.of("unknown images command '", Message.typed(words.getFirst()),
                    "'; the command is 'build'"));
        }
        Path pkg = null;
        if (words.size() > 1) {
            pkg = context.resolve(words.get(1));
            if (!Files.exists(pkg)) {
                throw new UsageException(Message.of("no such package: ", Message.typed(pkg)));
            }
        }
        Map<String, String> picks = RunCommand.inputs(args);
        boolean everyOption = args.has(Images.EVERY_OPTION);
        if (everyOption && !picks.isEmpty()) {
            throw new UsageException(Message.of("--" + Images.EVERY_OPTION + " builds for every option, so it takes"
                    + " no --input"));
        }
        if (pkg == null && !picks.isEmpty()) {
            throw new UsageException(Message.of("--input picks an option of a model choice of a package: name the"
                    + " package, 'images build <package> --input ", Message.typed(args.options("input").getFirst()),
                    "'"));
        }
        if (pkg == null && everyOption) {
            throw new UsageException(Message.of("--" + Images.EVERY_OPTION + " is for the model choices of a"
                    + " package: name the package; 'images build' alone builds every built-in image"));
        }
        if (pkg != null) {
            // Before a container runtime is looked for: a sealed package that changed is refused wherever it is asked
            context.seals().admitBuild(pkg);
        }
        Images.Built built = everyOption ? context.images().buildForEveryOption(pkg)
                : context.images().build(pkg, picks);
        if (built.lines().isEmpty() && built.failures().isEmpty()) {
            context.out().println("nothing to build");
        }
        // A line names the image as the package wrote it, behind what was done with it, which is Traceworks' word.
        // A line of another form is a text from outside as a whole, and marked as one that begins its line
        for (String line : built.lines()) {
            String verb = line.startsWith("built ") ? "built " : line.startsWith("pulled ") ? "pulled " : "";
            TerminalText.println(context.out(), verb, TerminalText.oneLine(line.substring(verb.length())));
        }
        built.failures().forEach(failure -> failure(context.err(), failure));
        return built.failures().isEmpty() ? ExitCodes.OK : ExitCodes.REFUSED;
    }

    /**
     * Prints one failure. It names the image as the package wrote it and carries the runtime's output, so it may
     * have several lines: each after the first is marked, also where it is broken for the terminal's width, and
     * none of them can pass for a line of Traceworks.
     */
    private static void failure(PrintStream err, String failure) {
        List<String> lines = failure.strip().lines().toList();
        if (lines.isEmpty()) {
            return;
        }
        TerminalText.println(err, "traceworks: ", TerminalText.safe(lines.getFirst()));
        TerminalText.block("traceworks:   ", String.join("\n", lines.subList(1, lines.size())))
                .forEach(err::println);
    }
}
