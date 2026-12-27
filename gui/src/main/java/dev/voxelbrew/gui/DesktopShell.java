package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import java.util.List;

/** Publishes application shortcuts to the host desktop. */
interface DesktopShell {
    DesktopShell NONE = translations -> {};

    static DesktopShell forLauncher() {
        return forLauncher(
                System.getProperty("os.name"),
                System.getProperty("jpackage.app-path"),
                System.getProperty("voxelbrew.windows.appId"));
    }

    static DesktopShell forLauncher(String os, String launcher, String appId) {
        if (!os.startsWith("Windows") || launcher == null || appId == null) return NONE;
        return WindowsJumpList.install(launcher, appId);
    }

    void refresh(TranslationService translations);

    default List<String> launchArguments(List<String> arguments) {
        return arguments;
    }
}
