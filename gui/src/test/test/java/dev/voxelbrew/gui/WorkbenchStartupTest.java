package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WorkbenchStartupTest {
    private static final Path PROJECT = Path.of("Mécanique 日本", "Pièce.VXB");
    private static final Path PLUGINS = Path.of("default plugins");
    private static final Path SCREENSHOT = Path.of("default screenshot.png");

    private static WorkbenchStartup parse(String... args) {
        return WorkbenchStartup.parse(List.of(args), PLUGINS, SCREENSHOT);
    }

    private static Optional<Path> unexpectedPicker() {
        throw new AssertionError("This action must not show the project picker");
    }

    @Test
    void normalStartupRequestsUntitledRecoveryButNewProjectStartsBlank() {
        assertThat(parse().windowRequest(WorkbenchStartupTest::unexpectedPicker))
                .contains(new WorkbenchStartup.WindowRequest(null, true));
        assertThat(parse("--new-project").windowRequest(WorkbenchStartupTest::unexpectedPicker))
                .contains(new WorkbenchStartup.WindowRequest(null, false));
    }

    @Test
    void bothFileArgumentFormsRequestTheSameProjectWithRecovery() {
        var positional = parse(PROJECT.toString(), "--plugin-dir", "trusted plugins");
        var named = parse("--plugin-dir", "trusted plugins", "--open", PROJECT.toString());
        assertThat(positional).isEqualTo(named);
        assertThat(named.plugins()).isEqualTo(Path.of("trusted plugins"));
        assertThat(named.windowRequest(WorkbenchStartupTest::unexpectedPicker))
                .contains(new WorkbenchStartup.WindowRequest(PROJECT, false));
    }

    @Test
    void openDialogOnlyRequestsAWindowWhenAFileIsSelected() {
        var startup = parse("--open-dialog");
        assertThat(startup.windowRequest(() -> Optional.of(PROJECT)))
                .contains(new WorkbenchStartup.WindowRequest(PROJECT, false));
        assertThat(startup.windowRequest(Optional::empty)).isEmpty();
    }

    @Test
    void preservesSmokeTestAndOutputOverride() {
        var smoke = parse("--smoke-output", "some output.png", "--smoke-test");
        assertThat(smoke.action()).isEqualTo(WorkbenchStartup.Action.SMOKE_TEST);
        assertThat(smoke.smokeOutput()).isEqualTo(Path.of("some output.png"));
        assertThat(smoke.windowRequest(WorkbenchStartupTest::unexpectedPicker))
                .contains(new WorkbenchStartup.WindowRequest(null, false));
        assertThat(parse().smokeOutput()).isEqualTo(SCREENSHOT);
    }

    @Test
    void refusesConflictingActionsAndMissingValues() {
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--new-project", "--open-dialog"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--smoke-test", PROJECT.toString()));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--open", PROJECT.toString(), "--new-project"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--open-dialog", "--open-dialog"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--open"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--plugin-dir", "--new-project"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("--smoke-output"));
    }
}
