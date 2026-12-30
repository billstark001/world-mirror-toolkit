package dev.worldmirror.toolkit.cli;

import dev.worldmirror.toolkit.dh.DhPosition;
import dev.worldmirror.toolkit.dh.DhReport;
import dev.worldmirror.toolkit.dh.DhTools;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "dh", mixinStandardHelpOptions = true,
        description = "Inspect Distant Horizons in closed local saves or prepare an isolated test.",
        subcommands = {DhCommand.Inspect.class, DhCommand.Prepare.class, DhCommand.Compare.class})
final class DhCommand implements Runnable {
    @Spec CommandSpec spec;
    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    abstract static class Read implements Callable<Integer> {
        @Option(names = "--world", required = true, description = "Closed source world folder") Path world;
        @Option(names = "--at", description = "One FullData key in database units: detail,x,z") String at;
        @Option(names = "--json",
                description = "Include block references, sample rows and stage counts in JSON")
        boolean json;
        @Spec CommandSpec spec;

        abstract DhReport read(DhPosition position) throws IOException;

        @Override
        public Integer call() throws IOException {
            DhReport report = read(at == null ? null : DhPosition.parse(at));
            spec.commandLine().getOut().println(json ? report.json() : report.text());
            return report.hasErrors() ? 1 : 0;
        }
    }

    @Command(name = "inspect", mixinStandardHelpOptions = true,
            description = "Read DH coverage, used terrain and generation stages.")
    static final class Inspect extends Read {
        @Option(names = "--dimension", description = "Namespaced key. Defaults to all discovered dimensions.")
        String dimension;
        @Override
        DhReport read(DhPosition position) throws IOException {
            return DhTools.inspect(world, dimension, position);
        }
    }

    @Command(name = "compare", mixinStandardHelpOptions = true,
            description = "Compare matching coordinates after running DH in a separate game directory.")
    static final class Compare extends Read {
        @Option(names = "--copy", required = true, description = "Closed test world folder") Path copy;
        @Option(names = "--dimension", required = true, description = "Namespaced dimension key")
        String dimension;
        @Override
        DhReport read(DhPosition position) throws IOException {
            return DhTools.compare(world, copy, dimension, position);
        }
    }

    @Command(name = "prepare", mixinStandardHelpOptions = true,
            description =
                    "Copy a closed save into a new game directory. Archive the selected cache outside the playable copy.")
    static final class Prepare implements Callable<Integer> {
        @Option(names = "--world", required = true, description = "Closed source world folder") Path world;
        @Option(names = "--instance", required = true,
                description = "New, separate game directory with an existing parent")
        Path instance;
        @Option(names = "--dimension", required = true, description = "One namespaced dimension key")
        String dimension;
        @Spec CommandSpec spec;
        @Override
        public Integer call() throws IOException {
            var target = DhTools.prepare(world, instance, dimension);
            spec.commandLine().getOut().println("Prepared " + target + ". Baseline preserved under "
                    + instance.resolve("dh-baseline")
                    + ". Run DH in that separate instance and close the world before comparing.");
            return 0;
        }
    }
}
