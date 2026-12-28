package dev.voxelbrew.gui;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.util.di.ApplicationModule;
import dev.voxelbrew.util.update.ApplicationImage;
import java.nio.file.Path;
import javafx.application.Application;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.stage.Screen;
import javafx.stage.Stage;

@lombok.extern.slf4j.Slf4j
public final class WorkbenchApplication extends Application {
    private ApplicationModule application;
    private WorkbenchStartup startup;
    private Workbench workbench;

    static Workbench openWindow(Stage stage, Path plugins, Path open) throws java.io.IOException {
        return openWindow(stage, plugins, open, ApplicationModule.system(ApplicationImage.Component.GUI));
    }

    private static Workbench openWindow(Stage stage, Path plugins, Path open, ApplicationModule application)
            throws java.io.IOException {
        var workbench = Workbench.create(stage, plugins, application, new FileIoModule());
        var screen = Screen.getPrimary().getVisualBounds();
        stage.setScene(
                workbench.createScene(Math.min(1400, screen.getWidth() - 60), Math.min(900, screen.getHeight() - 80)));
        stage.setMinWidth(Math.min(1100, screen.getWidth() - 60));
        stage.setMinHeight(Math.min(700, screen.getHeight() - 80));
        stage.show();
        log.info("Workbench window opened with plugin directory {}", plugins);
        if (open != null) workbench.openWithRecovery(open);
        stage.setOnHidden(event -> workbench.close());
        return workbench;
    }

    static void checkForUpdates(Stage stage, Workbench workbench, ApplicationModule application) {
        var lookup = new UpdateCheck(application.updates(), application.configuration());
        lookup.setOnSucceeded(event -> {
            var checked = lookup.getValue();
            var result = checked.selection();
            if (result.available()
                    && result.installable()
                    && stage.isShowing()
                    && UpdateDialog.showAvailable(
                            stage,
                            application.translations(),
                            checked.service().currentVersion(),
                            result.release().version())
                    && stage.isShowing()) {
                workbench.openUpdates(lookup);
            }
        });
        lookup.setOnFailed(event -> log.warn("Startup update check failed", lookup.getException()));
        WindowResources.commonExecutor().execute(lookup);
    }

    @Override
    public void init() {
        application = ApplicationModule.system(ApplicationImage.Component.GUI);
        var shell = DesktopShell.forLauncher();
        startup = WorkbenchStartup.parse(
                shell.launchArguments(getParameters().getRaw()),
                application.configuration().pluginsFolder(),
                Path.of(System.getProperty("voxelbrew.smoke.output", "build/gui-smoke.png")));
        shell.refresh(application.translations());
    }

    @Override
    public void start(Stage stage) throws java.io.IOException {
        var translations = application.translations();
        if (!Platform.isSupported(ConditionalFeature.SCENE3D)) {
            throw new IllegalStateException(translations.translate("graphics.unavailable"));
        }
        boolean picker = startup.action() == WorkbenchStartup.Action.OPEN_DIALOG;
        if (picker) {
            // Closing the picker must not trigger implicit exit while the workbench is being opened.
            Platform.setImplicitExit(false);
        }
        try {
            var request = startup.windowRequest(
                    () -> FileDialog.chooseProject(translations, new RecentFiles(application.configuration()).paths()));
            if (request.isEmpty()) {
                Platform.exit();
                return;
            }
            var window = request.orElseThrow();
            workbench = openWindow(stage, startup.plugins(), window.project(), application);
            if (window.recoverUntitled()) workbench.openWithRecovery(null);
        } finally {
            if (picker) Platform.setImplicitExit(true);
        }
        enableFinderOpen(stage, startup.plugins());
        workbench.startMcpIfConfigured();
        checkForUpdates(stage, workbench, application);
        if (startup.action() == WorkbenchStartup.Action.SMOKE_TEST) {
            var controller = workbench.controller();
            controller.add(new Feature.Sketch(
                    "plate", "plate.profile", new Feature.Plane("origin-xy", 0), new Feature.Rectangle(0, 0, 60, 40)));
            controller.add(new Feature.Extrude("thickness", new Feature.ProfileRef("plate", "plate.profile"), 8));
            controller.add(new Feature.Sketch(
                    "hole", "hole.profile", new Feature.Plane("origin-xy", 0), new Feature.Circle(10, 10, 4)));
            controller.add(new Feature.ThroughCut(
                    "cut", new Feature.ProfileRef("hole", "hole.profile"), new Feature.BodyRef("thickness", "body")));
            PackageSmoke.verify(workbench, stage, startup.smokeOutput());
        }
    }

    private void enableFinderOpen(Stage stage, Path plugins) {
        if (!System.getProperty("os.name").startsWith("Mac")) return;
        MacDocumentEvents.install(path -> {
            var controller = workbench.controller();
            if (stage.isShowing() && controller.path() == null && !controller.dirty() && !controller.ioBusy()) {
                controller.open(path).exceptionally(failure -> null);
                stage.toFront();
            } else {
                try {
                    openWindow(new Stage(), plugins, path);
                } catch (java.io.IOException failure) {
                    log.error("Cannot open window for {}", path, failure);
                }
            }
        });
    }

    @Override
    public void stop() {
        log.info("Closing workbench application");
        if (workbench != null) workbench.close();
    }
}
