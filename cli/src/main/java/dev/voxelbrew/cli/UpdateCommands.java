package dev.voxelbrew.cli;

import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.util.update.*;
import java.util.concurrent.Callable;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Explicit public app-image updates, shared with the desktop frontend. */
final class UpdateCommands {
    static final class Selector {
        @Option(names = "--version", description = "Select a published A.B.C release (allows downgrade)")
        String version;

        @Option(names = "--patch", description = "Allow updates within the installed minor version")
        boolean patch;

        @Option(names = "--minor", description = "Allow minor and patch updates within the installed major version")
        boolean minor;

        @Option(names = "--major", description = "Allow all newer releases, including major upgrades")
        boolean major;

        UpdateService.Request request(boolean force) {
            if (version != null) return new UpdateService.Request(ReleaseVersion.release(version), force);
            return new UpdateService.Request(null, force, patch ? UpdateLevel.PATCH : level());
        }

        private UpdateLevel level() {
            return major ? UpdateLevel.MAJOR : UpdateLevel.MINOR;
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    abstract static class Options implements Callable<Integer> {
        final UpdateServiceFactory updates;
        final UserConfigService configuration;

        @Option(
                names = {"-h", "--help"},
                usageHelp = true,
                description = "Show this help message and exit")
        boolean help;

        @ArgGroup
        Selector selector;

        @Option(names = "--force", description = "Reinstall the selected version even if already current")
        boolean force;

        @Spec
        CommandSpec spec;

        int execute(boolean checkOnly) throws Exception {
            var request = selector == null
                    ? new UpdateService.Request(null, force, UpdateLevel.load(configuration))
                    : selector.request(force);
            var service = updates.create();
            var cancellation = new UpdateCancellation();
            var result = service.check(request, cancellation);
            spec.commandLine().getOut().println(result.message());
            if (checkOnly || !result.available()) return 0;
            try (var prepared = service.prepare(
                    result, cancellation, text -> spec.commandLine().getErr().println(text))) {
                prepared.handOff();
                spec.commandLine()
                        .getOut()
                        .println("Update scheduled after exit. Close other instances, then reopen VoxelBrewCLI.");
                spec.commandLine().getOut().println("Status: " + prepared.statusFile());
                spec.commandLine().getOut().println("Log: " + prepared.logFile());
            }
            return 0;
        }
    }

    @Command(
            name = "update",
            subcommands = Check.class,
            description =
                    "Download and install a verified public application update after exit (no GitHub login required)",
            footer = "Uses the saved update level by default. Example: settings update --patch")
    static final class Update extends Options {

        Update(UpdateServiceFactory updates, UserConfigService configuration) {
            super(updates, configuration);
        }

        @Override
        public Integer call() throws Exception {
            return execute(false);
        }
    }

    @Command(
            name = "check",
            description = "Check releases without downloading or replacing files",
            footer = "Uses the saved update level by default. Example: settings update check --major")
    static final class Check extends Options {

        Check(UpdateServiceFactory updates, UserConfigService configuration) {
            super(updates, configuration);
        }

        @Override
        public Integer call() throws Exception {
            return execute(true);
        }
    }

    static void register(CommandLine root) {
        root.addSubcommand("update", Update.class);
    }

    private UpdateCommands() {}
}
