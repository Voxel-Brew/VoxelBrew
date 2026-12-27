package dev.voxelbrew.gui;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

record WorkbenchStartup(Action action, Path project, Path plugins, Path smokeOutput) {
    private static final String USAGE =
            "Usage: gui [design.vxb | --open design.vxb | --new-project | --open-dialog | --smoke-test]"
                    + " [--plugin-dir directory] [--smoke-output screenshot.png]";

    enum Action {
        NORMAL,
        OPEN_PROJECT,
        NEW_PROJECT("--new-project", "shell.newProject"),
        OPEN_DIALOG("--open-dialog", "shell.openProject"),
        SMOKE_TEST;

        private final String argument;
        private final String titleKey;

        Action() {
            this(null, null);
        }

        Action(String argument, String titleKey) {
            this.argument = argument;
            this.titleKey = titleKey;
        }

        String argument() {
            return argument;
        }

        String titleKey() {
            return titleKey;
        }
    }

    record WindowRequest(Path project, boolean recoverUntitled) {}

    static WorkbenchStartup parse(List<String> args, Path defaultPlugins, Path defaultSmokeOutput) {
        var action = Action.NORMAL;
        Path project = null;
        Path plugins = defaultPlugins;
        Path smokeOutput = defaultSmokeOutput;
        for (int i = 0; i < args.size(); i++) {
            String argument = args.get(i);
            if (argument.equals("--plugin-dir")) {
                plugins = pathArgument(args, ++i);
                continue;
            }
            if (argument.equals("--smoke-output")) {
                smokeOutput = pathArgument(args, ++i);
                continue;
            }
            if (action != Action.NORMAL) throw new IllegalArgumentException("Conflicting startup actions. " + USAGE);
            if (argument.equals(Action.NEW_PROJECT.argument())) {
                action = Action.NEW_PROJECT;
            } else if (argument.equals(Action.OPEN_DIALOG.argument())) {
                action = Action.OPEN_DIALOG;
            } else if (argument.equals("--smoke-test")) {
                action = Action.SMOKE_TEST;
            } else if (argument.equals("--open")) {
                action = Action.OPEN_PROJECT;
                project = pathArgument(args, ++i);
            } else if (argument.toLowerCase(Locale.ROOT).endsWith(".vxb")) {
                action = Action.OPEN_PROJECT;
                project = Path.of(argument);
            } else {
                throw new IllegalArgumentException(USAGE);
            }
        }
        return new WorkbenchStartup(action, project, plugins, smokeOutput);
    }

    private static Path pathArgument(List<String> args, int index) {
        if (index >= args.size() || args.get(index).isEmpty() || args.get(index).startsWith("--")) {
            throw new IllegalArgumentException(USAGE);
        }
        return Path.of(args.get(index));
    }

    Optional<WindowRequest> windowRequest(Supplier<Optional<Path>> chooseProject) {
        return switch (action) {
            case NORMAL -> Optional.of(new WindowRequest(null, true));
            case OPEN_PROJECT -> Optional.of(new WindowRequest(project, false));
            case NEW_PROJECT, SMOKE_TEST -> Optional.of(new WindowRequest(null, false));
            case OPEN_DIALOG -> chooseProject.get().map(path -> new WindowRequest(path, false));
        };
    }
}
