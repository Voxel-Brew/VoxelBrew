package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Locale;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WindowsJumpListTest {
    private static final String APP_ID = "dev.voxelbrew.gui";

    @Test
    void publishesLocalizedTitlesWithArgumentsUnderstoodByStartup() {
        var german = ResourceBundle.getBundle("dev.voxelbrew.util.i18n.messages", Locale.GERMAN);
        var links = WindowsJumpList.links(german::getString);
        assertThat(links)
                .containsExactly(
                        new WindowsJumpList.Link("Neues Projekt", "--new-project"),
                        new WindowsJumpList.Link("Projekt öffnen…", "--open-dialog"));
        assertThat(links.stream()
                        .map(link -> WorkbenchStartup.parse(java.util.List.of(link.argument()), null, null)
                                .action()))
                .containsExactly(WorkbenchStartup.Action.NEW_PROJECT, WorkbenchStartup.Action.OPEN_DIALOG);
    }

    @Test
    void fallsBackOutsidePackagedWindowsAndWhenTheBridgeIsUnavailable(@TempDir Path temp) {
        String launcher =
                temp.resolve("Installé avec espaces").resolve("VoxelBrew.exe").toString();
        assertThat(DesktopShell.forLauncher("Mac OS X", launcher, APP_ID)).isSameAs(DesktopShell.NONE);
        assertThat(DesktopShell.forLauncher("Linux", launcher, APP_ID)).isSameAs(DesktopShell.NONE);
        assertThat(DesktopShell.forLauncher("Windows 11", null, APP_ID)).isSameAs(DesktopShell.NONE);
        assertThat(DesktopShell.forLauncher("Windows 11", launcher, APP_ID)).isSameAs(DesktopShell.NONE);
    }
}
