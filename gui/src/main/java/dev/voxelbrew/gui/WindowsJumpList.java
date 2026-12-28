package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
final class WindowsJumpList implements DesktopShell {
    private final Path launcher;
    private final Path directory;
    private final String appId;

    record Link(String title, String argument) {}

    static DesktopShell install(String launcherPath, String appId) {
        try {
            var launcher = Path.of(launcherPath).toAbsolutePath().normalize();
            var directory = launcher.getParent();
            if (directory == null) return DesktopShell.NONE;
            var library = directory.resolve("app/native/voxelbrew_shell.dll");
            System.load(library.toString());
            int result = setProcessAppId(appId);
            if (result >= 0) return new WindowsJumpList(launcher, directory, appId);
            log.warn("Cannot set Windows AppUserModelID (HRESULT 0x{})", Integer.toHexString(result));
        } catch (RuntimeException | LinkageError failure) {
            log.warn("Windows taskbar integration is unavailable", failure);
        }
        return DesktopShell.NONE;
    }

    static List<Link> links(Function<String, String> translate) {
        return List.of(WorkbenchStartup.Action.NEW_PROJECT, WorkbenchStartup.Action.OPEN_DIALOG).stream()
                .map(action -> new Link(translate.apply(action.titleKey()), action.argument()))
                .toList();
    }

    private static native int setProcessAppId(String appId);

    private static native String[] commandLineArguments();

    private static native int publish(
            String appId, String launcher, String directory, String[] titles, String[] arguments);

    @Override
    public List<String> launchArguments(List<String> arguments) {
        if (arguments.isEmpty()) return arguments;
        try {
            // JDK 21's packaged launcher can lose characters outside the Windows code page.
            var wideArguments = commandLineArguments();
            if (wideArguments != null && wideArguments.length == arguments.size()) return List.of(wideArguments);
        } catch (RuntimeException | LinkageError failure) {
            log.warn("Cannot read the Windows launcher command line", failure);
        }
        return arguments;
    }

    @Override
    public void refresh(TranslationService translations) {
        try {
            var links = links(translations::translate);
            int result = publish(
                    appId,
                    launcher.toString(),
                    directory.toString(),
                    links.stream().map(Link::title).toArray(String[]::new),
                    links.stream().map(Link::argument).toArray(String[]::new));
            if (result < 0) log.warn("Cannot refresh Windows Jump List (HRESULT 0x{})", Integer.toHexString(result));
        } catch (RuntimeException | LinkageError failure) {
            log.warn("Cannot refresh Windows Jump List", failure);
        }
    }
}
