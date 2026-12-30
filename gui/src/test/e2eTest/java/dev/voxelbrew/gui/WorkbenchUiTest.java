package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.parameters.*;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.api.model.sketch.SketchText;
import dev.voxelbrew.api.printer.Printer;
import dev.voxelbrew.api.printer.driver.*;
import dev.voxelbrew.engine.model.*;
import dev.voxelbrew.engine.parameters.*;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import dev.voxelbrew.engine.sketch.SketchTools;
import dev.voxelbrew.engine.sketch.Sketches;
import dev.voxelbrew.exporter.DocumentWriter;
import dev.voxelbrew.gui.gcode.GCodeEditor;
import dev.voxelbrew.importer.DocumentReader;
import dev.voxelbrew.importer.GcodeReader;
import dev.voxelbrew.printer.DefaultPrinterProfileCatalog;
import dev.voxelbrew.printer.FilePrinterStore;
import dev.voxelbrew.printer.ProfileHardware;
import dev.voxelbrew.printer.internal.FilamentRouting;
import dev.voxelbrew.printer.moonraker.MoonrakerDriverGui;
import dev.voxelbrew.slicer.SlicerInstallation;
import dev.voxelbrew.slicer.SlicerInstallationStore;
import dev.voxelbrew.slicer.prusa.PrusaSlicerBackend;
import dev.voxelbrew.util.Version;
import dev.voxelbrew.util.concurrent.SerialExecutor;
import dev.voxelbrew.util.i18n.TranslationCatalogs;
import dev.voxelbrew.util.i18n.TranslationServiceImpl;
import dev.voxelbrew.util.preferences.UserConfigServiceImpl;
import dev.voxelbrew.util.update.ReleaseVersion;
import dev.voxelbrew.util.update.UpdateLevel;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.*;
import javafx.event.EventHandler;
import javafx.geometry.Orientation;
import javafx.geometry.Point2D;
import javafx.geometry.Point3D;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.robot.Robot;
import javafx.scene.shape.Polygon;
import javafx.stage.*;
import org.fxmisc.richtext.CodeArea;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** Actual JavaFX windows, rendering, picking, keyboard input and mouse gestures on both OSes. */
@ExtendWith(UiTestShard.class)
class WorkbenchUiTest {
    private static final String CONFIG_FILE_NAME = "preferences.properties";

    private static Robot robot;

    private static Appearance.Choice originalAppearance;

    @TempDir
    Path directory;

    private Stage stage;

    private Workbench workbench;

    private UpdateFixture updates;

    private dev.voxelbrew.util.preferences.UserConfigServiceImpl configuration;

    @BeforeAll
    static void toolkit() throws Exception {
        originalAppearance = new Appearance(
                        dev.voxelbrew.util.services.Services.load(dev.voxelbrew.api.userconfig.UserConfigService.class))
                .load();
        var started = new CountDownLatch(1);
        Launcher.configureGraphics();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            started.countDown();
        });
        assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();
        fx(() -> {
            assertThat(Platform.isSupported(ConditionalFeature.SCENE3D))
                    .as("Real JavaFX 3D is required; use WSLg or Xvfb/Mesa")
                    .isTrue();
            robot = new Robot();
            return null;
        });
    }

    @AfterAll
    static void shutdown() {
        new Appearance(dev.voxelbrew.util.services.Services.load(dev.voxelbrew.api.userconfig.UserConfigService.class))
                .save(originalAppearance);
        Platform.exit();
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        if (Platform.isFxApplicationThread()) return action.call();
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(20, TimeUnit.SECONDS);
    }

    private static void awaitGCodeStyle(CodeArea area, int paragraph, String cssClass) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (fx(() -> area.getStyleOfChar(paragraph, 0).contains(cssClass))) return;
            Thread.sleep(25);
        }
        assertThat(fx(() -> area.getStyleOfChar(paragraph, 0)))
                .as("paragraph %s", paragraph)
                .contains(cssClass);
    }

    private static javafx.scene.shape.MeshView findBodyView(Node node, String id) {
        if (node instanceof javafx.scene.shape.MeshView mesh && id.equals(mesh.getId())) return mesh;
        if (node instanceof SubScene scene) return findBodyView(scene.getRoot(), id);
        if (node instanceof Parent parent) {
            for (var child : parent.getChildrenUnmodifiable()) {
                var found = findBodyView(child, id);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static MenuItem command(Workbench workbench, String id) {
        return ((MenuBar) workbench.getScene().lookup("#main-menu"))
                .getMenus().stream()
                        .flatMap(WorkbenchUiTest::menuItems)
                        .filter(item -> id.equals(item.getId()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Missing command: " + id));
    }

    private static java.util.stream.Stream<MenuItem> menuItems(Menu menu) {
        return menu.getItems().stream()
                .flatMap(item -> item instanceof Menu child
                        ? java.util.stream.Stream.concat(java.util.stream.Stream.of(item), menuItems(child))
                        : java.util.stream.Stream.of(item));
    }

    private static <T> String selectedText(ComboBox<T> choice) {
        return choice.getConverter().toString(choice.getValue());
    }

    private static boolean treeVisible(Node node) {
        for (Node current = node; current != null; current = current.getParent()) {
            if (!current.isVisible()) return false;
        }
        return true;
    }

    private static byte[] versionedDocument(DocumentProto.Document document, String version) throws Exception {
        byte[] payload =
                document.toBuilder().setApplicationVersion(version).build().toByteArray();
        return ByteBuffer.allocate(44 + payload.length)
                .put(new byte[] {'J', 'C', 'A', 'D', 13, 37, 13, 37})
                .putInt(payload.length)
                .put(MessageDigest.getInstance("SHA-256").digest(payload))
                .put(payload)
                .array();
    }

    @Test
    void gcodeEditorHighlightsEditsAndNewlyVisibleLines() throws Exception {
        ready();
        var gcode = fx(() -> {
            command(workbench, "appearance-light").fire();
            command(workbench, "gcode-editor").fire();
            return Window.getWindows().stream()
                    .filter(GCodeWindow.class::isInstance)
                    .map(GCodeWindow.class::cast)
                    .findFirst()
                    .orElseThrow();
        });
        try {
            var editor = fx(() -> (GCodeEditor) gcode.getScene().getRoot().lookup(".gcode-editor"));
            var area = fx(() -> (CodeArea) editor.lookup("#gcode-text"));
            awaitGCodeStyle(area, 4, "gcode-command-calibration");
            var artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
            var lightFill = fx(() -> {
                var node = (javafx.scene.text.Text) area.lookup(".gcode-command-calibration");
                Screenshot.save(gcode.getScene(), artifacts.resolve("gcode-editor-light.png"));
                return node.getFill();
            });
            fx(() -> {
                command(workbench, "appearance-dark").fire();
                gcode.getScene().getRoot().applyCss();
                var node = (javafx.scene.text.Text) area.lookup(".gcode-command-calibration");
                assertThat(node.getFill()).isNotEqualTo(lightFill);
                Screenshot.save(gcode.getScene(), artifacts.resolve("gcode-editor-dark.png"));
                editor.setText("G1 X12\nM109 S220\nG2 X12");
                return null;
            });
            awaitGCodeStyle(area, 0, "gcode-command-movement");
            awaitGCodeStyle(area, 1, "gcode-command-temperature");
            var untouched = fx(() -> area.getParagraph(1));
            fx(() -> {
                area.replaceText(0, 0, 0, 2, "G3");
                return null;
            });
            awaitGCodeStyle(area, 0, "gcode-command-arc");
            assertThat(fx(() -> area.getParagraph(1))).isSameAs(untouched);
            fx(() -> {
                editor.undo();
                return null;
            });
            awaitGCodeStyle(area, 0, "gcode-command-movement");
            fx(() -> {
                editor.redo();
                return null;
            });
            awaitGCodeStyle(area, 0, "gcode-command-arc");
            fx(() -> {
                area.insertText(0, "; added\n");
                return null;
            });
            awaitGCodeStyle(area, 0, "gcode-comment");
            awaitGCodeStyle(area, 1, "gcode-command-arc");

            int lines = 50_000;
            var file = directory.resolve("large.gcode");
            String toolpath = "G1 X100.25 Y-50.5 Z0.2 E1.234 F1800 ; perimeter\n".repeat(lines);
            Files.writeString(file, toolpath);
            var canceled = fx(() -> {
                var pending = editor.load(file);
                editor.setText("M83");
                return pending;
            });
            assertThat(canceled.isCancelled()).isTrue();
            fx(() -> editor.load(file)).get(20, TimeUnit.SECONDS);
            awaitGCodeStyle(area, 0, "gcode-command-movement");
            int distant = lines - 30;
            fx(() -> {
                assertThat(editor.getText()).isEqualTo(toolpath);
                assertThat(area.getStyleOfChar(distant, 0)).isEmpty();
                area.showParagraphAtTop(distant);
                editor.setEditable(false);
                assertThat(area.isEditable()).isFalse();
                return null;
            });
            awaitGCodeStyle(area, distant, "gcode-command-movement");
        } finally {
            fx(() -> {
                gcode.close();
                return null;
            });
        }
    }

    @Test
    void designerSidePanesResizeMinimizeAndReopen() throws Exception {
        ready();
        fx(() -> {
            var design = (javafx.scene.layout.BorderPane) node("#design-workspace");
            var split = (SplitPane) design.getCenter();
            var model = (javafx.scene.layout.Region) split.getItems().getFirst();
            var properties = (javafx.scene.layout.Region) split.getItems().getLast();
            var modelToggle = (ToggleButton) node("#toggle-model-pane");
            var propertiesToggle = (ToggleButton) node("#toggle-properties-pane");
            for (var toggle : List.of(modelToggle, propertiesToggle)) {
                assertThat(toggle.getParent().getParent()).isSameAs(workbench.viewport());
                assertThat(toggle.getGraphic()).isNotNull();
                assertThat(toggle.getTooltip().getText()).contains(toggle.getAccessibleText(), "Show or minimize");
            }
            var initialPositions = split.getDividerPositions();
            double modelWidth = model.getWidth();
            double propertiesWidth = properties.getWidth();
            assertThat(modelWidth).isGreaterThanOrEqualTo(model.prefWidth(-1));
            assertThat(propertiesWidth).isGreaterThanOrEqualTo(238);

            split.setDividerPositions(0, 1);
            split.layout();
            assertThat(model.getWidth()).isPositive().isLessThan(modelWidth);
            assertThat(properties.getWidth()).isPositive().isLessThan(propertiesWidth);
            split.setDividerPositions(initialPositions);
            split.layout();

            modelToggle.fire();
            split.layout();
            assertThat(model.isVisible()).isFalse();
            assertThat(model.getWidth()).isZero();
            assertThat(properties.getWidth()).isCloseTo(propertiesWidth, within(1.0));
            propertiesToggle.fire();
            split.layout();
            assertThat(properties.isVisible()).isFalse();
            assertThat(properties.getWidth()).isZero();
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "designer-side-panes-minimized.png"));

            modelToggle.fire();
            propertiesToggle.fire();
            split.layout();
            assertThat(model.isVisible()).isTrue();
            assertThat(properties.isVisible()).isTrue();
            assertThat(model.getWidth()).isCloseTo(modelWidth, within(1.0));
            assertThat(properties.getWidth()).isCloseTo(propertiesWidth, within(1.0));
            return null;
        });
    }

    @Test
    void readmeLightSketchScreenshots() throws Exception {
        ready();
        choice("appearance", 1);
        fx(() -> {
            var screen = Screen.getPrimary().getVisualBounds();
            stage.setWidth(Math.min(1440, screen.getWidth() - 60));
            stage.setHeight(Math.min(960, screen.getHeight() - 80));
            stage.centerOnScreen();
            return null;
        });
        click("view-cube-home");
        click("constrained-sketch");
        ready();
        assertThat(fx(() -> node("#sketch-plane-hint"))).isNotNull();
        readmeScreenshot("sketch-plane");
        standardView(1);
        modelClick(12, 12, 0);
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(60, 40);
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(15, 20);
        sketchNumericPoint(21, 20);
        click("sketch-tool-select");
        sketchReady();
        readmeScreenshot("sketch-drawing");
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().canFinish()))
                .isTrue();
        click("constraint-finish");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
    }

    @Test
    void returnsToDesignerWithABodyOnThePrintPlate() throws Exception {
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        click("print-tab-placement");
        click("print-add");
        ready();
        click("workspace-design");
        ready();
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        click("history-0");
        click("workspace-print");
        ready();
        click("print-tab-placement");
        assertThat(fx(() -> ((ComboBox<?>) node("#print-instance")).getItems().size()))
                .isPositive();
    }

    @Test
    void readmeLightWorkspaceScreenshots() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        choice("appearance", 1);
        fx(() -> {
            var screen = Screen.getPrimary().getVisualBounds();
            stage.setWidth(Math.min(1440, screen.getWidth() - 60));
            stage.setHeight(Math.min(960, screen.getHeight() - 80));
            stage.centerOnScreen();
            return null;
        });
        ready();
        click("view-cube-home");
        ready();
        readmeScreenshot("designer");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> node("#print-slice").isDisabled()) && System.nanoTime() < deadline) Thread.sleep(25);
        click("print-slice");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        assertThat(document().activeGcode().isEmpty()).isFalse();
        ready();
        click("print-view-3d");
        ready();
        readmeScreenshot("slicer");
        click("workspace-printer");
        ready();
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        readmeScreenshot("printer");
    }

    private void readmeScreenshot(String workspace) throws Exception {
        fx(() -> {
            workbench.applyCss();
            workbench.layout();
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "readme-" + workspace + "-light.png"));
            return null;
        });
    }

    @Test
    void middleClickMenuUsesWorkspaceAndSketchCommands() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        var initial = document();
        var orientation = fx(() -> workbench.viewport().orientationProperty().get());
        var projection = fx(() -> workbench.viewport().modelToScreen(new Point3D(30, 20, 5)));
        openQuickMenu("viewport-scene");
        assertThat(fx(() -> workbench.viewport().orientationProperty().get())).isEqualTo(orientation);
        assertThat(fx(() -> workbench.viewport().modelToScreen(new Point3D(30, 20, 5))))
                .isEqualTo(projection);
        assertThat(fx(() -> ((Button) node("#quick-constrained-sketch")).getGraphic()))
                .isNotNull();
        assertThat(fx(() -> node("#quick-extrude"))).isNotNull();
        assertThat(quickShortcut("extrude")).isEqualTo(KeyCode.E);
        assertThat(quickShortcut("cut")).isEqualTo(KeyCode.H);
        assertThat(fx(() -> ((Button) node("#quick-split-body"))
                        .lookupAll(".shortcut-caption Text").stream()
                                .map(fragment -> ((javafx.scene.text.Text) fragment).getText())
                                .toList()))
                .contains("X", ")");
        assertThat(fx(() -> node("#quick-undo").isDisabled())).isTrue();
        fx(() -> {
            var popup = node("#quick-menu").getScene().getWindow();
            var screen = Screen.getScreensForRectangle(popup.getX(), popup.getY(), 1, 1)
                    .getFirst()
                    .getVisualBounds();
            assertThat(popup.getX() >= screen.getMinX()).isTrue();
            assertThat(popup.getY() >= screen.getMinY()).isTrue();
            assertThat(popup.getX() + popup.getWidth() <= screen.getMaxX() + 1).isTrue();
            assertThat(popup.getY() + popup.getHeight() <= screen.getMaxY() + 1).isTrue();
            Screenshot.save(
                    popup.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "quick-menu-designer.png"));
            return null;
        });
        click("quick-workspaces");
        assertThat(quickWorkspaceDisabled("workspace-printer")).isTrue();
        click("quick-workspace-print");
        ready();
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        openQuickMenu("print-canvas");
        assertThat(fx(() -> node("#quick-print-slice"))).isNotNull();
        key(quickShortcut("print-view-3d"));
        assertThat(fx(() -> ((RadioButton) node("#print-view-3d")).isSelected()))
                .isTrue();
        assertThat(document()).isEqualTo(initial);
        openQuickMenu("print-canvas");
        click("quick-workspaces");
        click("quick-workspace-design");
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        openQuickMenu("sketch-canvas");
        assertThat(fx(() -> node("#quick-sketch-tool-line"))).isNotNull();
        assertThat(quickShortcut("sketch-tool-line")).isEqualTo(KeyCode.L);
        click("quick-workspaces");
        assertThat(quickWorkspaceDisabled("workspace-print")).isTrue();
        key(KeyCode.ESCAPE);
        key(KeyCode.ESCAPE);
        openQuickMenu("sketch-canvas");
        click("quick-constraint-cancel");
        assertThat(document()).isEqualTo(initial);
        fx(() -> {
            var plate =
                    workbench.controller().snapshot().document().printSetup().activePlateId();
            workbench.controller().gcode(Map.of(plate, List.of("G28", "G1 X10")));
            return null;
        });
        openQuickMenu("viewport-scene");
        click("quick-workspaces");
        click("quick-workspace-printer");
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        openQuickMenu("printer-heading");
        assertThat(fx(() -> node("#quick-printer-configure"))).isNotNull();
        assertThat(quickShortcut("printer-configure")).isNotEqualTo(quickShortcut("printer-exportGcode"));
        fx(() -> {
            var menu = node("#quick-menu");
            assertThat(menu.lookup("#quick-printer-print"))
                    .as("Profile-only jobs must not expose physical-printer submission")
                    .isNull();
            assertThat(stage.getScene().lookup("#printer-print").isVisible()).isFalse();
            assertThat(node("#quick-printer-exportGcode").isDisabled()).isFalse();
            assertThat(node("#quick-printer-exportGcode").isDisabled())
                    .isEqualTo(node("#printer-exportGcode").isDisabled());
            Screenshot.save(
                    menu.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "quick-menu-printer-profile-only.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> Window.getWindows().stream()
                        .anyMatch(w -> w.isShowing()
                                && w.getScene() != null
                                && w.getScene().lookup("#quick-menu") != null)))
                .isFalse();
    }

    private KeyCode quickShortcut(String id) throws Exception {
        return fx(() -> {
            var key = (javafx.scene.text.Text) node("#quick-" + id).lookup(".shortcut-key");
            assertThat(key.isUnderline()).isTrue();
            return KeyCode.valueOf(key.getText().toUpperCase(java.util.Locale.ROOT));
        });
    }

    private boolean quickWorkspaceDisabled(String id) throws Exception {
        return fx(() -> ((MenuButton) node("#quick-workspaces"))
                .getItems().stream()
                        .filter(item -> item.getId().equals("quick-" + id))
                        .findFirst()
                        .orElseThrow()
                        .isDisable());
    }

    @Test
    void polishMiddleClickMenuKeepsPanningAndFitsBothThemes() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        var initial = document();
        var orientation = fx(() -> workbench.viewport().orientationProperty().get());
        var before = fx(() -> workbench.viewport().modelToScreen(new Point3D(30, 20, 5)));
        navigate(false);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get())).isEqualTo(orientation);
        assertThat(before.distance(fx(() -> workbench.viewport().modelToScreen(new Point3D(30, 20, 5)))) > 2)
                .isTrue();
        assertThat(quickMenuShowing()).isFalse();
        for (int appearance : List.of(1, 2)) {
            choice("appearance", appearance);
            fx(() -> {
                var bounds = node("#viewport-scene")
                        .localToScreen(node("#viewport-scene").getBoundsInLocal());
                robot.mouseMove(bounds.getMinX() + 8, bounds.getMaxY() - 8);
                robot.mouseClick(MouseButton.MIDDLE);
                return null;
            });
            Thread.sleep(200);
            fx(() -> {
                var root = node("#quick-menu");
                assertThat(root.getStyleClass().contains(appearance == 1 ? "light" : "dark"))
                        .isTrue();
                assertThat(((MenuButton) node("#quick-workspaces")).getText()).isEqualTo("Obszar roboczy");
                var popup = root.getScene().getWindow();
                var screen = Screen.getScreensForRectangle(popup.getX(), popup.getY(), 1, 1)
                        .getFirst()
                        .getVisualBounds();
                assertThat(popup.getY() + popup.getHeight() <= screen.getMaxY() + 1)
                        .isTrue();
                Screenshot.save(
                        root.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "quick-menu-polish-" + appearance + ".png"));
                return null;
            });
            key(KeyCode.ENTER);
            assertThat(fx(() -> node("#quick-workspace-design"))).isNotNull();
            key(KeyCode.ESCAPE);
            key(KeyCode.ESCAPE);
            assertThat(quickMenuShowing()).isFalse();
        }
        openQuickMenu("viewport-scene");
        click("workspace-design");
        assertThat(quickMenuShowing()).isFalse();
        assertThat(document()).isEqualTo(initial);
    }

    private boolean quickMenuShowing() throws Exception {
        return fx(() -> Window.getWindows().stream()
                .anyMatch(w ->
                        w.isShowing() && w.getScene() != null && w.getScene().lookup("#quick-menu") != null));
    }

    private void openQuickMenu(String surface) throws Exception {
        var center = centerOf(surface);
        fx(() -> {
            robot.mouseMove(center);
            robot.mouseClick(MouseButton.MIDDLE);
            return null;
        });
        Thread.sleep(200);
        assertThat(fx(() -> node("#quick-menu"))).isNotNull();
    }

    @Test
    void printerDeviceFieldsFollowConnectionType() throws Exception {
        ready();
        var prepared = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(prepared)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((TabPane) node("#workspaces")).getSelectionModel().select(1);
            return null;
        });
        Platform.runLater(() -> ((Button) node("#print-configure-devices")).fire());
        awaitPrinterControl("#device-config-driver");
        fx(() -> {
            var drivers = (ComboBox<?>) node("#device-config-driver");
            assertThat(drivers.getValue()).isNull();
            assertThat(((Button) node("#device-config-save")).isDisabled()).isTrue();
            assertThat(((javafx.scene.layout.VBox) node("#device-config-fields")).getChildren())
                    .isEmpty();
            ((Button) node("#device-config-cancel")).fire();
            return null;
        });
        assertThat(Files.exists(directory.resolve("printers"))).isFalse();
        Platform.runLater(() -> ((Button) node("#print-configure-devices")).fire());
        awaitPrinterControl("#device-config-driver");
        fx(() -> {
            ((TextField) node("#device-config-name")).setText("Lab Klipper");
            var drivers = (ComboBox<?>) node("#device-config-driver");
            int index = java.util.stream.IntStream.range(0, drivers.getItems().size())
                    .filter(i -> ((dev.voxelbrew.api.printer.driver.Driver)
                                    drivers.getItems().get(i))
                            .id()
                            .equals("moonraker"))
                    .findFirst()
                    .orElseThrow();
            drivers.getSelectionModel().select(index);
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            assertThat(node("#device-config-moonraker-apiKey")).isInstanceOf(PasswordField.class);
            ((TextField) node("#device-config-moonraker-url")).setText("http://localhost:1");
            ((TextField) node("#device-config-moonraker-serial")).setText("KLIPPER-123");
            var reveal = (Button) node("#device-config-moonraker-apiKey-toggle");
            reveal.fire();
            ((TextField) node("#device-config-moonraker-apiKey-visible")).setText("private-key");
            reveal.fire();
            assertThat(((PasswordField) node("#device-config-moonraker-apiKey")).getText())
                    .isEqualTo("private-key");
            return null;
        });
        Platform.runLater(() -> ((Button) node("#device-profile-new")).fire());
        awaitPrinterControl("#profile-name");
        fx(() -> {
            ((TextField) node("#profile-name")).setText("Custom fixture");
            ((TextField) node("#profile-id")).setText("custom-fixture");
            return null;
        });
        fx(() -> {
            Screenshot.save(
                    node("#profile-name").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-profile-editor.png"));
            ((Button) node("#profile-save")).fire();
            return null;
        });
        Platform.runLater(() -> ((Button) node("#device-profile-gcode")).fire());
        awaitPrinterControl("#profile-after-print-gcode");
        fx(() -> {
            ((GCodeEditor) node("#profile-after-print-gcode")).setText("M400");
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-profile-gcode.png"));
            ((Button) node("#printer-gcode-save")).fire();
            return null;
        });
        var profileGcode = new dev.voxelbrew.util.preferences.PrinterProfileGcode("", "M400");
        assertThat(dev.voxelbrew.util.preferences.PrinterProfileGcode.load(configuration, "custom-fixture"))
                .isEqualTo(profileGcode);
        fx(() -> {
            assertThat(((ComboBox<?>) node("#device-config-profile")).getValue())
                    .isInstanceOf(dev.voxelbrew.api.printer.Profile.class);
            assertThat(((Button) node("#device-config-save")).isDisabled()).isFalse();
            Screenshot.save(
                    node("#device-config-driver").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-driver-inline.png"));
            ((Button) node("#device-config-save")).fire();
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !Files.exists(directory.resolve("printers"))) Thread.sleep(25);
        var store = new dev.voxelbrew.printer.FilePrinterStore(directory.resolve("printers"));
        while (System.nanoTime() < deadline && store.load().devices().isEmpty()) Thread.sleep(25);
        var saved = store.load().devices().getFirst();
        assertThat(saved.name()).isEqualTo("Lab Klipper");
        assertThat(saved.profile().id()).isEqualTo("custom-fixture");
        assertThat(saved.driverConfiguration().requireStringProperty(MoonrakerDriverGui.MOONRAKER_SERIAL_ID))
                .isEqualTo("KLIPPER-123");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (fx(() -> stage.getScene().getRoot().lookup("#device-config-content")) != null
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> stage.getScene().getRoot().lookup("#device-config-content")))
                .as("The save completion callback should close the device dialog")
                .isNull();
        ready();
        Thread.sleep(200);
        fx(() -> {
            var target = (ComboBox<?>) node("#print-target");
            target.getSelectionModel().select(1);
            assertThat(target.getButtonCell().getText()).isEqualTo("Lab Klipper");
            return null;
        });
        ready();
        assertThat(document().printSetup().printerSnapshot()).isEqualTo(ProfileHardware.resolve(saved.profile()));
        assertThat(document().printSetup().workspaceSettings().get(PrintTarget.PRINTER_ID))
                .isEqualTo(saved.id());
        var catalog = new DefaultPrinterProfileCatalog(configuration.profilesFolder());
        var original = saved.profile();
        catalog.save(
                new dev.voxelbrew.api.printer.Profile(
                        original.id(),
                        original.name(),
                        original.manufacturer(),
                        original.bed(),
                        original.excludedZones(),
                        300,
                        original.nozzleDiameter(),
                        original.filamentDiameter(),
                        original.toolCount(),
                        original.firmware(),
                        original.outputFormat(),
                        original.genericGcode(),
                        original.imageReference()),
                null);
        assertThat(store.load().devices().getFirst().profile().usableHeight()).isEqualTo(200);
        Platform.runLater(() -> ((Button) node("#print-configure-devices")).fire());
        awaitPrinterControl("#device-config-driver");
        fx(() -> {
            var list = (ComboBox<?>) node("#device-config-content").lookup(".combo-box");
            list.getSelectionModel().selectFirst();
            assertThat(((TextField) node("#device-config-name")).getText()).isEqualTo("Lab Klipper");
            assertThat(((TextField) node("#device-config-moonraker-serial")).getText())
                    .isEqualTo("KLIPPER-123");
            assertThat(((TextField) node("#device-config-moonraker-apiKey")).getText())
                    .isEqualTo("private-key");
            var profile = (ComboBox<?>) node("#device-config-profile");
            assertThat(profile.getItems().stream()
                            .filter(p ->
                                    ((dev.voxelbrew.api.printer.Profile) p).id().equals(original.id()))
                            .count())
                    .isEqualTo(2);
            assertThat(((dev.voxelbrew.api.printer.Profile) profile.getValue()).usableHeight())
                    .isEqualTo(200);
            ((TextField) node("#device-config-name")).setText("Cancelled edit");
            ((TextField) node("#device-config-moonraker-serial")).setText("CANCELLED-SERIAL");
            ((Button) node("#device-config-cancel")).fire();
            return null;
        });
        assertThat(store.load().devices().getFirst().name()).isEqualTo("Lab Klipper");
        assertThat(store.load()
                        .devices()
                        .getFirst()
                        .driverConfiguration()
                        .requireStringProperty(MoonrakerDriverGui.MOONRAKER_SERIAL_ID))
                .isEqualTo("KLIPPER-123");
        assertThat(store.load().devices().getFirst().profile().usableHeight()).isEqualTo(200);
        Platform.runLater(() -> ((Button) node("#print-configure-devices")).fire());
        awaitPrinterControl("#device-config-driver");
        fx(() -> {
            ((ComboBox<?>) node("#device-config-content").lookup(".combo-box"))
                    .getSelectionModel()
                    .selectFirst();
            var profile = (ComboBox<?>) node("#device-config-profile");
            int updated = java.util.stream.IntStream.range(0, profile.getItems().size())
                    .filter(i -> ((dev.voxelbrew.api.printer.Profile)
                                            profile.getItems().get(i))
                                    .id()
                                    .equals(original.id())
                            && ((dev.voxelbrew.api.printer.Profile)
                                                    profile.getItems().get(i))
                                            .usableHeight()
                                    == 300)
                    .findFirst()
                    .orElseThrow();
            profile.getSelectionModel().select(updated);
            ((Button) node("#device-config-save")).fire();
            return null;
        });
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline
                && store.load().devices().getFirst().profile().usableHeight() != 300) {
            Thread.sleep(25);
        }
        ready();
        assertThat(store.load().devices().getFirst().profile().usableHeight()).isEqualTo(300);
        assertThat(document().printSetup().printerSnapshot().printer().usableHeight())
                .isEqualTo(300);
        fx(() -> {
            String plate = document().printSetup().activePlateId();
            var artifact = PrintArtifact.of(
                    "gcode",
                    "G28\nM400\n".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    Map.of(
                            "target_kind",
                            "printer",
                            "target_id",
                            saved.id(),
                            "target_profile",
                            "custom-fixture",
                            dev.voxelbrew.util.preferences.PrinterProfileGcode.ARTIFACT_KEY,
                            profileGcode.fingerprint()));
            ((TabPane) node("#workspaces")).getSelectionModel().select(1);
            var slicerTabs = (TabPane) node("#print-controls");
            var gcodeTab = slicerTabs.getTabs().stream()
                    .filter(tab -> "print-tab-gcode".equals(tab.getId()))
                    .findFirst()
                    .orElseThrow();
            slicerTabs.getSelectionModel().select(gcodeTab);
            assertThat(gcodeTab.isSelected()).isTrue();
            workbench.controller().attachPrintJobs(Map.of(plate, List.of("G28", "M400")), Map.of(plate, artifact));
            assertThat(gcodeTab.isDisable()).isTrue();
            assertThat(slicerTabs.getSelectionModel().getSelectedItem().getId()).isEqualTo("print-tab-job");
            return null;
        });
        click("print-clean-slicing");
        click("print-tab-gcode");
        awaitPrinterControl("#slicer-gcode-save");
        fx(() -> {
            assertThat(((Label) node("#slicer-gcode-target")).getText()).isEqualTo("Lab Klipper");
            var toggle = (CheckBox) node("#printer-gcode-override");
            var after = (GCodeEditor) node("#slicer-after-print-gcode");
            assertThat(after.getText()).isEqualTo("M400");
            assertThat(after.isDisabled()).isTrue();
            assertThat(toggle.isDisabled()).isFalse();
            toggle.setSelected(true);
            assertThat(after.isEditable()).isTrue();
            after.setText("M117 Project override");
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-device-gcode.png"));
            ((Button) node("#slicer-gcode-save")).fire();
            return null;
        });
        assertThat(document().printArtifacts()).isEmpty();
        var savedProject = directory.resolve("project-gcode.vxb");
        fx(() -> workbench.controller().save(savedProject, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(savedProject)).get(20, TimeUnit.SECONDS);
        ready();
        assertThat(dev.voxelbrew.util.preferences.PrinterProfileGcode.resolve(
                                configuration,
                                "custom-fixture",
                                document().printSetup().workspaceSettings())
                        .after())
                .isEqualTo("M117 Project override");
        assertThat(dev.voxelbrew.util.preferences.PrinterProfileGcode.load(configuration, "custom-fixture"))
                .isEqualTo(profileGcode);
    }

    @Test
    void slicerNozzleIsSavedWithThePrintProfile() throws Exception {
        ready();
        var prepared = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(prepared)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-tab-process");
        fx(() -> {
            var nozzle = (FormulaField) node("#print-nozzle");
            assertThat(nozzle.getText()).isEqualTo("0.4");
            var plate =
                    workbench.controller().snapshot().document().printSetup().activePlateId();
            workbench.controller().gcode(Map.of(plate, List.of("G28")));
            nozzle.setText("0.6");
            nozzle.fireEvent(new javafx.event.ActionEvent());
            return null;
        });
        ready();
        assertThat(document().printSetup().printerSnapshot().printer().nozzleMm())
                .isCloseTo(0.6, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(document().gcode().isEmpty())
                .as("Changing the slicing nozzle invalidates stored jobs")
                .isTrue();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-nozzle.png"));
            return null;
        });
        var saved = directory.resolve("nozzle-in-slicer.vxb");
        fx(() -> workbench.controller().save(saved, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(saved)).get(20, TimeUnit.SECONDS);
        ready();
        assertThat(document().printSetup().printerSnapshot().printer().nozzleMm())
                .isCloseTo(0.6, org.assertj.core.data.Offset.offset(0.0001));
        click("workspace-print");
        click("print-tab-process");
        assertThat(fx(() -> ((FormulaField) node("#print-nozzle")).getText())).isEqualTo("0.6");
    }

    @Test
    void printerWorkspaceShortcutsFollowEnabledTabOrder() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        var slicerTab = fx(() -> ((TabPane) node("#workspaces")).getTabs().get(1));
        assertThat(fx(slicerTab::getContent))
                .as("Opening a model in Designer leaves the Slicer workspace uninitialized")
                .isNull();
        assertThat(fx(() -> ((TabPane) node("#workspaces"))
                        .getTabs().stream().map(Tab::getText).toList()))
                .satisfiesExactly(
                        text -> assertThat(text).endsWith(" (F5)"),
                        text -> assertThat(text).endsWith(" (F6)"),
                        text -> assertThat(text).endsWith(" (F7)"),
                        text -> assertThat(text).endsWith(" (F8)"));
        key(KeyCode.F7);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        key(KeyCode.F6);
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        assertThat(fx(slicerTab::getContent)).isInstanceOf(PrintingPane.class);
        key(KeyCode.F5);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        shortcut(KeyCode.DIGIT3, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        shortcut(KeyCode.RIGHT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        shortcut(KeyCode.RIGHT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-device");
        shortcut(KeyCode.LEFT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        key(KeyCode.F8);
        assertThat(selectedWorkspace()).isEqualTo("workspace-device");
        key(KeyCode.F5);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        shortcut(KeyCode.DIGIT4, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-device");
        fx(() -> {
            var plate =
                    workbench.controller().snapshot().document().printSetup().activePlateId();
            workbench.controller().gcode(Map.of(plate, List.of("G28", "G1 X10")));
            ((TabPane) node("#workspaces")).requestFocus();
            return null;
        });
        key(KeyCode.F7);
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        key(KeyCode.F5);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        shortcut(KeyCode.DIGIT3, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        shortcut(KeyCode.LEFT, false);
        ready();
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        shortcut(KeyCode.RIGHT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        shortcut(KeyCode.DIGIT1, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-design");
        shortcut(KeyCode.RIGHT, false);
        ready();
        assertThat(selectedWorkspace()).isEqualTo("workspace-print");
        shortcut(KeyCode.RIGHT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "workspace-shortcuts.png"));
            return null;
        });
        fx(() -> {
            var extra = new Tab("Future workspace");
            extra.setId("workspace-future");
            ((TabPane) node("#workspaces")).getTabs().add(extra);
            return null;
        });
        shortcut(KeyCode.DIGIT4, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-device");
        shortcut(KeyCode.LEFT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-printer");
        shortcut(KeyCode.DIGIT5, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-future");
        shortcut(KeyCode.LEFT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-device");
        shortcut(KeyCode.RIGHT, false);
        assertThat(selectedWorkspace()).isEqualTo("workspace-future");
    }

    @Test
    void deviceWorkspaceConnectsToSavedPrinterAndStopsVideoOnSwitch() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var streamEnded = new CountDownLatch(1);
        var lampOn = new AtomicBoolean(true);
        var motion = new AtomicReference<String>();
        var jpeg = new java.io.ByteArrayOutputStream();
        var sample = new java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = sample.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(32, 45, 54));
            graphics.fillRect(0, 0, 320, 180);
            graphics.setColor(new java.awt.Color(90, 185, 164));
            graphics.fillRect(87, 60, 146, 70);
            graphics.setColor(java.awt.Color.WHITE);
            graphics.drawString("Camera fixture", 117, 100);
        } finally {
            graphics.dispose();
        }
        javax.imageio.ImageIO.write(sample, "jpeg", jpeg);
        byte[] frame = jpeg.toByteArray();
        server.createContext("/webcam", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "multipart/x-mixed-replace; boundary=camera");
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                byte[] header = ("--camera\r\nContent-Type: image/jpeg\r\nContent-Length: " + frame.length + "\r\n\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                while (!Thread.currentThread().isInterrupted()) {
                    output.write(header);
                    output.write(frame);
                    output.write(new byte[] {13, 10});
                    output.flush();
                    Thread.sleep(100);
                }
            } catch (java.io.IOException ignored) {
                // Leaving the workspace closes the client response.
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                streamEnded.countDown();
            }
        });
        server.createContext("/", exchange -> {
            try (exchange) {
                String result = switch (exchange.getRequestURI().getPath()) {
                    case "/printer/objects/query" -> """
                            {"status":{"print_stats":{"state":"standby"},"webhooks":{"state":"ready"},
                            "toolhead":{"homed_axes":"xyz"},"neopixel enclosure":{"color_data":[[%d,0,0,0]]}}}
                            """.formatted(lampOn.get() ? 1 : 0);
                    case "/printer/objects/list" -> """
                            {"objects":["neopixel enclosure"]}
                            """;
                    case "/server/webcams/list" -> """
                            {"webcams":[{"name":"Workbench camera","stream_url":"/webcam","enabled":true}]}
                            """;
                    case "/printer/gcode/script" -> {
                        String command = new String(
                                exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                        if (command.contains("SET_LED LED=enclosure")) {
                            lampOn.set(command.contains("RED=1"));
                        } else {
                            motion.set(command);
                        }
                        yield "\"ok\"";
                    }
                    default -> "{}";
                };
                byte[] bytes = ("{\"result\":" + result + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        try (var fixtureWorker = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(fixtureWorker);
            server.start();
            try {
                ready();
                var store = new FilePrinterStore(directory.resolve("printers"));
                var profile = new DefaultPrinterProfileCatalog(configuration.profilesFolder())
                        .load()
                        .require("generic-marlin-200-0.4");
                var settings = new DriverConfiguration(Map.of(
                        MoonrakerDriverGui.MOONRAKER_URL_ID,
                        java.net.URI.create(
                                "http://127.0.0.1:" + server.getAddress().getPort()),
                        MoonrakerDriverGui.MOONRAKER_API_KEY_ID,
                        new char[0]));
                store.save(new Printer("device-camera-fixture", "Workshop Klipper", "moonraker", settings, profile));
                store.save(
                        new Printer("second-device-camera-fixture", "Workshop spare", "moonraker", settings, profile));
                key(KeyCode.F8);
                assertThat(selectedWorkspace()).isEqualTo("workspace-device");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (fx(() -> ((ListView<?>) node("#device-list")).getItems().size()) != 2
                        && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                fx(() -> {
                    var list = (ListView<?>) node("#device-list");
                    assertThat(list.getItems()).hasSize(2);
                    list.getSelectionModel().select(0);
                    return null;
                });
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (fx(() -> node("#device-cameraStart").isDisabled()) && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                fx(() -> {
                    assertThat(node("#device-cameraStart").isDisabled()).isFalse();
                    var light = (ToggleButton) node("#device-light-toggle");
                    assertThat(light.getParent())
                            .isSameAs(node("#device-light-target").getParent());
                    assertThat(light.isSelected()).isTrue();
                    light.fire();
                    return null;
                });
                awaitDeviceLight(false);
                assertThat(lampOn.get()).isFalse();
                fx(() -> {
                    ((ToggleButton) node("#device-light-toggle")).fire();
                    return null;
                });
                awaitDeviceLight(true);
                assertThat(lampOn.get()).isTrue();
                assertThat(fx(() -> ((javafx.scene.layout.HBox)
                                        node("#device-jog-xy").getParent())
                                .getAlignment()))
                        .isEqualTo(javafx.geometry.Pos.CENTER);
                assertDeviceJog("x-minus", "←", "G1 X-1 F1200", motion);
                assertDeviceJog("y-plus", "↑", "G1 Y1 F1200", motion);
                assertDeviceJog("z-minus", "↓", "G1 Z-1 F300", motion);
                fx(() -> {
                    var home = (Button) node("#device-home");
                    var stepRow =
                            (javafx.scene.layout.HBox) node("#device-jog-step").getParent();
                    assertThat(home.getParent()).isSameAs(stepRow.getParent());
                    assertThat(home.getLayoutY()).isGreaterThan(stepRow.getLayoutY());
                    assertThat(home.getWidth()).isEqualTo(stepRow.getWidth());
                    home.fire();
                    ((Button) node("#device-cameraStart")).fire();
                    return null;
                });
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (fx(() -> ((javafx.scene.image.ImageView) workbench.lookup("#device-camera-image")).getImage()
                                        == null
                                || node("#device-home").isDisabled())
                        && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                fx(() -> {
                    assertThat(((javafx.scene.image.ImageView) workbench.lookup("#device-camera-image")).getImage())
                            .isNotNull();
                    assertThat(node("#device-home").isDisabled()).isFalse();
                    Screenshot.save(
                            stage.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "device-workspace.png"));
                    ((ListView<?>) node("#device-list")).getSelectionModel().select(1);
                    assertThat(((javafx.scene.image.ImageView) workbench.lookup("#device-camera-image")).getImage())
                            .isNull();
                    return null;
                });
                assertThat(streamEnded.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(motion.get()).contains("G28");
                key(KeyCode.F5);
                assertThat(selectedWorkspace()).isEqualTo("workspace-design");
            } finally {
                server.stop(0);
            }
        }
    }

    private void assertDeviceJog(String direction, String arrow, String expected, AtomicReference<String> motion)
            throws Exception {
        String selector = "#device-jog-" + direction;
        fx(() -> {
            var control = (Button) node(selector);
            assertThat(control.getText()).isEqualTo(arrow);
            assertThat(control.isDisabled()).isFalse();
            control.fire();
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            var latest = motion.get();
            if (latest != null
                    && latest.contains(expected)
                    && fx(() -> !node(selector).isDisabled())) return;
            Thread.sleep(25);
        }
        assertThat(motion.get()).contains(expected);
        assertThat(fx(() -> node(selector).isDisabled())).isFalse();
    }

    private void awaitDeviceLight(boolean selected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (fx(() -> {
                var toggle = (ToggleButton) node("#device-light-toggle");
                return !toggle.isDisabled() && toggle.isSelected() == selected;
            })) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((ToggleButton) node("#device-light-toggle")).isSelected()))
                .isEqualTo(selected);
        assertThat(fx(() -> node("#device-light-toggle").isDisabled())).isFalse();
    }

    private String selectedWorkspace() throws Exception {
        return fx(() -> ((TabPane) node("#workspaces"))
                .getSelectionModel()
                .getSelectedItem()
                .getId());
    }

    @Test
    void printerSubmissionRunsOnWorkerAndLeavesJavaFxResponsive() throws Exception {
        ready();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var submissionThread = new AtomicReference<Thread>();
        var transportOnFx = new AtomicBoolean();
        var submissions = new AtomicInteger();
        var spool = new FilamentRouting.Source(FilamentRouting.Kind.EXTERNAL, 0, 0, "PLA", "#3A78BB");
        var tray = new FilamentRouting.Source(FilamentRouting.Kind.AMS, 0, 2, "PLA", "#DB6B46");
        var incompatibleTray = new FilamentRouting.Source(FilamentRouting.Kind.AMS, 0, 3, "PETG", "#6F9D72");
        var firstToolhead = new FilamentRouting.Source(FilamentRouting.Kind.TOOLHEAD, 0, 0, "PLA", "#8A74D3");
        var thirdToolhead = new FilamentRouting.Source(FilamentRouting.Kind.TOOLHEAD, 0, 2, "PLA", "#DCB44A");
        var sources = new AtomicReference<>(List.of(spool));
        var submittedSource = new AtomicReference<FilamentRouting.Source>();
        var driver = new FilamentRouting() {
            @Override
            public String id() {
                return "thread-fixture";
            }

            @Override
            public String name() {
                return "Thread fixture";
            }

            @Override
            public DriverGui gui() {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<Source> readFilamentSources(DriverConfiguration configuration) {
                transportOnFx.compareAndSet(false, Platform.isFxApplicationThread());
                return sources.get();
            }

            @Override
            public PrintResult print(DriverConfiguration configuration, PrintArtifact artifact) {
                throw new AssertionError("Submission lost the selected filament");
            }

            @Override
            public PrintResult print(DriverConfiguration configuration, PrintArtifact artifact, Source source)
                    throws Exception {
                transportOnFx.compareAndSet(false, Platform.isFxApplicationThread());
                submissionThread.set(Thread.currentThread());
                submittedSource.set(source);
                submissions.incrementAndGet();
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Submission was not released");
                return PrintResult.Success.SUCCESS;
            }

            @Override
            public DriverStatus readPrinterStatus(DriverConfiguration configuration) {
                transportOnFx.compareAndSet(false, Platform.isFxApplicationThread());
                return new DriverStatus(
                        DriverStatus.State.IDLE,
                        "",
                        OptionalDouble.empty(),
                        OptionalDouble.empty(),
                        OptionalDouble.empty(),
                        OptionalDouble.empty(),
                        "");
            }
        };
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("thread-profiles"));
        var printer = new Printer(
                "thread-printer",
                "Thread printer",
                driver.id(),
                new DriverConfiguration(Map.of()),
                catalog.load().require("generic-marlin-200-0.4"));
        var store = new FilePrinterStore(directory.resolve("thread-printers"));
        store.save(printer);
        var document = new CadDocument("thread-job", List.of(), 0);
        String plate = document.printSetup().activePlateId();
        var job = document.withGcode(Map.of(plate, List.of("G28")))
                .withPrintArtifacts(Map.of(
                        plate,
                        PrintArtifact.of(
                                "gcode",
                                new byte[] {71, 50, 56, 10},
                                Map.of(
                                        "target_kind",
                                        "printer",
                                        "target_id",
                                        printer.id(),
                                        "target_profile",
                                        printer.profile().id(),
                                        "filament.1.type",
                                        "PLA",
                                        "filament.1.color",
                                        "#3A78BB",
                                        "material",
                                        "PETG"))));
        try (var registry = new DriverRegistry() {
                    @Override
                    public DriverRegistry withDirectory(Path plugins) {
                        return this;
                    }

                    @Override
                    @lombok.NonNull
                    public List<Driver> drivers() {
                        return List.of(driver);
                    }

                    @Override
                    @lombok.NonNull
                    public Optional<Driver> find(@lombok.NonNull String id) {
                        return id.equals(driver.id()) ? Optional.of(driver) : Optional.empty();
                    }

                    @Override
                    public void close() {}
                };
                var executor = Executors.newSingleThreadExecutor();
                var worker = new SerialExecutor(executor)) {
            var workerThread = worker.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            var pane = fx(() -> {
                var created = new PrinterPane(
                        store,
                        registry,
                        catalog,
                        configuration,
                        new PrinterVisibility(configuration),
                        TranslationCatalogs.forLocale(Locale.ENGLISH, directory),
                        worker);
                var root = new javafx.scene.layout.StackPane(created);
                root.getStyleClass().add("light");
                var scene = new Scene(root, 820, 970);
                scene.getStylesheets().setAll(workbench.getStylesheets());
                created.applyCss();
                created.layout();
                created.documentChanged(job, null);
                return created;
            });
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (fx(() -> pane.lookup("#printer-print").isDisabled()) && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                var selector = fx(() -> pane.lookup("#printer-filament-source"));
                fx(() -> {
                    pane.applyCss();
                    pane.layout();
                    assertThat(selector.isVisible()).isTrue();
                    var single = (RadioButton) selector.lookup(".printer-source-option");
                    assertThat(single.isSelected()).isTrue();
                    assertThat(single.isDisabled()).isTrue();
                    assertThat(single.getAccessibleText()).isEqualTo("External spool, PLA, #3A78BB");
                    assertThat(single.getAccessibleHelp()).isEqualTo(single.getAccessibleText());
                    assertThat(single.lookup(".printer-source-swatch")).isNotNull();
                    Screenshot.save(
                            pane.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-filament-single.png"));
                    sources.set(List.of(spool, tray, incompatibleTray, firstToolhead, thirdToolhead));
                    var refresh = (Button) pane.lookup("#printer-refreshFilamentSources");
                    assertThat(refresh.getAccessibleHelp()).isEqualTo("Refresh filament");
                    assertThat(refresh.getTooltip().getText()).isEqualTo(refresh.getAccessibleHelp());
                    refresh.fire();
                    return null;
                });
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (fx(() -> selector.lookupAll(".printer-source-option").size()
                                < sources.get().size())
                        && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                fx(() -> {
                    var options = selector.lookupAll(".printer-source-option").stream()
                            .map(RadioButton.class::cast)
                            .toList();
                    assertThat(options)
                            .filteredOn(option -> option.getUserData().equals(firstToolhead)
                                    || option.getUserData().equals(thirdToolhead))
                            .extracting(RadioButton::getAccessibleText)
                            .containsExactlyInAnyOrder("Toolhead T1, PLA, #8A74D3", "Toolhead T3, PLA, #DCB44A");
                    var blocked = options.stream()
                            .filter(option -> incompatibleTray.equals(option.getUserData()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(blocked.isDisabled()).isTrue();
                    blocked.fire();
                    assertThat(blocked.isSelected()).isFalse();
                    var choice = options.stream()
                            .filter(option -> tray.equals(option.getUserData()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(choice.isDisabled()).isFalse();
                    choice.fire();
                    pane.applyCss();
                    pane.layout();
                    assertThat(choice.isSelected()).isTrue();
                    assertThat(choice.getAccessibleText()).isEqualTo("AMS 1, slot 3, PLA, #DB6B46");
                    Screenshot.save(
                            pane.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-filament-source.png"));
                    pane.getScene().getRoot().getStyleClass().setAll("root", "dark");
                    Screenshot.save(
                            pane.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-filament-source-dark.png"));
                    var button = (Button) pane.lookup("#printer-print");
                    assertThat(button.isDisabled()).isFalse();
                    assertThat(pane.lookup("#printer-transfer").isManaged()).isFalse();
                    button.fire();
                    return null;
                });
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var responsive = new FutureTask<>(Platform::isFxApplicationThread);
                Platform.runLater(responsive);
                assertThat(responsive.get(2, TimeUnit.SECONDS))
                        .as("JavaFX must process events while G-code submission is blocked")
                        .isTrue();
                assertThat(submissionThread.get()).isSameAs(workerThread);
                assertThat(transportOnFx.get())
                        .as("Submission and monitoring must stay off JavaFX")
                        .isFalse();
                assertThat(submissions.get()).isEqualTo(1);
                assertThat(submittedSource.get()).isEqualTo(tray);
                assertThat(fx(() -> pane.lookup("#printer-print").isDisabled())).isTrue();
                assertThat(release.getCount())
                        .as("Driver remains blocked during the responsiveness check")
                        .isEqualTo(1);
                fx(() -> {
                    var transfer = pane.lookup("#printer-transfer");
                    assertThat(transfer.isVisible()).isTrue();
                    assertThat(transfer.isManaged()).isTrue();
                    assertThat(((Label) transfer.lookup(".label")).getText()).isEqualTo("Sending job…");
                    var scene = pane.getScene();
                    var artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
                    Screenshot.save(scene, artifacts.resolve("printer-sending-dark.png"));
                    scene.getRoot().getStyleClass().setAll("root", "light");
                    Screenshot.save(scene, artifacts.resolve("printer-sending-light.png"));
                    return null;
                });
                release.countDown();
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                fx(() -> {
                    var transfer = pane.lookup("#printer-transfer");
                    assertThat(transfer.isVisible()).isFalse();
                    assertThat(transfer.isManaged()).isFalse();
                    assertThat(((Label) pane.lookup("#printer-message")).getText())
                            .startsWith("Start requested.");
                    return null;
                });
            } finally {
                release.countDown();
                fx(() -> {
                    pane.close();
                    return null;
                });
            }
        }
    }

    @Test
    void printerWorkspaceFollowsStoredPlateJobs() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        fx(() -> {
            var tabs = (TabPane) node("#workspaces");
            assertThat(tabs.getTabs())
                    .extracting(Tab::getId)
                    .containsExactly("workspace-design", "workspace-print", "workspace-printer", "workspace-device");
            assertThat(tabs.getTabs().get(2).isDisable()).isTrue();
            assertThat(tabs.getTabs().get(3).isDisable()).isFalse();
            var controller = workbench.controller();
            var body = controller.build().bodies().getFirst().id();
            var setup = controller.snapshot().document().printSetup();
            controller.printSetup(
                    setup.withInstances(List.of(new BodyInstance("part", body, Transform.translation(0, 0, 0)))));
            controller.bodyStyle(body, new BodyStyle("PETG", "#4C9371"));
            var plate = setup.activePlateId();
            workbench
                    .controller()
                    .gcode(Map.of(
                            plate,
                            List.of(
                                    "G28",
                                    "G1 X10",
                                    "; filament_colour = #FF0000;#0000FF",
                                    "; filament used [mm] = 1000, 2407.98",
                                    "; filament used [g] = 3, 7.41",
                                    "; total filament used [g] = 10.41")));
            assertThat(tabs.getTabs().get(2).isDisable()).isFalse();
            tabs.getSelectionModel().select(2);
            assertThat(((ComboBox<?>) node("#printer-plate")).getItems().size()).isEqualTo(1);
            assertThat(stage.getScene().lookup("#printer-print").isVisible()).isFalse();
            assertThat(((Button) node("#printer-exportGcode")).isDisable()).isFalse();
            workbench.applyCss();
            workbench.layout();
            var selector = (ComboBox<?>) node("#printer-plate");
            assertThat(selector.getValue())
                    .as("Sliced plate is selected when the workspace opens")
                    .isNotNull();
            assertThat(selector.getWidth() <= 820)
                    .as("Printer form stays readable at wide window sizes")
                    .isTrue();
            assertThat(selector.getWidth() >= 400)
                    .as("Printer form has room for device names")
                    .isTrue();
            return null;
        });
        ready();
        fx(() -> {
            var selectedPlate = (ComboBox<?>) node("#printer-plate");
            assertThat(selectedPlate.getButtonCell().getText()).isEqualTo(selectedText(selectedPlate));
            assertThat(selectedPlate.getButtonCell().getText().isBlank())
                    .as("Selected plate needs a readable name")
                    .isFalse();
            assertThat(selectedPlate.getButtonCell().getText()).isEqualTo("Plate 1");
            assertThat(node("#printer-filament").isVisible()).isTrue();
            var firstSlot = (Label) node("#printer-filament-slot-1");
            assertThat(firstSlot.getText()).isEqualTo("1 · PETG");
            assertThat(firstSlot.getTooltip().getText()).isEqualTo("#4C9371");
            var secondSlot = (Label) node("#printer-filament-slot-2");
            assertThat(secondSlot.getText()).isEqualTo("2");
            assertThat(secondSlot.getTooltip().getText()).isEqualTo("#0000FF");
            assertThat(((Label) node("#printer-filament-mass")).getText()).isEqualTo("10.41 g");
            assertThat(((Label) node("#printer-filament-length")).getText()).isEqualTo("3.41 m");
            assertThat(selectedPlate.getSelectionModel().getSelectedItem()).isEqualTo(selectedPlate.getValue());
            assertThat(selectedPlate.getButtonCell().isVisible()
                            && selectedPlate.getButtonCell().getWidth() > 50)
                    .as("Selected plate label must have visible layout space")
                    .isTrue();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-workspace.png"));
            return null;
        });
        var savedPrinterJob = directory.resolve("printer-reopen.vxb");
        fx(() -> workbench.controller().save(savedPrinterJob, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(savedPrinterJob)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            var tabs = (TabPane) node("#workspaces");
            assertThat(tabs.getTabs().get(2).isDisable())
                    .as("Saved sliced plate enables Printer after reopen")
                    .isFalse();
            workbench.controller().invalidateGcode();
            assertThat(tabs.getTabs().get(2).isDisable()).isTrue();
            assertThat(tabs.getSelectionModel().getSelectedIndex()).isNotEqualTo(2);
            return null;
        });
    }

    @Test
    void slicerBoundsRenderGreyHintsAndRedInvalidValues() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((TabPane) node("#workspaces")).getSelectionModel().select(1);
            var tabs = (TabPane) node("#print-controls");
            tabs.getSelectionModel()
                    .select(tabs.getTabs().stream()
                            .filter(tab -> "print-tab-process".equals(tab.getId()))
                            .findFirst()
                            .orElseThrow());
            workbench.applyCss();
            workbench.layout();
            ((ScrollPane) tabs.getSelectionModel().getSelectedItem().getContent()).setVvalue(0.3);
            var field = (FormulaField) node("#print-infill");
            var minimum = (Label) field.lookup(".formula-minimum");
            var maximum = (Label) field.lookup(".formula-maximum");
            var unitLabel = (Label) field.lookup(".formula-unit");
            assertThat(unitLabel.getText()).isEqualTo("%");
            assertThat(field.dragStep()).isEqualTo(1);
            assertThat(unitLabel.isMouseTransparent()).isTrue();
            assertThat(minimum.getText()).isEqualTo("0 ≤");
            assertThat(maximum.getText()).isEqualTo("≤ 100");
            var layer = (FormulaField) node("#print-layer-height");
            assertThat(layer.dragStep()).isEqualTo(0.01);
            assertThat(((FormulaField) node("#print-walls")).dragStep()).isEqualTo(1);
            assertThat(((FormulaField) node("#print-gap")).dragStep()).isEqualTo(0.01);
            assertThat(((FormulaField) node("#print-threshold")).dragStep()).isEqualTo(1);
            assertThat(((FormulaField) node("#print-interfaces")).dragStep()).isEqualTo(1);
            assertThat(((FormulaField) node("#print-raft")).dragStep()).isEqualTo(1);
            assertThat(((Label) layer.lookup(".formula-unit")).getText()).isEqualTo("mm");
            assertThat(((Label) node("#print-walls").lookup(".formula-unit")).getText())
                    .isEqualTo("");
            assertThat(((Label) layer.lookup(".formula-minimum")).getText()).isEqualTo("0.05 ≤");
            assertThat(((Label) layer.lookup(".formula-maximum")).getText()).isEqualTo("≤ 0.3");
            var invalid = javafx.css.PseudoClass.getPseudoClass("formula-invalid");
            for (String palette : List.of("light", "dark")) {
                command(workbench, "appearance-" + palette).fire();
                for (String value : List.of("101", "=50*3", "50")) {
                    field.setText(value);
                    workbench.applyCss();
                    workbench.layout();
                    boolean outside = !value.equals("50");
                    assertThat(field.getPseudoClassStates().contains(invalid)).isEqualTo(outside);
                    var text = (javafx.scene.text.Text) field.lookup(".text");
                    field.selectAll();
                    assertThat(field.getSelectedText())
                            .as("Unit is not part of editable or copied text")
                            .isEqualTo(value);
                    field.deselect();
                    if (outside) assertThat(text.getFill()).isEqualTo(javafx.scene.paint.Color.web("#d65c46"));
                    else {
                        assertThat(text.getFill()).isNotEqualTo(javafx.scene.paint.Color.web("#d65c46"));
                    }
                    assertThat(minimum.getTextFill())
                            .isEqualTo(javafx.scene.paint.Color.web(palette.equals("light") ? "#777777" : "#aaaaaa"));
                    assertThat(minimum.localToScene(minimum.getBoundsInLocal()).getMaxX()
                                    < maximum.localToScene(maximum.getBoundsInLocal())
                                            .getMinX())
                            .isTrue();
                    double suffixGap =
                            unitLabel.localToScene(unitLabel.getBoundsInLocal()).getMinX()
                                    - text.localToScene(text.getLayoutBounds()).getMaxX();
                    assertThat(suffixGap >= 4 && suffixGap <= 12)
                            .as("Unit follows the text: " + suffixGap)
                            .isTrue();
                    double maximumGap =
                            maximum.localToScene(maximum.getBoundsInLocal()).getMinX()
                                    - unitLabel
                                            .localToScene(unitLabel.getBoundsInLocal())
                                            .getMaxX();
                    assertThat(maximumGap).isCloseTo(6, org.assertj.core.data.Offset.offset(1.0));
                    Screenshot.save(
                            stage.getScene(),
                            Path.of(
                                    System.getProperty("voxelbrew.ui.artifacts"),
                                    "slicer-inline-bounds-" + palette + "-" + (outside ? "invalid" : "valid")
                                            + ".png"));
                }
            }
            return null;
        });
    }

    @Test
    void dimensionFieldAdoptsCompatibleLiteralUnitsAndPersistsTheirScale() throws Exception {
        openPrepared("plate-5mm.vxb");
        click("history-1");
        text("dimension-distance", "250 deg");
        key(KeyCode.TAB);
        var field = fx(() -> (FormulaField) node("#dimension-distance"));
        assertThat(fx(() -> ((Label) field.lookup(".formula-unit")).getText())).isEqualTo("mm");
        assertThat(fx(() -> field.getPseudoClassStates()
                        .contains(javafx.css.PseudoClass.getPseudoClass("formula-invalid"))))
                .isTrue();
        text("dimension-distance", "250 cm");
        key(KeyCode.TAB);
        assertThat(fx(() -> field.getText())).isEqualTo("250");
        assertThat(fx(() -> ((Label) field.lookup(".formula-unit")).getText())).isEqualTo("cm");
        assertThat(fx(field::value)).isEqualTo(2500);
        click("apply-distance");
        ready();
        var extrusion = (Feature.Extrude) document().features().get(1);
        assertThat(document().parameters().binding(new ParameterSet.Target(extrusion.id(), "distance")))
                .isEqualTo("250 cm");
        click("history-0");
        click("history-1");
        assertThat(fx(() -> ((FormulaField) node("#dimension-distance")).value()))
                .isEqualTo(2500);
        assertThat(fx(() -> ((TextField) node("#dimension-distance")).getText()))
                .isEqualTo("250");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "dimension-display-unit.png"));
            return null;
        });
    }

    @Test
    void formulaUnitSuffixesFollowDeclaredUnitsWithoutChangingInput() throws Exception {
        fx(() -> {
            var selected = new javafx.beans.property.SimpleObjectProperty<>(ParameterUnit.MM);
            var field = FormulaField.number(
                    "5",
                    ParameterSet::empty,
                    selected::get,
                    dev.voxelbrew.util.services.Services.load(TranslationService.class));
            selected.addListener(o -> field.refreshFormula());
            field.setSkin(field.createDefaultSkin());
            field.refreshFormula();
            var label = (Label) field.lookup(".formula-unit");
            selected.set(ParameterUnit.DEG);
            field.setExpression("1 rad");
            assertThat(label.getText()).isEqualTo("rad");
            assertThat(field.value()).isCloseTo(Math.toDegrees(1), within(1e-9));
            field.setExpression("5 cm");
            assertThatThrownBy(field::value).isInstanceOf(IllegalArgumentException.class);
            selected.set(ParameterUnit.NUMBER);
            field.setExpression("5 rad");
            assertThatThrownBy(field::value).isInstanceOf(IllegalArgumentException.class);
            field.setExpression("5");
            for (var unit : ParameterUnit.values()) {
                selected.set(unit);
                assertThat(field.dragStep())
                        .isEqualTo(unit == ParameterUnit.DEG ? 1 : unit == ParameterUnit.RAD ? 0.01 : 0.1);
                assertThat(label.getText())
                        .isEqualTo(
                                unit == ParameterUnit.NUMBER ? "" : unit == ParameterUnit.DEG ? "°" : unit.toString());
                assertThat(field.getText()).isEqualTo("5");
            }
            field.displayUnit("%");
            field.selectAll();
            field.replaceSelection("25");
            assertThat(label.getText()).isEqualTo("%");
            assertThat(field.getText()).isEqualTo("25");
            assertThat(field.value()).isCloseTo(25, org.assertj.core.data.Offset.offset(1e-9));
            var text = FormulaField.text(
                    "name", ParameterSet::empty, dev.voxelbrew.util.services.Services.load(TranslationService.class));
            text.setSkin(text.createDefaultSkin());
            text.refreshFormula();
            assertThat(((Label) text.lookup(".formula-unit")).getText()).isEqualTo("");
            return null;
        });
    }

    @Test
    void formulaBoundsValidateDisplayedUnitsAndStrictEndpoints() throws Exception {
        fx(() -> {
            var invalid = javafx.css.PseudoClass.getPseudoClass("formula-invalid");
            var field = FormulaField.number(
                            "1",
                            ParameterSet::empty,
                            ParameterUnit.CM,
                            dev.voxelbrew.util.services.Services.load(TranslationService.class))
                    .bounds(1, false, 2, true);
            assertThat(field.getPseudoClassStates().contains(invalid)).isTrue();
            field.setText("=15 mm");
            assertThat(field.value()).isCloseTo(15, org.assertj.core.data.Offset.offset(1e-9));
            assertThat(field.getPseudoClassStates().contains(invalid)).isFalse();
            field.setText("2");
            assertThat(field.value()).isCloseTo(20, org.assertj.core.data.Offset.offset(1e-9));
            field.bounds(1, true, 2, false);
            assertThat(field.getPseudoClassStates().contains(invalid)).isTrue();
            assertThatThrownBy(field::value).isInstanceOf(IllegalArgumentException.class);
            field.setText("1");
            assertThat(field.getPseudoClassStates().contains(invalid)).isFalse();
            field.bounds(Double.NEGATIVE_INFINITY, false, Double.POSITIVE_INFINITY, false);
            field.setText("-1000");
            assertThat(field.getPseudoClassStates().contains(invalid)).isFalse();
            return null;
        });
    }

    @Test
    void slicerProcessBoundsValidateLiteralsAndFormulasBeforeSaving() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-tab-process");
        for (String input : List.of("-1", "101", "=50*3")) {
            text("print-infill", input);
            fx(() -> {
                var field = (FormulaField) node("#print-infill");
                assertThatThrownBy(field::value).isInstanceOf(IllegalArgumentException.class);
                assertThat(field.getPseudoClassStates()
                                .contains(javafx.css.PseudoClass.getPseudoClass("formula-invalid")))
                        .isTrue();
                return null;
            });
            assertThat(document().printSetup().process().infillPercent()).isEqualTo(20);
        }
        for (String input : List.of("0", "100", "=25*2")) {
            text("print-infill", input);
            key(KeyCode.TAB);
            assertThat(document().printSetup().process().infillPercent())
                    .isEqualTo(input.startsWith("=") ? 50 : Double.parseDouble(input));
        }
        text("print-walls", "2.5");
        fx(() -> {
            assertThatThrownBy(() -> ((FormulaField) node("#print-walls")).value())
                    .isInstanceOf(IllegalArgumentException.class);
            return null;
        });
        assertThat(document().printSetup().process().walls()).isEqualTo(2);
    }

    @Test
    void slicerProcessSavesPatternAndIndependentSolidLayers() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        ready();
        click("print-tab-process");
        fx(() -> {
            var pattern = (ComboBox<?>) node("#print-infill-pattern");
            assertThat(pattern.getValue()).isEqualTo(SliceProcessOptions.InfillPattern.DEFAULT);
            pattern.getSelectionModel().select(pattern.getItems().indexOf(SliceProcessOptions.InfillPattern.HONEYCOMB));
            assertThat(pattern.getButtonCell().getGraphic()).isNotNull();
            pattern.setVisibleRowCount(pattern.getItems().size());
            pattern.show();
            return null;
        });
        fx(() -> {
            var pattern = (ComboBox<?>) node("#print-infill-pattern");
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) pattern.getSkin();
            var popup = skin.getPopupContent().getScene();
            popup.getRoot().applyCss();
            popup.getRoot().layout();
            var options = skin.getPopupContent().lookupAll(".list-cell").stream()
                    .map(row -> (ListCell<?>) row)
                    .filter(cell -> !cell.isEmpty())
                    .sorted(Comparator.comparingInt(ListCell::getIndex))
                    .toList();
            assertThat(options)
                    .extracting(ListCell::getText)
                    .containsExactly(
                            "Slicer default",
                            "3D Honeycomb",
                            "Adaptive Cubic",
                            "Aligned Rectilinear",
                            "Archimedean Chords",
                            "Concentric",
                            "Cubic",
                            "Grid",
                            "Gyroid",
                            "Hilbert Curve",
                            "Honeycomb",
                            "Lightning",
                            "Line",
                            "Octagram Spiral",
                            "Rectilinear",
                            "Stars",
                            "Support Cubic",
                            "Triangles");
            assertThat(options).allSatisfy(cell -> {
                assertThat(cell.getGraphic()).isNotNull();
            });
            Screenshot.save(popup, Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-infill-patterns.png"));
            pattern.hide();
            return null;
        });
        text("print-top-layers", "=2+4");
        key(KeyCode.TAB);
        text("print-bottom-layers", "=3/2");
        fx(() -> {
            var field = (FormulaField) node("#print-bottom-layers");
            assertThatThrownBy(field::integer).isInstanceOf(IllegalArgumentException.class);
            return null;
        });
        text("print-bottom-layers", "0");
        key(KeyCode.TAB);
        fx(() -> {
            workbench.controller().captureSlicerWorkspace();
            Screenshot.save(
                    node("#print-process-options"),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-process-options.png"));
            return null;
        });
        assertThat(SliceProcessOptions.read(document().printSetup()))
                .isEqualTo(new SliceProcessOptions(SliceProcessOptions.InfillPattern.HONEYCOMB, 6, 0));
        assertThat(document().printSetup().workspaceSettings()).containsEntry("print-top-layers", "=2+4");
    }

    @Test
    void polishSlicingFailureLinksToJobDiagnostics() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-copy-errors");
        assertThat(fx(() -> javafx.scene.input.Clipboard.getSystemClipboard().getString()))
                .isNotBlank()
                .isEqualTo(fx(() -> ((Label) node("#print-validation")).getText()));
        click("print-add");
        ready();
        click("print-tab-process");
        var snapshot = document();
        var jobs = fx(() -> ((PrintingPane) node("#printing-workspace")).jobs());
        var status = fx(() -> (Label) node("#print-status"));
        var normalColor = fx(status::getTextFill);
        var provider = new dev.voxelbrew.api.slicer.SlicerProvider() {
            @Override
            public dev.voxelbrew.api.slicer.SlicerDescriptor descriptor() {
                return new dev.voxelbrew.slicer.prusa.PrusaSlicerProvider().descriptor();
            }

            @Override
            public dev.voxelbrew.api.slicer.Slicer create() {
                return (model, window, cancellation, diagnostics) -> {
                    diagnostics.accept("Generating perimeters");
                    throw new java.io.IOException("Slicer exited with 1\nNo first-layer extrusions");
                };
            }
        };
        var failed = fx(() -> jobs.startEmbedded(
                snapshot, provider, dev.voxelbrew.slicer.SlicerInputs.window(Map.of(), Map.of()), false));
        assertThatThrownBy(() -> failed.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        fx(() -> {
            status.applyCss();
            assertThat(status.getText()).isEqualTo("Cięcie nie powiodło się.");
            assertThat(status.getTextFill()).isEqualTo(normalColor);
            return null;
        });
        fx(() -> {
            workbench.layout();
            var link = (Hyperlink) node("#print-job-details");
            assertThat(link.getText()).isEqualTo("Szczegóły znajdziesz na karcie „Zadanie”.");
            var messageEnd = status.localToScene(status.getWidth(), status.getBaselineOffset());
            var linkStart = link.localToScene(0, link.getBaselineOffset());
            assertThat(linkStart.getX()).isGreaterThanOrEqualTo(messageEnd.getX());
            assertThat(linkStart.getY()).isCloseTo(messageEnd.getY(), within(1.0));
            return null;
        });
        click("print-copy-errors");
        assertThat(fx(() -> javafx.scene.input.Clipboard.getSystemClipboard().getString()))
                .isEqualTo(jobs.failureDiagnostic())
                .contains("Slicer exited with 1\nNo first-layer extrusions");
        click("print-job-details");
        assertThat(fx(() -> ((TabPane) node("#print-controls"))
                        .getSelectionModel()
                        .getSelectedItem()
                        .getId()))
                .isEqualTo("print-tab-job");
        fx(() -> {
            var details = (org.fxmisc.richtext.StyleClassedTextArea) node("#print-diagnostics");
            String text = details.getText();
            String timestamp = "\\[\\d{2}:\\d{2}:\\d{2}\\] ";
            assertThat(text)
                    .matches(timestamp + "Plate .*Generating perimeters\n" + timestamp
                            + "Slicer exited with 1\nNo first-layer extrusions");
            assertThat(text).isEqualTo(String.join("\n", jobs.diagnostics()));
            assertThat(details.getCaretPosition()).isEqualTo(text.indexOf('\n') + 1);
            assertThat(details.getStyleOfChar(text.indexOf("No first-layer"))).contains("job-failure");
            assertThat(details.getStyleOfChar(text.indexOf("Generating"))).doesNotContain("job-failure");
            var renderedFailure = (javafx.scene.text.Text) details.lookup(".job-failure");
            assertThat(renderedFailure.getFill()).isNotEqualTo(normalColor);
            details.selectAll();
            assertThat(details.getSelectedText()).isEqualTo(text);
            jobs.clear();
            assertThat(details.getText()).isEmpty();
            assertThat(workbench.lookup("#print-copy-errors").isVisible()).isFalse();
            return null;
        });
    }

    @Test
    void slicedGcodeLocksTabsUntilCleanedAndSurvivesReopenAndExport() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-add");
        ready();
        click("print-tab-job");
        assertThat(fx(() -> workbench.lookup("#print-output"))).isNull();
        assertThat(fx(() -> workbench.lookup("#print-overwrite"))).isNull();
        assertThat(fx(() -> node("#print-clean-slicing").isDisabled())).isTrue();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (fx(() -> node("#print-slice").isDisabled()) && System.nanoTime() < deadline) Thread.sleep(25);
        click("print-slice");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        var lines = document().activeGcode();
        assertThat(lines.isEmpty()).isFalse();
        assertThat(fx(() -> ((TabPane) node("#print-controls"))
                        .getTabs().subList(0, 3).stream().allMatch(Tab::isDisable)))
                .isTrue();
        assertThat(fx(() ->
                        ((TabPane) node("#print-controls")).getSelectionModel().getSelectedIndex()))
                .isEqualTo(3);
        for (String control : List.of("print-target", "print-configure-devices", "print-printer", "print-plate-size")) {
            assertThat(fx(() -> node("#" + control).isDisabled())).as(control).isTrue();
        }
        Path saved = directory.resolve("sliced.vxb");
        fx(() -> workbench.controller().save(saved, false)).get(20, TimeUnit.SECONDS);
        assertThat(DocumentReader.load(saved).activeGcode()).isEqualTo(lines);
        fx(() -> workbench.controller().open(saved)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().result()) == null
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace"))
                        .jobs()
                        .result()
                        .job()
                        .lines()))
                .isEqualTo(lines);
        try (var registry = java.util.ServiceLoader.load(dev.voxelbrew.api.exporter.ExporterProviderRegistry.class)
                .findFirst()
                .orElseThrow()
                .withDirectory(directory)) {
            Path output = directory.resolve("exported.gcode");
            fx(() -> workbench
                            .controller()
                            .exportDocument(
                                    registry.require("gcode"),
                                    dev.voxelbrew.util.testing.FileExportWindows.destination(output, false)))
                    .get(20, TimeUnit.SECONDS);
            assertThat(Files.readAllLines(output)).isEqualTo(lines);
        }
        assertThat(fx(() -> ((TabPane) node("#print-controls"))
                        .getTabs().subList(0, 3).stream().allMatch(Tab::isDisable)))
                .isTrue();
        for (String control : List.of("print-target", "print-configure-devices", "print-printer", "print-plate-size")) {
            assertThat(fx(() -> node("#" + control).isDisabled())).as(control).isTrue();
        }
        var setupBeforeClean = document().printSetup();
        click("print-clean-slicing");
        assertThat(document().printSetup()).isEqualTo(setupBeforeClean);
        for (String control : List.of("print-target", "print-configure-devices", "print-printer", "print-plate-size")) {
            assertThat(fx(() -> node("#" + control).isDisabled())).as(control).isFalse();
        }
        assertThat(document().gcode().isEmpty()).isTrue();
        assertThat(fx(() -> node("#print-clean-slicing").isDisabled())).isTrue();
        assertThat(fx(() ->
                        ((TabPane) node("#print-controls")).getTabs().stream().noneMatch(Tab::isDisable)))
                .isTrue();
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.IDLE);
        click("print-tab-process");
        text("print-layer-height", "0.25");
        assertThat(document().gcode().isEmpty()).isTrue();
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().result()))
                .isNull();
    }

    @Test
    void supportsSwitchDisablesEverythingAndRestoresSavedDefinitions() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-add");
        ready();
        fx(() -> {
            var setup = document().printSetup();
            var process = new ProcessSettings(0.2, 2, 20, true, true, 45, 0.2, 3, 0, 2);
            workbench
                    .controller()
                    .printSetup(setup.withProfile(setup.backendId(), setup.printerId(), setup.materialId(), process)
                            .withSupports(List.of(new SupportVolume(
                                    "manual",
                                    setup.instances().getFirst().id(),
                                    SupportVolume.Role.ENFORCER,
                                    0,
                                    0,
                                    0,
                                    5,
                                    5,
                                    5))));
            return null;
        });
        ready();
        var enabled = document().printSetup();
        click("print-tab-supports");
        click("print-supports-enabled");
        ready();
        assertThat(document().printSetup().supportsDisabled()).isTrue();
        assertThat(document().printSetup().supports()).isEqualTo(enabled.supports());
        assertThat(fx(() -> node("#print-support-apply").isDisabled())).isTrue();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-supports-disabled.png"));
            return null;
        });
        Path saved = directory.resolve("supports-disabled.vxb");
        fx(() -> workbench.controller().save(saved, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(saved)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-tab-supports");
        assertThat(fx(() -> ((CheckBox) node("#print-supports-enabled")).isSelected()))
                .isFalse();
        click("print-supports-enabled");
        ready();
        assertThat(document().printSetup().supportsDisabled()).isFalse();
        assertThat(document().printSetup().supports()).isEqualTo(enabled.supports());
        assertThat(document().printSetup().process()).isEqualTo(enabled.process());
        assertThat(fx(() -> node("#print-support-apply").isDisabled())).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void slicerDepthIsIndependentOfObjectOrderAndPickingUsesVisibleSurface() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        String body =
                fx(() -> workbench.controller().build().bodies().getFirst().id());
        var front = new BodyInstance("front", body, Transform.translation(70, 80, 20));
        var rear = new BodyInstance("rear", body, Transform.translation(70, 80, 0));
        fx(() -> {
            workbench.controller().printSetup(document().printSetup().withInstances(List.of(front, rear)));
            return null;
        });
        ready();
        click("print-view-3d");
        var before = fx(() -> placementMesh().snapshot(null, null));
        fx(() -> {
            workbench.controller().printSetup(document().printSetup().withInstances(List.of(rear, front)));
            return null;
        });
        ready();
        var after = fx(() -> placementMesh().snapshot(null, null));
        assertThat(after.getWidth()).isEqualTo(before.getWidth());
        assertThat(after.getHeight()).isEqualTo(before.getHeight());
        for (int y = 0; y < (int) before.getHeight(); y++) {
            for (int x = 0; x < (int) before.getWidth(); x++) {
                assertThat(after.getPixelReader().getArgb(x, y))
                        .as("Object list order must not change visibility at " + x + "," + y)
                        .isEqualTo(before.getPixelReader().getArgb(x, y));
            }
        }
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-depth-3d.png"));
            return null;
        });
        click("print-view-2d");
        fx(() -> {
            ((ComboBox<String>) node("#print-instance")).setValue("rear");
            var canvas = (javafx.scene.canvas.Canvas) node("#print-canvas");
            robot.mouseMove(canvas.localToScreen(canvas.getWidth() / 2, canvas.getHeight() / 2));
            return null;
        });
        Thread.sleep(150);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        assertThat(fx(() -> ((ComboBox<?>) node("#print-instance")).getValue())).isEqualTo("front");
    }

    @Test
    void orientAllPlacesEveryObjectAndUndoesAsOneEdit() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        assertThat(fx(() -> node("#print-orient-all").isDisabled())).isTrue();
        click("print-add");
        ready();
        click("print-add");
        ready();
        fx(() -> {
            var setup = workbench.controller().snapshot().document().printSetup();
            workbench
                    .controller()
                    .printSetup(setup.withInstances(setup.instances().stream()
                            .map(i -> new BodyInstance(
                                    i.id(),
                                    i.bodyId(),
                                    i.transform()
                                            .compose(Transform.translation(0, 0, 7))
                                            .compose(Transform.rotation(0, 0, 30))))
                            .toList()));
            return null;
        });
        ready();
        var before = document().printSetup().instances();
        click("print-orient-all");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (document().printSetup().instances().equals(before) && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().printSetup().instances().size()).isEqualTo(2);
        for (var instance : document().printSetup().instances()) {
            var mesh = fx(() -> workbench.controller().build().bodies().stream()
                    .filter(b -> b.id().equals(instance.bodyId()))
                    .findFirst()
                    .orElseThrow()
                    .mesh());
            var bounds = MeshGeometry.bounds(MeshGeometry.transform(mesh, instance.transform()));
            assertThat(before).doesNotContain(instance);
            assertThat(bounds.minZ()).isCloseTo(7, org.assertj.core.data.Offset.offset(0.001));
            assertThat(bounds.maxZ()).isCloseTo(12, org.assertj.core.data.Offset.offset(0.001));
        }
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-orient-all.png"));
            workbench.controller().undo();
            return null;
        });
        ready();
        assertThat(document().printSetup().instances()).isEqualTo(before);
    }

    @Test
    void slicerPlateControlsOrientationAndObjectRemoval() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        assertThat(fx(() -> node("#print-remove-plate-plate-1").isDisabled())).isTrue();
        click("print-add");
        ready();
        click("print-auto-orient");
        Thread.sleep(700);
        ready();
        fx(() -> {
            assertThat(stage.getScene().lookup("#print-duplicate")).isNull();
            assertThat(stage.getScene().lookup("#print-face")).isNull();
            assertThat(stage.getScene().lookup("#print-apply-process")).isNull();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-ux-placement.png"));
            return null;
        });
        click("print-remove");
        ready();
        assertThat(document().printSetup().instances().isEmpty()).isTrue();
        click("print-add");
        ready();
        fx(() -> {
            node("#print-canvas").requestFocus();
            return null;
        });
        key(KeyCode.DELETE);
        ready();
        assertThat(document().printSetup().instances().isEmpty()).isTrue();
        click("print-add-plate");
        ready();
        String second = document().printSetup().activePlateId();
        var from = fx(() -> node("#print-plate-plate-1").localToScreen(20, 15));
        var to = fx(() -> node("#print-plate-" + second).localToScreen(20, 15));
        var dragOver = new CountDownLatch(1);
        fx(() -> {
            node("#print-plate-" + second)
                    .addEventFilter(javafx.scene.input.DragEvent.DRAG_OVER, event -> dragOver.countDown());
            return null;
        });
        // Windows native drag-and-drop blocks the JavaFX Robot call until release.
        // Drive this gesture from the test thread so release can reach the OS loop.
        var dragRobot = new java.awt.Robot();
        dragRobot.mouseMove((int) from.getX(), (int) from.getY());
        Thread.sleep(150);
        dragRobot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        try {
            Thread.sleep(150);
            dragRobot.mouseMove((int) from.getX() + 12, (int) from.getY());
            Thread.sleep(200);
            for (int step = 1; step <= 20; step++) {
                double fraction = step / 20.0;
                dragRobot.mouseMove((int) (from.getX() + 12 + (to.getX() - from.getX() - 12) * fraction), (int)
                        (from.getY() + (to.getY() - from.getY()) * fraction));
                Thread.sleep(40);
            }
            assertThat(dragOver.await(5, TimeUnit.SECONDS))
                    .as("The target plate must receive the native drag before release")
                    .isTrue();
            fx(() -> null);
        } finally {
            dragRobot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        }
        Thread.sleep(300);
        ready();
        assertThat(document().printSetup().plates().getFirst().id()).isEqualTo(second);
        assertThat(document().printSetup().activePlateId()).isEqualTo(second);
        click("print-remove-plate-plate-1");
        ready();
        assertThat(document().printSetup().activePlateId()).isEqualTo(second);
        assertThat(document().printSetup().plates().size()).isEqualTo(1);
        assertThat(fx(() -> node("#print-remove-plate-" + second).isDisabled())).isTrue();
        click("print-tab-job");
        assertThat(fx(() -> workbench.lookup("#print-overwrite"))).isNull();
        assertThat(fx(() -> stage.getScene().lookup("#print-export"))).isNull();
    }

    @Test
    void slicerTabsAndJobPreferencesSurviveSaveAndReopen() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-add");
        ready();
        text("print-x", "23");
        click("print-place");
        ready();
        click("print-tab-process");
        text("print-walls", "4");
        click("print-tab-job");
        ready();
        click("print-tab-process");
        text("print-walls", "5");
        click("print-tab-supports");
        text("print-support-width", "7");
        click("print-tab-job");
        Path file = directory.resolve("slicer-settings.vxb");
        var saving = fx(() -> {
            var result = workbench.controller().save(file, false);
            var title = (Label) node("#document-title");
            assertThat(title.getGraphic().getId()).isEqualTo("project-save-progress");
            assertThat(workbench.viewport().isDisabled()).isFalse();
            assertThat(node("#workspaces").isDisabled()).isFalse();
            assertThat(workbench.lookup(".properties-panel").isDisabled()).isTrue();
            return result;
        });
        saving.get(20, TimeUnit.SECONDS);
        ready();
        assertThat(fx(() -> ((Label) node("#document-title")).getGraphic().getId()))
                .isNotEqualTo("project-save-progress");
        assertThat(fx(() -> workbench.lookup(".properties-panel").isDisabled())).isFalse();
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        fx(() -> workbench.controller().open(file)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        ready();
        click("print-tab-job");
        assertThat(fx(() -> workbench.lookup("#print-overwrite"))).isNull();
        click("print-tab-process");
        assertThat(fx(() -> ((TextField) node("#print-walls")).getText())).isEqualTo("5");
        assertThat(document().printSetup().process().walls()).isEqualTo(5);
        click("print-tab-supports");
        assertThat(fx(() -> ((TextField) node("#print-support-width")).getText()))
                .isEqualTo("7");
        click("print-tab-placement");
        assertThat(fx(() -> ((TextField) node("#print-x")).getText())).isEqualTo("23");
        assertThat(document().printSetup().instances().getFirst().transform().matrix()[3])
                .isEqualTo(23);
    }

    @Test
    void printerSelectionPersistsAndUndoRestoresBuildVolume() throws Exception {
        ready();
        Platform.runLater(() -> ((MenuBar) node("#main-menu"))
                .getMenus().stream()
                        .filter(menu -> "menu-printers".equals(menu.getId()))
                        .findFirst()
                        .orElseThrow()
                        .getItems()
                        .stream()
                        .filter(item -> "printers-export-defaults".equals(item.getId()))
                        .findFirst()
                        .orElseThrow()
                        .fire());
        ready();
        fx(() -> {
            var pane = Window.getWindows().stream()
                    .filter(Window::isShowing)
                    .map(window -> window.getScene().lookup("#printer-export-dialog"))
                    .filter(Objects::nonNull)
                    .map(Parent.class::cast)
                    .findFirst()
                    .orElseThrow();
            var confirm = stage.getScene().lookup("#printer-export-confirm");
            assertThat(confirm.isDisabled())
                    .as("Export requires an explicit selection")
                    .isTrue();
            var choice = (CheckBox) pane.lookup("#printer-export-bambu-lab-a1-mini");
            choice.setSelected(true);
            assertThat(confirm.isDisabled()).isFalse();
            ((TextField) pane.lookup("#printer-export-search")).setText("Prusa");
            assertThat(choice.isVisible()).isFalse();
            assertThat(choice.isSelected())
                    .as("Filtering retains explicit selections")
                    .isTrue();
            ((Button) stage.getScene().lookup("#printer-dialog-cancel")).fire();
            return null;
        });
        ready();
        fx(() -> {
            var menu = ((MenuBar) node("#main-menu"))
                    .getMenus().stream()
                            .filter(item -> "menu-printers".equals(item.getId()))
                            .findFirst()
                            .orElseThrow();
            assertThat(menu.getItems().stream().map(MenuItem::getId).toList())
                    .isEqualTo(List.of(
                            "printers-configure-devices",
                            "printers-export-defaults",
                            "printers-open-folder",
                            "printers-reload",
                            "printers-visibility"));
            var reload = menu.getItems().stream()
                    .filter(item -> "printers-reload".equals(item.getId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(reload.getText()).isEqualTo("Reload printers profiles");
            reload.fire();
            return null;
        });
        Platform.runLater(() -> ((MenuBar) node("#main-menu"))
                .getMenus().stream()
                        .filter(menu -> "menu-printers".equals(menu.getId()))
                        .findFirst()
                        .orElseThrow()
                        .getItems()
                        .stream()
                        .filter(item -> "printers-visibility".equals(item.getId()))
                        .findFirst()
                        .orElseThrow()
                        .fire());
        ready();
        fx(() -> {
            var pane = Window.getWindows().stream()
                    .filter(Window::isShowing)
                    .map(window -> window.getScene().lookup("#printer-visibility-dialog"))
                    .filter(Objects::nonNull)
                    .map(Parent.class::cast)
                    .findFirst()
                    .orElseThrow();
            var choices = ((javafx.scene.layout.VBox) pane.lookup("#printer-options"))
                    .getChildren().stream().map(CheckBox.class::cast).toList();
            assertThat(choices.size()).isEqualTo(62);
            ((TextField) pane.lookup("#printer-export-search")).setText("Prusa");
            ((Button) pane.lookup("#printer-deselect-all")).fire();
            assertThat(choices.stream().noneMatch(CheckBox::isSelected)).isTrue();
            assertThat(stage.getScene().lookup("#printer-export-confirm").isDisabled())
                    .as("Hiding all defaults is allowed")
                    .isFalse();
            choices.getFirst().setSelected(true);
            ((Button) pane.lookup("#printer-invert-selection")).fire();
            assertThat(choices.getFirst().isSelected()).isFalse();
            assertThat(choices.stream().filter(CheckBox::isSelected).count()).isEqualTo(61);
            ((Button) pane.lookup("#printer-select-all")).fire();
            assertThat(choices.stream().allMatch(CheckBox::isSelected))
                    .as("Bulk actions include filtered-out printers")
                    .isTrue();
            ((TextField) pane.lookup("#printer-export-search")).clear();
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-visibility-dialog.png"));
            ((Button) stage.getScene().lookup("#printer-dialog-cancel")).fire();
            return null;
        });
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        var original = document().printSetup();
        click("print-printer");
        ready();
        assertThat(fx(() -> node("#print-printer-search").isFocused())).isTrue();
        text("print-printer-search", "no matching printer xyz");
        assertThat(fx(() -> ((ListView<?>) node("#print-printer-results"))
                        .getItems()
                        .isEmpty()))
                .isTrue();
        assertThat(fx(() -> node("#print-printer-confirm").isDisabled())).isTrue();
        key(KeyCode.ESCAPE);
        ready();
        assertThat(document().printSetup())
                .as("Cancel leaves project printer unchanged")
                .isEqualTo(original);
        click("print-printer");
        ready();
        text("print-printer-search", "Bambu");
        key(KeyCode.DOWN);
        assertThat(fx(() -> ((ListView<?>) node("#print-printer-results"))
                        .getSelectionModel()
                        .getSelectedIndex()))
                .isEqualTo(1);
        key(KeyCode.UP);
        assertThat(fx(() -> ((ListView<?>) node("#print-printer-results"))
                        .getSelectionModel()
                        .getSelectedIndex()))
                .isEqualTo(0);
        text("print-printer-search", "  a1 MINI  ");
        assertThat(fx(() -> ((ListView<?>) node("#print-printer-results"))
                        .getItems()
                        .size()))
                .isEqualTo(1);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-search-dialog.png"));
            return null;
        });
        key(KeyCode.ENTER);
        ready();
        assertThat(document().printSetup().printerId()).isEqualTo("bambu-lab-a1-mini");
        assertThat(PrintProfile.resolve(document().printSetup()).printer().usableHeight())
                .isEqualTo(180);
        assertThat(fx(() -> ((Label) node("#print-printer-details")).getText()).contains("180.0"))
                .isTrue();
        click("print-add");
        ready();
        assertThat(fx(() -> node("#print-slice").isDisabled()))
                .as("Selected printer permits slicing")
                .isFalse();
        shortcut(KeyCode.Z, false);
        ready();
        fx(() -> {
            ((MenuBar) node("#main-menu"))
                    .getMenus().stream()
                            .filter(menu -> "menu-printers".equals(menu.getId()))
                            .findFirst()
                            .orElseThrow()
                            .getItems()
                            .stream()
                            .filter(item -> "printers-reload".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            return null;
        });
        ready();
        var selected = document().printSetup();
        assertThat(selected.printerId()).isEqualTo("bambu-lab-a1-mini");
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().printSetup()).isEqualTo(original);
        shortcut(KeyCode.Z, true);
        ready();
        assertThat(document().printSetup()).isEqualTo(selected);
        Path saved = directory.resolve("printer-snapshot.vxb");
        save(saved);
        open(saved);
        ready();
        assertThat(document().printSetup()).isEqualTo(selected);
        click("workspace-print");
        ready();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printer-selector.png"));
            return null;
        });
    }

    @Test
    void slicerSelectedObjectNameStaysAbovePlateObject() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        fx(() -> {
            workbench
                    .controller()
                    .renameBody(document().printSetup().instances().getFirst().bodyId(), "Foo");
            return null;
        });
        ready();
        for (String view : List.of("print-view-2d", "print-view-3d")) {
            click(view);
            ready();
            fx(() -> {
                robot.mouseMove(centerOf("print-canvas"));
                robot.mouseClick(MouseButton.PRIMARY);
                return null;
            });
            ready();
            fx(() -> {
                robot.mouseMove(centerOf("print-add"));
                return null;
            });
            Thread.sleep(1200);
            fx(() -> {
                var label = (Label) node("#print-selected-object-name");
                assertThat(label.isVisible())
                        .as("Selection name stays visible without hovering")
                        .isTrue();
                assertThat(label.getText()).isEqualTo("Foo (1)");
                var bounds = label.localToScreen(label.getBoundsInLocal());
                var object = centerOf("print-canvas");
                assertThat(bounds.getMaxY() < object.getY())
                        .as("Name appears above the selected object")
                        .isTrue();
                assertThat(bounds.getMinX() < object.getX() && bounds.getMaxX() > object.getX())
                        .isTrue();
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                .resolve(view + "-selected-object-name.png"));
                return null;
            });
        }
        click("print-add-plate");
        ready();
        assertThat(fx(() -> workbench.lookup("#print-selected-object-name").isVisible()))
                .as("Empty plate clears the name")
                .isFalse();
    }

    @Test
    void slicerSelectedObjectTooltipAppearsOnHover() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        for (String view : List.of("print-view-2d", "print-view-3d")) {
            click(view);
            ready();
            String id = "print-canvas";
            fx(() -> {
                robot.mouseMove(centerOf(id));
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (!fx(() -> Window.getWindows().stream()
                            .anyMatch(window -> window instanceof Tooltip tip
                                    && tip.isShowing()
                                    && tip.getText().equals("Body 1 (1)")))
                    && System.nanoTime() < deadline) {
                Thread.sleep(40);
            }
            assertThat(fx(() -> Window.getWindows().stream()
                            .anyMatch(window -> window instanceof Tooltip tip
                                    && tip.isShowing()
                                    && tip.getText().equals("Body 1 (1)"))))
                    .as(id + " shows the selected object name")
                    .isTrue();
            fx(() -> {
                for (var window : List.copyOf(Window.getWindows())) {
                    if (window instanceof Tooltip && window.isShowing()) {
                        Screenshot.save(
                                window.getScene(),
                                Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                        .resolve(view + "-object-tooltip.png"));
                    }
                }
                robot.mouseMove(centerOf("print-add"));
                return null;
            });
            Thread.sleep(300);
            fx(() -> {
                var canvas = node("#print-canvas");
                robot.mouseMove(canvas.localToScreen(15, 15));
                return null;
            });
            Thread.sleep(1200);
            assertThat(fx(() -> Window.getWindows().stream()
                            .anyMatch(window -> window instanceof Tooltip tip
                                    && tip.isShowing()
                                    && tip.getText().equals("Body 1 (1)"))))
                    .as("Empty plate space has no object tooltip")
                    .isFalse();
        }
    }

    @Test
    void slicerGeometryExportUsesFileMenu() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        Path target = directory.resolve("geometry.stl");
        click("export");
        chooseExporter("stl");
        text("export-path", target.toString());
        click("export-confirm");
        ready();
        assertThat(Files.exists(target)).isTrue();
    }

    @Test
    void slicerBedTemperatureFollowsSurfaceAndPersistsManualValue() throws Exception {
        Path input = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(input)).get(20, TimeUnit.SECONDS);
        ready();
        var catalog = new DefaultPrinterProfileCatalog(directory.resolve("bed-profiles")).load();
        var hardware = dev.voxelbrew.printer.ProfileHardware.resolve(catalog.require("bambu-lab-a1-mini"));
        fx(() -> {
            var controller = workbench.controller();
            controller.printSetup(controller.snapshot().document().printSetup().withPrinter(hardware));
            return null;
        });
        ready();
        showBedTemperatureProcessTab();
        var surfaces = fx(() -> (ComboBox<?>) node("#print-build-surface"));
        assertThat(fx(surfaces::getValue)).isEqualTo(BedSettings.Surface.TEXTURED_PEI);
        assertThat(fx(() -> surfaces.getItems().stream()
                        .map(BedSettings.Surface.class::cast)
                        .toList()))
                .containsExactly(
                        BedSettings.Surface.TEXTURED_PEI,
                        BedSettings.Surface.SMOOTH_PEI,
                        BedSettings.Surface.SUPERTACK,
                        BedSettings.Surface.HIGH_TEMP,
                        BedSettings.Surface.BAMBU_3D_EFFECT,
                        BedSettings.Surface.CUSTOM);
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("65");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        fx(() -> {
            var label = (Label) node("#print-bed-temperature-label");
            var field = node("#print-bed-temperature");
            var labelBounds = label.localToScene(label.getBoundsInLocal());
            var fieldBounds = field.localToScene(field.getBoundsInLocal());
            assertThat(label.getLabelFor()).isSameAs(field);
            assertThat(labelBounds.getMaxY()).isLessThanOrEqualTo(fieldBounds.getMinY());
            assertThat(labelBounds.getMinX()).isCloseTo(fieldBounds.getMinX(), within(1.0));
            return null;
        });
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(node("#print-bed-settings"), artifacts.resolve("slicer-default-bed-surface.png"));
            return null;
        });
        chooseBuildSurface(BedSettings.Surface.SUPERTACK);
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("45");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        chooseBuildSurface(BedSettings.Surface.BAMBU_3D_EFFECT);
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("60");
        click("print-build-surface");
        key(KeyCode.END);
        assertThat(fx(() -> ((ComboBox<?>) node("#print-build-surface")).getValue()))
                .isEqualTo(BedSettings.Surface.CUSTOM);
        key(KeyCode.ENTER);
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isFalse();
        assertThat(fx(() -> node("#print-nozzle-temperature").isDisabled())).isTrue();
        assertThat(fx(() -> ((FormulaField) node("#print-bed-temperature")).bounds()))
                .isEqualTo(new NumericFieldBounds(0, true, 65, true));
        text("print-bed-temperature", "66");
        key(KeyCode.ENTER);
        assertThat(fx(() -> ((Label) node("#print-bed-temperature-status")).getText()))
                .contains("65");
        assertThat(fx(() -> node("#print-slice-all").isDisabled())).isTrue();
        text("print-bed-temperature", "60+4");
        key(KeyCode.ENTER);
        assertThat(BedSettings.read(document().printSetup()))
                .isEqualTo(new BedSettings(BedSettings.Surface.BAMBU_3D_EFFECT, 64));
        Path saved = directory.resolve("build-surface.vxb");
        fx(() -> workbench.controller().save(saved, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(saved)).get(20, TimeUnit.SECONDS);
        ready();
        showBedTemperatureProcessTab();
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("64");
        fx(() -> {
            Screenshot.save(node("#print-bed-settings"), artifacts.resolve("slicer-bed-temperature.png"));
            return null;
        });
        chooseBuildSurface(BedSettings.Surface.SUPERTACK);
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("45");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        assertThat(BedSettings.read(document().printSetup()).overrideCelsius()).isNull();
        choice("print-material", 1);
        assertThat(document().printSetup().materialId()).isEqualTo("PETG");
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("70");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        click("print-build-surface");
        var unavailable = fx(() -> {
            var combo = (ComboBox<?>) node("#print-build-surface");
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) combo.getSkin();
            var popup = skin.getPopupContent();
            Screenshot.save(popup, artifacts.resolve("slicer-build-surface-options.png"));
            return popup.lookupAll(".list-cell").stream()
                    .map(ListCell.class::cast)
                    .filter(cell -> cell.getItem() == BedSettings.Surface.BAMBU_3D_EFFECT)
                    .findFirst()
                    .orElseThrow();
        });
        assertThat(fx(unavailable::isDisabled)).isTrue();
        assertThat(fx(unavailable::getOpacity)).isLessThan(1.0);
        key(KeyCode.HOME);
        int unavailableIndex = fx(unavailable::getIndex);
        for (int i = 0; i < unavailableIndex; i++) key(KeyCode.DOWN);
        key(KeyCode.ENTER);
        assertThat(BedSettings.read(document().printSetup()).surface()).isEqualTo(BedSettings.Surface.SUPERTACK);
        assertThat(document().printSetup().materialId()).isEqualTo("PETG");
        choice("print-material", 4);
        chooseBuildSurface(BedSettings.Surface.BAMBU_3D_EFFECT);
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("40");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        var snapmaker = ProfileHardware.resolve(catalog.require("snapmaker-u1"));
        fx(() -> {
            var controller = workbench.controller();
            controller.printSetup(controller.snapshot().document().printSetup().withPrinter(snapmaker));
            return null;
        });
        ready();
        assertThat(fx(() -> surfaces.getItems().stream()
                        .map(BedSettings.Surface.class::cast)
                        .toList()))
                .containsExactly(
                        BedSettings.Surface.TEXTURED_PEI,
                        BedSettings.Surface.SMOOTH_PEI,
                        BedSettings.Surface.GRAPHIC_EFFECT,
                        BedSettings.Surface.CUSTOM);
        assertThat(fx(surfaces::getValue)).isNull();
        assertThat(BedSettings.read(document().printSetup()).surface()).isEqualTo(BedSettings.Surface.BAMBU_3D_EFFECT);
        choice("print-material", 0);
        chooseBuildSurface(BedSettings.Surface.GRAPHIC_EFFECT);
        assertThat(fx(surfaces::getValue)).isEqualTo(BedSettings.Surface.GRAPHIC_EFFECT);
        assertThat(fx(() -> ((FormulaField) node("#print-bed-temperature")).getText()))
                .isEqualTo("60");
        click("print-build-surface");
        fx(() -> {
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) surfaces.getSkin();
            Screenshot.save(skin.getPopupContent(), artifacts.resolve("slicer-build-surface-snapmaker.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
    }

    @Test
    void slicerCustomMaterialPreservesTheNozzleFormulaAfterReopening() throws Exception {
        openPrepared("plate-5mm.vxb");
        fx(() -> {
            var controller = workbench.controller();
            controller.parameters(
                    controller.snapshot().document().parameters().put("target", ParameterUnit.NUMBER, "220", ""));
            return null;
        });
        ready();
        click("workspace-print");
        ready();
        click("print-tab-process");
        var field = fx(() -> (FormulaField) node("#print-nozzle-temperature"));
        NumericFieldBounds bounds = fx(field::bounds);
        assertThat(bounds).isEqualTo(new NumericFieldBounds(1, true, 300, true));
        String preset = fx(field::getText);
        assertThat(preset).containsOnlyDigits();
        assertThat(fx(field::isDisabled)).isTrue();
        assertThat(fx(() -> workbench.lookup("#print-nozzle-temperature-reset")))
                .isNull();
        assertThat(fx(() -> workbench.lookup("#print-bed-temperature-reset"))).isNull();
        choice("print-material", 5);
        assertThat(fx(field::isDisabled)).isFalse();

        text("print-nozzle-temperature", "=300 + 1");
        key(KeyCode.ENTER);
        assertThat(fx(() -> ((Label) node("#print-nozzle-temperature-status")).getText()))
                .contains("300");
        assertThat(fx(() -> node("#print-slice-all").isDisabled())).isTrue();
        assertThat(NozzleTemperature.read(document().printSetup()).overrideCelsius())
                .isNull();

        text("print-nozzle-temperature", "=$target + 5");
        key(KeyCode.ENTER);
        assertThat(NozzleTemperature.read(document().printSetup()).overrideCelsius())
                .isEqualTo(225);
        Path saved = directory.resolve("nozzle-temperature.vxb");
        fx(() -> workbench.controller().save(saved, false)).get(20, TimeUnit.SECONDS);
        fx(() -> workbench.controller().open(saved)).get(20, TimeUnit.SECONDS);
        ready();
        click("workspace-print");
        click("print-tab-process");
        assertThat(fx(() -> ((TextField) node("#print-nozzle-temperature")).getText()))
                .isEqualTo("=$target + 5");
        fx(() -> {
            Screenshot.save(
                    node("#print-nozzle-temperature-settings"),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-nozzle-temperature.png"));
            return null;
        });
        choice("print-material", 0);
        assertThat(fx(() -> ((TextField) node("#print-nozzle-temperature")).getText()))
                .isEqualTo(preset);
        assertThat(NozzleTemperature.read(document().printSetup()).overrideCelsius())
                .isNull();
        assertThat(fx(() -> node("#print-nozzle-temperature").isDisabled())).isTrue();
    }

    @Test
    void firstObjectOnAnEmptySlicerAdoptsItsFilamentPreset() throws Exception {
        openPrepared("plate-5mm.vxb");
        fx(() -> {
            var controller = workbench.controller();
            var body = controller.build().bodies().getFirst().id();
            controller.bodyStyle(body, new BodyStyle("petg", "#4C9371"));
            return null;
        });
        ready();
        click("workspace-print");
        ready();
        assertThat(document().printSetup().instances()).isEmpty();
        assertThat(document().printSetup().materialId()).isEqualTo("PLA");
        click("print-add");
        ready();
        click("print-tab-process");
        assertThat(document().printSetup().materialId()).isEqualTo("PETG");
        assertThat(fx(() -> (String) ((ComboBox<?>) node("#print-material")).getValue()))
                .isEqualTo("PETG");
        assertThat(fx(() -> ((TextField) node("#print-nozzle-temperature")).getText()))
                .isEqualTo("240");
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("85");

        choice("print-material", 0);
        click("print-tab-placement");
        click("print-add");
        ready();
        assertThat(document().printSetup().instances()).hasSize(2);
        assertThat(document().printSetup().materialId()).isEqualTo("PLA");
    }

    @Test
    void slicerOffersAdditionalMaterialPresets() throws Exception {
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-tab-process");
        var combo = fx(() -> (ComboBox<?>) node("#print-material"));
        List<String> materials =
                fx(() -> combo.getItems().stream().map(Object::toString).toList());
        assertThat(materials).containsExactly("PLA", "PETG", "ABS", "ASA", "TPU", "custom");
        fx(() -> {
            combo.show();
            return null;
        });
        fx(() -> {
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) combo.getSkin();
            Screenshot.save(
                    skin.getPopupContent(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-material-presets.png"));
            combo.hide();
            return null;
        });
        choice("print-material", materials.indexOf("TPU"));
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        assertThat(fx(() -> ((TextField) node("#print-nozzle-temperature")).getText()))
                .isEqualTo("235");
        assertThat(fx(() -> ((TextField) node("#print-bed-temperature")).getText()))
                .isEqualTo("60");
        assertThat(fx(() -> node("#print-nozzle-temperature").isDisabled())).isTrue();
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
        click("print-material");
        key(KeyCode.END);
        assertThat(fx(combo::getValue)).isEqualTo("custom");
        assertThat(CustomTemperatures.selected(document().printSetup())).isFalse();
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        key(KeyCode.ESCAPE);
        assertThat(fx(combo::getValue)).isEqualTo("TPU");
        click("print-material");
        var custom = fx(() -> {
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) combo.getSkin();
            return skin.getPopupContent().lookupAll(".list-cell").stream()
                    .map(ListCell.class::cast)
                    .filter(cell -> "custom".equals(cell.getItem()))
                    .findFirst()
                    .orElseThrow();
        });
        fx(() -> {
            var bounds = custom.localToScreen(custom.getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        ready();
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        assertThat(CustomTemperatures.selected(document().printSetup())).isTrue();
        assertThat(fx(() -> ((ComboBox<?>) node("#print-build-surface")).getValue()))
                .isEqualTo(BedSettings.Surface.CUSTOM);
        assertThat(BedSettings.read(document().printSetup()))
                .isEqualTo(new BedSettings(BedSettings.Surface.TEXTURED_PEI, 60));
        assertThat(fx(() -> node("#print-nozzle-temperature").isDisabled())).isFalse();
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isFalse();
        var surfaces = fx(() -> (ComboBox<?>) node("#print-build-surface"));
        var skin = fx(() -> (javafx.scene.control.skin.ComboBoxListViewSkin<?>) surfaces.getSkin());
        assertThat(fx(() -> ((Labeled) skin.getDisplayNode()).getText())).isEqualTo("Custom");
        click("print-build-surface");
        fx(() -> {
            var popup = skin.getPopupContent();
            var cells = popup.lookupAll(".list-cell").stream()
                    .map(ListCell.class::cast)
                    .filter(cell -> !cell.isEmpty())
                    .toList();
            assertThat(cells.stream().map(Labeled::getText))
                    .containsExactlyInAnyOrder("Textured PEI", "Smooth PEI", "Custom");
            assertThat(cells.stream().filter(cell -> !cell.isDisabled()).map(Labeled::getText))
                    .containsExactly("Custom");
            Screenshot.save(
                    popup,
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-custom-material-surfaces.png"));
            return null;
        });
        key(KeyCode.HOME);
        key(KeyCode.ENTER);
        assertThat(fx(surfaces::getValue)).isEqualTo(BedSettings.Surface.CUSTOM);
        assertThat(BedSettings.read(document().printSetup()))
                .isEqualTo(new BedSettings(BedSettings.Surface.TEXTURED_PEI, 60));
        assertThat(fx(combo::getValue)).isEqualTo("custom");
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isFalse();
        String oldPlate = document().printSetup().activePlateId();
        click("print-add-plate");
        ready();
        assertThat(document().printSetup().activePlateId()).isNotEqualTo(oldPlate);
        click("print-material");
        key(KeyCode.HOME);
        assertThat(fx(combo::getValue)).isEqualTo("PLA");
        click("print-plate-" + oldPlate);
        ready();
        assertThat(document().printSetup().activePlateId()).isEqualTo(oldPlate);
        assertThat(fx(combo::getValue)).isEqualTo("custom");
        assertThat(document().printSetup().materialId()).isEqualTo("TPU");
        fx(() -> {
            var controller = workbench.controller();
            controller.printSetup(new BedSettings(BedSettings.Surface.SMOOTH_PEI, null)
                    .apply(controller.snapshot().document().printSetup()));
            return null;
        });
        ready();
        assertThat(fx(surfaces::getValue)).isEqualTo(BedSettings.Surface.CUSTOM);
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isFalse();
        click("print-build-surface");
        key(KeyCode.HOME);
        key(KeyCode.ENTER);
        assertThat(BedSettings.read(document().printSetup()))
                .isEqualTo(new BedSettings(BedSettings.Surface.SMOOTH_PEI, null));
        text("print-bed-temperature", "55");
        key(KeyCode.ENTER);
        assertThat(BedSettings.read(document().printSetup()))
                .isEqualTo(new BedSettings(BedSettings.Surface.SMOOTH_PEI, 55));
        choice("print-material", materials.indexOf("TPU"));
        chooseBuildSurface(BedSettings.Surface.TEXTURED_PEI);
        assertThat(fx(surfaces::getValue)).isEqualTo(BedSettings.Surface.TEXTURED_PEI);
        assertThat(fx(() -> node("#print-bed-temperature").isDisabled())).isTrue();
    }

    private void chooseBuildSurface(BedSettings.Surface surface) throws Exception {
        int index =
                fx(() -> ((ComboBox<?>) node("#print-build-surface")).getItems().indexOf(surface));
        assertThat(index).as("Visible build surface %s", surface).isNotNegative();
        choice("print-build-surface", index);
    }

    private void showBedTemperatureProcessTab() throws Exception {
        fx(() -> {
            ((TabPane) node("#workspaces")).getSelectionModel().select(1);
            return null;
        });
        ready();
        fx(() -> {
            workbench.applyCss();
            workbench.layout();
            var tabs = (TabPane) node("#print-controls");
            tabs.getSelectionModel()
                    .select(tabs.getTabs().stream()
                            .filter(tab -> "print-tab-process".equals(tab.getId()))
                            .findFirst()
                            .orElseThrow());
            workbench.applyCss();
            workbench.layout();
            return null;
        });
    }

    @Test
    void sliceAllPlatesStoresSeparateJobsWithoutChangingSelection() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        click("print-add-plate");
        ready();
        click("print-add");
        ready();
        fx(() -> {
            var controller = workbench.controller();
            controller.printSetup(new BedSettings(BedSettings.Surface.TEXTURED_PEI, 53)
                    .apply(controller.snapshot().document().printSetup()));
            return null;
        });
        Path saved = directory.resolve("all-plates.vxb");
        save(saved);
        var original = document().printSetup();
        click("print-tab-job");
        click("print-slice-all");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        fx(() -> {
            var slider = (Slider) node("#print-layer");
            assertThat(slider.getMax() > 0).isTrue();
            assertThat(slider.getValue())
                    .as("New slice opens at the final layer")
                    .isEqualTo(slider.getMax());
            return null;
        });
        assertThat(document().printSetup().activePlateId()).isEqualTo(original.activePlateId());
        assertThat(document().gcode().keySet())
                .isEqualTo(original.plates().stream().map(PrintPlate::id).collect(java.util.stream.Collectors.toSet()));
        assertThat(document().gcode().values())
                .allSatisfy(lines -> assertThat(lines)
                        .anyMatch(line -> line.matches("M(?:140|190) S53(?:\\s.*)?"))
                        .noneMatch(line -> line.matches("M(?:140|190) S60(?:\\s.*)?")));
        assertThat(Files.exists(directory.resolve("all-plates-1-Plate 1.gcode")))
                .isFalse();
        assertThat(Files.exists(directory.resolve("all-plates-2-Plate 2.gcode")))
                .isFalse();
    }

    @Test
    void autoArrangeMovesActivePlateAndUndoesTogether() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        text("print-z", "7");
        click("print-place");
        ready();
        click("print-add");
        ready();
        text("print-z", "13");
        click("print-place");
        ready();
        var original = document().printSetup();
        var mesh = fx(() -> workbench.controller().build().bodies().getFirst().mesh());
        var beforeHeights = original.instances().stream()
                .map(instance -> MeshGeometry.bounds(MeshGeometry.transform(mesh, instance.transform()))
                        .minZ())
                .toList();
        assertThat(beforeHeights).containsExactly(7.0, 13.0);
        click("print-auto-arrange");
        ready();
        var arranged = document().printSetup();
        assertThat(arranged).isNotEqualTo(original);
        assertThat(arranged.instances().size()).isEqualTo(original.instances().size());
        var bounds = arranged.instances().stream()
                .map(instance -> MeshGeometry.bounds(MeshGeometry.transform(mesh, instance.transform())))
                .toList();
        var left = bounds.getFirst();
        var right = bounds.getLast();
        assertThat(right.minX() - left.maxX()).isCloseTo(2, org.assertj.core.data.Offset.offset(1e-7));
        assertThat(right.minY()).isCloseTo(left.minY(), org.assertj.core.data.Offset.offset(1e-7));
        assertThat(left.minZ()).isCloseTo(0, org.assertj.core.data.Offset.offset(1e-7));
        assertThat(right.minZ()).isCloseTo(0, org.assertj.core.data.Offset.offset(1e-7));
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "auto-arrange-on-bed.png"));
            return null;
        });
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().printSetup()).isEqualTo(original);
    }

    @Test
    void slicerInstanceNamesFollowBodyRenamesAndUndo() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var setup = document().printSetup();
        var body = setup.instances().getFirst().bodyId();
        fx(() -> {
            workbench.controller().renameBody(body, "Foo");
            return null;
        });
        ready();
        assertThat(document().printSetup())
                .as("Renaming preserves instance identities")
                .isEqualTo(setup);
        assertThat(fx(() ->
                        ((ComboBox<?>) node("#print-instance")).getButtonCell().getText()))
                .isEqualTo("Foo (1)");
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(fx(() ->
                        ((ComboBox<?>) node("#print-instance")).getButtonCell().getText()))
                .isEqualTo("Body 1 (1)");
    }

    @Test
    void slicerRotationGizmosPreviewCommitUndoAndCancel() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var original = document().printSetup();
        assertThat(fx(() -> ((CheckBox) node("#print-show-rotation-gizmos")).isSelected()))
                .isFalse();
        assertThat(slicerHasRing("#728ef5")).isFalse();
        click("print-show-rotation-gizmos");
        for (String view : List.of("print-view-2d", "print-view-3d")) {
            click(view);
            assertThat(slicerHasRing("#728ef5")).isTrue();
            assertThat(slicerHasRing("#e46969")).isEqualTo(view.equals("print-view-3d"));
            assertThat(slicerHasRing("#57ad74")).isEqualTo(view.equals("print-view-3d"));
            var start = fx(() -> {
                var canvas = (javafx.scene.canvas.Canvas) node("#print-canvas");
                var image = canvas.getParent().snapshot(null, null);
                Point2D best = null;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        var color = image.getPixelReader().getColor(x, y);
                        if (Math.abs(color.getRed() - 114 / 255.0) < .025
                                && Math.abs(color.getGreen() - 142 / 255.0) < .025
                                && color.getBlue() > .94
                                && (best == null || x - y > best.getX() - best.getY())) {
                            best = new Point2D(x, y);
                        }
                    }
                }
                assertThat(best).as("Z ring is rendered").isNotNull();
                return canvas.localToScreen(best);
            });
            for (boolean cancel : List.of(false, true)) {
                fx(() -> {
                    robot.mouseMove(start);
                    return null;
                });
                Thread.sleep(150);
                fx(() -> {
                    robot.keyPress(KeyCode.SHIFT);
                    robot.mousePress(MouseButton.PRIMARY);
                    return null;
                });
                Thread.sleep(100);
                fx(() -> {
                    robot.mouseMove(start.add(10, 45));
                    return null;
                });
                Thread.sleep(150);
                assertThat(document().printSetup())
                        .as("Rotation preview is transient")
                        .isEqualTo(original);
                if (cancel) key(KeyCode.ESCAPE);
                fx(() -> {
                    robot.mouseRelease(MouseButton.PRIMARY);
                    robot.keyRelease(KeyCode.SHIFT);
                    return null;
                });
                ready();
                if (cancel) assertThat(document().printSetup()).isEqualTo(original);
                else {
                    assertThat(document().printSetup())
                            .as("Ring drag commits rotation")
                            .isNotEqualTo(original);
                    var matrix = document()
                            .printSetup()
                            .instances()
                            .getFirst()
                            .transform()
                            .matrix();
                    double angle = Math.toDegrees(Math.atan2(matrix[4], matrix[0]));
                    assertThat(angle).isCloseTo(Math.rint(angle / 15) * 15, org.assertj.core.data.Offset.offset(1e-7));
                    Path saved = directory.resolve("rotated-" + view + ".vxb");
                    save(saved);
                    assertThat(DocumentReader.load(saved).printSetup())
                            .isEqualTo(document().printSetup());
                    fx(() -> {
                        Screenshot.save(
                                stage.getScene(),
                                Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                        .resolve("slicer-gizmos-" + view + ".png"));
                        return null;
                    });
                    shortcut(KeyCode.Z, false);
                    ready();
                    assertThat(document().printSetup())
                            .as("One undo restores rotation")
                            .isEqualTo(original);
                }
            }
        }
        text("print-rotate-x", "30");
        click("print-place");
        ready();
        var tilted = document().printSetup();
        long worldFrame = slicerFrame("#print-placement-overlay");
        choice("print-rotation-space", 1);
        assertThat(slicerFrame("#print-placement-overlay"))
                .as("Local rings follow object orientation")
                .isNotEqualTo(worldFrame);
        assertThat(document().printSetup()).as("Coordinate mode is transient").isEqualTo(tilted);
        assertThat(fx(() -> ((CheckBox) node("#print-gizmo-local")).isSelected()))
                .isTrue();
        click("print-gizmo-local");
        assertThat(fx(() -> ((ComboBox<?>) node("#print-rotation-space")).getValue()))
                .isEqualTo(PrintRotationGizmo.Space.WORLD);
        assertThat(slicerFrame("#print-placement-overlay"))
                .as("World rings keep their plate alignment")
                .isEqualTo(worldFrame);
        click("print-gizmo-local");
        assertThat(fx(() -> ((ComboBox<?>) node("#print-rotation-space")).getValue()))
                .isEqualTo(PrintRotationGizmo.Space.LOCAL);
        assertThat(document().printSetup()).isEqualTo(tilted);
        choice("print-rotation-space", 0);
        shortcut(KeyCode.Z, false);
        ready();
        click("print-show-rotation-gizmos");
        assertThat(slicerHasRing("#728ef5")).isFalse();
        assertThat(slicerHasRing("#e46969")).isFalse();
        assertThat(slicerHasRing("#57ad74")).isFalse();
        assertThat(document().printSetup()).isEqualTo(original);
    }

    @Test
    void plateNamesEditInlineCancelUndoAndPersist() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var original = document().printSetup();
        click("print-tab-job");
        doubleClickPlate("plate-1");
        key(KeyCode.ENTER);
        assertThat(document().printSetup())
                .as("Unchanged names do not modify the design")
                .isEqualTo(original);
        doubleClickPlate("plate-1");
        text("print-plate-name", "Assembly");
        key(KeyCode.ENTER);
        ready();
        assertThat(document().printSetup().activePlate().name()).isEqualTo("Assembly");
        assertThat(document().printSetup().instances()).isEqualTo(original.instances());
        assertThat(fx(() ->
                        ((ToggleButton) node("#print-plate-plate-1")).getText().startsWith("Assembly")))
                .isTrue();
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().printSetup()).isEqualTo(original);
        doubleClickPlate("plate-1");
        text("print-plate-name", "Discarded");
        key(KeyCode.ESCAPE);
        assertThat(document().printSetup()).isEqualTo(original);
        assertThat(fx(() -> workbench.lookup("#print-plate-name"))).isNull();
        doubleClickPlate("plate-1");
        text("print-plate-name", "");
        key(KeyCode.ENTER);
        assertThat(fx(() -> node("#print-plate-name"))).isNotNull();
        assertThat(document().printSetup()).isEqualTo(original);
        click("print-view-2d");
        assertThat(fx(() -> workbench.lookup("#print-plate-name"))).isNull();
        click("print-add-plate");
        ready();
        doubleClickPlate("plate-1");
        text("print-plate-name", "Assembly");
        key(KeyCode.ENTER);
        ready();
        assertThat(document().printSetup().selectPlate("plate-1").activePlate().name())
                .isEqualTo("Assembly");
        Path saved = directory.resolve("named-plates.vxb");
        save(saved);
        var expected = document().printSetup();
        assertThat(DocumentReader.load(saved).printSetup()).isEqualTo(expected);
        open(saved);
        ready();
        assertThat(document().printSetup()).isEqualTo(expected);
        click("workspace-print");
        assertThat(fx(() ->
                        ((ToggleButton) node("#print-plate-plate-1")).getText().startsWith("Assembly")))
                .isTrue();
    }

    private boolean slicerHasRing(String hex) throws Exception {
        return fx(() -> {
            var expected = javafx.scene.paint.Color.web(hex);
            var image = node("#print-canvas").getParent().snapshot(null, null);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    var color = image.getPixelReader().getColor(x, y);
                    if (Math.abs(color.getRed() - expected.getRed()) < .01
                            && Math.abs(color.getGreen() - expected.getGreen()) < .01
                            && Math.abs(color.getBlue() - expected.getBlue()) < .01) {
                        return true;
                    }
                }
            }
            return false;
        });
    }

    private void doubleClickPlate(String id) throws Exception {
        doubleClick("print-plate-" + id);
        assertThat(fx(() -> node("#print-plate-name"))).isNotNull();
    }

    private void doubleClick(String id) throws Exception {
        doubleClick(centerOf(id));
    }

    private void doubleClick(Point2D point) throws Exception {
        fx(() -> {
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        // Give GTK time to deliver the first native click before sending the second.
        Thread.sleep(90);
        fx(() -> {
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(180);
    }

    @Test
    void slicerViewCubeNavigatesBothModesWithoutEditingPlacement() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var initial = document();
        assertThat(fx(() -> node("#print-view-cube").isVisible())).isTrue();
        click("print-view-3d");
        var top = fx(() -> {
            var face = node("#print-view-cube").lookup("#view-cube-top");
            var bounds = face.localToScreen(face.getBoundsInLocal());
            return new javafx.geometry.Point2D(bounds.getCenterX(), bounds.getCenterY());
        });
        fx(() -> {
            robot.mouseMove(top);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
        assertThat(fx(() -> ((RadioButton) node("#print-view-2d")).isSelected()))
                .isTrue();
        click("print-view-3d");
        var home =
                fx(() -> (javafx.scene.control.Button) node("#print-view-cube").lookup("#view-cube-home"));
        fx(() -> {
            home.fire();
            return null;
        });
        assertThat(fx(() -> ((RadioButton) node("#print-view-3d")).isSelected()))
                .isTrue();
        assertThat(document()).as("View navigation must not edit placement").isEqualTo(initial);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-view-cube.png"));
            return null;
        });
    }

    @Test
    void slicerCameraMatchesDesignerGesturesWithoutEditingPlacement() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var initial = document();
        for (String view : List.of("print-view-2d", "print-view-3d")) {
            click(view);
            for (var button : List.of(MouseButton.SECONDARY, MouseButton.MIDDLE, MouseButton.PRIMARY)) {
                long before = slicerFrame("#print-canvas");
                slicerCameraGesture(button, false);
                assertThat(slicerFrame("#print-canvas"))
                        .as(view + " / " + button)
                        .isNotEqualTo(before);
                assertThat(document()).as("Camera changes are transient").isEqualTo(initial);
            }
            long before = slicerFrame("#print-canvas");
            slicerCameraGesture(MouseButton.MIDDLE, true);
            assertThat(slicerFrame("#print-canvas")).as("Shift+middle pans").isNotEqualTo(before);
            before = slicerFrame("#print-canvas");
            var center = centerOf("print-canvas");
            fx(() -> {
                robot.mouseMove(center);
                robot.mouseWheel(-4);
                return null;
            });
            Thread.sleep(150);
            assertThat(slicerFrame("#print-canvas")).as("Wheel zooms").isNotEqualTo(before);
            assertThat(document()).isEqualTo(initial);
            click("print-fit-view");
            var part = fx(() -> {
                var canvas = (javafx.scene.canvas.Canvas) node("#print-canvas");
                var image = canvas.getParent().snapshot(null, null);
                double x = 0, y = 0;
                int count = 0;
                for (int row = 0; row < image.getHeight(); row++) {
                    for (int col = 0; col < image.getWidth(); col++) {
                        var color = image.getPixelReader().getColor(col, row);
                        if (color.getBlue() > .5 && color.getGreen() > .4 && color.getRed() < .4) {
                            x += col;
                            y += row;
                            count++;
                        }
                    }
                }
                assertThat(count > 10)
                        .as("Object is visible after camera navigation")
                        .isTrue();
                return canvas.localToScreen(x / count, y / count);
            });
            fx(() -> {
                robot.mouseMove(part);
                robot.mousePress(MouseButton.PRIMARY);
                return null;
            });
            Thread.sleep(80);
            fx(() -> {
                robot.mouseMove(part.add(25, -15));
                return null;
            });
            Thread.sleep(80);
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
            ready();
            assertThat(document().printSetup())
                    .as("Object dragging works after camera navigation")
                    .isNotEqualTo(initial.printSetup());
            shortcut(KeyCode.Z, false);
            ready();
            assertThat(document()).as("Camera gestures do not add undo steps").isEqualTo(initial);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                .resolve("slicer-camera-" + view + ".png"));
                return null;
            });
        }
    }

    @Test
    void slicerKeepsTheSameSharpMeshAfterNavigationStops() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        click("print-tab-placement");
        click("print-add");
        click("print-view-3d");
        ready();
        var rendered = new CompletableFuture<javafx.scene.image.Image>();
        var idle = new CompletableFuture<Boolean>();
        fx(() -> {
            var canvas = node("#print-canvas");
            var mesh = placementMesh();
            var overlay = node("#print-placement-overlay");
            assertThat(mesh.isVisible()).isTrue();
            assertThat(overlay.isVisible()).isTrue();
            overlay.visibleProperty().addListener((o, before, visible) -> {
                if (!visible && !rendered.isDone()) {
                    Platform.runLater(() -> rendered.complete(mesh.snapshot(null, null)));
                } else if (visible && rendered.isDone()) {
                    idle.complete(true);
                }
            });
            // Trigger a navigation frame at the same zoom for a pixel-for-pixel projection comparison.
            canvas.fireEvent(new ScrollEvent(
                    ScrollEvent.SCROLL,
                    100,
                    100,
                    100,
                    100,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    0,
                    0,
                    0,
                    0,
                    ScrollEvent.HorizontalTextScrollUnits.NONE,
                    0,
                    ScrollEvent.VerticalTextScrollUnits.NONE,
                    0,
                    0,
                    null));
            return null;
        });
        var moving = rendered.get(10, TimeUnit.SECONDS);
        idle.get(10, TimeUnit.SECONDS);
        var stationary = fx(() -> {
            assertThat(placementMesh().isVisible()).isTrue();
            return placementMesh().snapshot(null, null);
        });
        var pixels = placementPixels(stationary);
        assertThat(pixels).containsExactly(placementPixels(moving));
        assertThat(Arrays.stream(pixels).filter(color -> color == 0xff4299c7).count())
                .as("Selected body face pixels")
                .isGreaterThan(10);
        assertThat(Arrays.stream(pixels).distinct().count())
                .as("Antialiased shades between faces, outlines and background")
                .isGreaterThan(3);
    }

    private int[] placementPixels(javafx.scene.image.Image image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        var pixels = new int[width * height];
        image.getPixelReader()
                .getPixels(0, 0, width, height, javafx.scene.image.PixelFormat.getIntArgbInstance(), pixels, 0, width);
        return pixels;
    }

    private PrintNavigationView placementMesh() {
        return (PrintNavigationView) node("#print-canvas").getParent().getChildrenUnmodifiable().stream()
                .filter(PrintNavigationView.class::isInstance)
                .findFirst()
                .orElseThrow();
    }

    private void slicerCameraGesture(MouseButton button, boolean shift) throws Exception {
        var start = fx(() -> node("#print-canvas").localToScreen(15, 15));
        fx(() -> {
            robot.mouseMove(start);
            if (shift) robot.keyPress(KeyCode.SHIFT);
            robot.mousePress(button);
            return null;
        });
        Thread.sleep(80);
        fx(() -> {
            robot.mouseMove(start.add(40, 20));
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mouseRelease(button);
            if (shift) robot.keyRelease(KeyCode.SHIFT);
            return null;
        });
        Thread.sleep(100);
    }

    private long slicerFrame(String selector) throws Exception {
        return fx(() -> {
            var image = node(selector).snapshot(null, null);
            long hash = 1;
            for (int y = 0; y < image.getHeight(); y += 2) {
                for (int x = 0; x < image.getWidth(); x += 2) {
                    hash = 31 * hash + image.getPixelReader().getArgb(x, y);
                }
            }
            return hash;
        });
    }

    @Test
    void slicerPlateDraggingAndMultiplePlatesPersist() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var before = document().printSetup().instances().getFirst();
        var center = centerOf("print-canvas");
        fx(() -> {
            robot.mouseMove(center);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(120);
        fx(() -> {
            robot.mouseMove(center.add(35, -20));
            return null;
        });
        Thread.sleep(120);
        assertThat(document().printSetup().instances().getFirst())
                .as("Drag stays transient")
                .isEqualTo(before);
        var displacement = fx(() -> {
            var moving = (PrintNavigationView) node("#print-canvas").getParent().getChildrenUnmodifiable().stream()
                    .filter(PrintNavigationView.class::isInstance)
                    .findFirst()
                    .orElseThrow();
            assertThat(moving.isVisible())
                    .as("Retained placement preview while the button is held")
                    .isTrue();
            var part = moving.getRoot().lookup("MeshView");
            return part.localToScreen(Point3D.ZERO).subtract(part.getParent().localToScreen(Point3D.ZERO));
        });
        assertThat(displacement.distance(35, -20))
                .as("Part follows the pointer during the drag")
                .isLessThan(2);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        ready();
        var moved = document().printSetup().instances().getFirst();
        assertThat(moved.transform().matrix()[3] > before.transform().matrix()[3])
                .isTrue();
        assertThat(moved.transform().matrix()[7] > before.transform().matrix()[7])
                .isTrue();
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().printSetup().instances().getFirst())
                .as("One undo restores placement")
                .isEqualTo(before);
        final var dragCenter = centerOf("print-canvas");
        fx(() -> {
            robot.mouseMove(dragCenter);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        fx(() -> {
            robot.mouseMove(dragCenter.add(25, 20));
            return null;
        });
        key(KeyCode.ESCAPE);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        assertThat(document().printSetup().instances().getFirst())
                .as("Escape discards placement")
                .isEqualTo(before);
        click("print-add-plate");
        ready();
        assertThat(document().printSetup().plates().size()).isEqualTo(2);
        assertThat(document().printSetup().instances().isEmpty()).isTrue();
        click("print-add");
        ready();
        assertThat(document().printSetup().instances().size()).isEqualTo(1);
        click("print-plate-plate-1");
        ready();
        assertThat(document().printSetup().instances().getFirst()).isEqualTo(before);
        Path saved = directory.resolve("multiple-plates.vxb");
        save(saved);
        assertThat(DocumentReader.load(saved).printSetup()).isEqualTo(document().printSetup());
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                .resolve("slicer-plates-" + palette + ".png"));
                return null;
            });
        }
        click("print-tab-process");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts")).resolve("slicer-process-help.png"));
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> node("#print-slice").isDisabled()) && System.nanoTime() < deadline) Thread.sleep(25);
        click("print-slice");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        assertThat(document().activeGcode().isEmpty()).isFalse();
        assertThat(Files.exists(saved.resolveSibling("multiple-plates-1-Plate 1.gcode")))
                .isFalse();
        click("print-legend");
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"))
                                .resolve("slicer-preview-" + palette + ".png"));
                return null;
            });
        }
        click("print-preview");
        assertThat(fx(() -> workbench.lookup("#print-layer").getParent().isVisible()))
                .isFalse();
    }

    @Test
    void processUsesTheDefaultSlicerAndFallsBackAfterRemoval() throws Exception {
        var prepared = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(prepared)).get(20, TimeUnit.SECONDS);
        ready();
        var store = new SlicerInstallationStore(configuration);
        var first = new SlicerInstallation(UUID.randomUUID(), "prusa-slicer", "First slicer", "2.7.2", "", Map.of());
        var second = new SlicerInstallation(UUID.randomUUID(), "prusa-slicer", "Lab slicer", "2.7.2", "", Map.of());
        store.save(first);
        store.save(second);
        Runnable closeSettings = () -> node(".dialog-overlay").lookupAll(".button").stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(button -> "Close".equals(button.getText()))
                .findFirst()
                .orElseThrow()
                .fire();
        fx(() -> {
            ((TabPane) node("#workspaces")).getSelectionModel().select(1);
            workbench.applyCss();
            workbench.layout();
            var tabs = (TabPane) node("#print-controls");
            tabs.getSelectionModel()
                    .select(tabs.getTabs().stream()
                            .filter(tab -> "print-tab-process".equals(tab.getId()))
                            .findFirst()
                            .orElseThrow());
            ((PrintingPane) node("#printing-workspace")).reloadSlicers();
            workbench.applyCss();
            workbench.layout();
            assertThat(((ComboBox<?>) node("#print-backend")).getValue()).isEqualTo(first);
            return null;
        });

        Platform.runLater(() -> command(workbench, "slicer-settings").fire());
        fx(() -> {
            var list = (ListView<?>) node("#slicer-installations");
            list.getSelectionModel().select(list.getItems().indexOf(second));
            var setDefault = (Button) node("#slicer-installation-set-default");
            setDefault.fire();
            assertThat(setDefault.isDisabled()).isTrue();
            list.getScene().getRoot().applyCss();
            list.getScene().getRoot().layout();
            Screenshot.save(
                    list.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "default-slicer.png"));
            closeSettings.run();
            assertThat(((ComboBox<?>) node("#print-backend")).getValue()).isEqualTo(second);
            return null;
        });

        Platform.runLater(() -> command(workbench, "slicer-settings").fire());
        Platform.runLater(() -> {
            var list = (ListView<?>) node("#slicer-installations");
            list.getSelectionModel().select(list.getItems().indexOf(second));
            ((Button) node("#slicer-installation-remove")).fire();
        });
        fx(() -> {
            ((Button) node("#slicer-installation-remove-confirm")).fire();
            return null;
        });
        fx(() -> {
            closeSettings.run();
            assertThat(((ComboBox<?>) node("#print-backend")).getValue()).isEqualTo(first);
            return null;
        });
    }

    @Test
    void namedSlicerInstallationsAreCheckedBeforeTheyCanBeSelected() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        click("workspace-print");
        ready();
        click("print-add");
        ready();
        var store = new dev.voxelbrew.slicer.SlicerInstallationStore(configuration);

        click("menu-slicer");
        click("slicer-settings");
        fx(() -> {
            var edit = node("#slicer-installation-edit");
            var remove = node("#slicer-installation-remove");
            var add = node("#slicer-installation-add");
            var provider = node("#slicer-installation-provider");
            assertThat(remove.getParent()).isSameAs(edit.getParent());
            assertThat(add.getParent()).isSameAs(provider.getParent());
            assertThat(add.localToScene(0, 0).getY())
                    .isGreaterThan(remove.localToScene(0, 0).getY());
            return null;
        });
        var bundled = store.load().stream()
                .filter(installation -> installation.bundled())
                .toList();
        if (!bundled.isEmpty()) {
            assertThat(bundled)
                    .extracting(installation -> installation.name())
                    .containsExactly("OrcaSlicer", "PrusaSlicer");
            assertThat(fx(() -> node("#slicer-installation-edit").isDisabled())).isTrue();
            assertThat(fx(() -> node("#slicer-installation-remove").isDisabled()))
                    .isTrue();
            assertThat(fx(() -> ((Label) node("#slicer-installation-status")).getText()))
                    .contains("Bundled and read-only");
        }
        if (dev.voxelbrew.slicer.internal.SlicerDownload.find("prusa-slicer").isPresent() && bundled.isEmpty()) {
            chooseSlicerProvider("prusa-slicer");
            fx(() -> {
                var install = (Button) node("#slicer-installation-download");
                assertThat(install.isVisible()).isTrue();
                assertThat(install.getText()).contains("MiB");
                assertThat(install.getWidth()).isGreaterThanOrEqualTo(Math.floor(install.prefWidth(-1)));
                Screenshot.save(
                        stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-download.png"));
                return null;
            });
        }
        openPrusaInstallation("Prusa first");
        assertSlicerInstallationRejected("export-check", "Choose a slicer executable");
        assertThat(store.load()).allMatch(dev.voxelbrew.slicer.SlicerInstallation::bundled);
        text("slicer-input-executable", "missing-voxelbrew-test-slicer.exe");
        assertSlicerInstallationRejected("export-confirm", "missing-voxelbrew-test-slicer.exe");
        assertThat(store.load()).allMatch(dev.voxelbrew.slicer.SlicerInstallation::bundled);
        String executable = PrusaSlicerBackend.defaultExecutable().toString();
        click("slicer-input-executable-discover");
        long discoveryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (fx(() -> node("#slicer-use-executable").isDisabled()) && System.nanoTime() < discoveryDeadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> node("#slicer-use-executable").isDisabled())).isFalse();
        String candidate = fx(() -> ((ListView<?>) node("#slicer-discovered-executables"))
                .getSelectionModel()
                .getSelectedItem()
                .toString());
        click("slicer-use-executable");
        assertThat(fx(() -> ((TextField) node("#slicer-input-executable")).getText()))
                .isEqualTo(candidate);
        assertThat(fx(() -> ((Button) node("#export-check")).getText())).isEqualTo("Test");
        assertThat(fx(() -> ((Button) node("#export-confirm")).getText())).isEqualTo("Save");
        click("export-check");
        long checkDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!fx(() -> stage.getScene().lookup("#export-check-status") instanceof Label label && label.isVisible())
                && System.nanoTime() < checkDeadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((Label) node("#export-check-status")).getText())).contains("Configuration works.");
        assertThat(store.load()).allMatch(dev.voxelbrew.slicer.SlicerInstallation::bundled);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-test-save.png"));
            return null;
        });
        text("slicer-input-executable", "missing-after-test.exe");
        assertThat(fx(() -> stage.getScene().lookup("#export-check-status").isVisible()))
                .isFalse();
        assertSlicerInstallationRejected("export-confirm", "missing-after-test.exe");
        assertThat(store.load()).allMatch(dev.voxelbrew.slicer.SlicerInstallation::bundled);
        text("slicer-input-executable", candidate);
        saveSlicerInstallation("Prusa first");
        assertThat(store.load())
                .filteredOn(installation -> !installation.bundled())
                .singleElement()
                .satisfies(installation -> {
                    assertThat(installation.name()).isEqualTo("Prusa first");
                    assertThat(installation.operational()).isTrue();
                    assertThat(installation.version()).startsWith("PrusaSlicer-");
                });
        openPrusaInstallation("Prusa second");
        text("slicer-input-executable", executable);
        saveSlicerInstallation("Prusa second");
        assertThat(store.load())
                .filteredOn(installation -> !installation.bundled())
                .hasSize(2);
        assertThat(fx(() -> ((Label) node("#slicer-installation-status")).getText()))
                .isEqualTo(executable);
        fx(() -> {
            var list = node("#slicer-installations");
            assertThat(list.lookupAll(".slicer-state-ready").stream()
                            .map(Label.class::cast)
                            .map(Label::getText))
                    .contains("Ready");
            assertThat(list.lookupAll(".slicer-installation-version").stream()
                            .map(Label.class::cast)
                            .map(Label::getText))
                    .noneMatch(version -> version.contains("based on Slic3r"));
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-installations.png"));
            assertThat(list.lookupAll(".scroll-bar").stream().map(ScrollBar.class::cast))
                    .noneMatch(bar -> bar.getOrientation() == Orientation.HORIZONTAL && bar.isVisible());
            for (String id : List.of("edit", "remove", "add")) {
                var button = (Button) node("#slicer-installation-" + id);
                assertThat(button.getWidth()).isGreaterThanOrEqualTo(button.prefWidth(-1));
            }
            return null;
        });
        key(KeyCode.ESCAPE);

        click("print-tab-process");
        var slicerNames = fx(() -> ((ComboBox<?>) node("#print-backend"))
                .getItems().stream()
                        .map(dev.voxelbrew.slicer.SlicerInstallation.class::cast)
                        .map(dev.voxelbrew.slicer.SlicerInstallation::name)
                        .toList());
        assertThat(slicerNames).containsSubsequence("Prusa first", "Prusa second");
        assertThat(slicerNames)
                .containsAll(bundled.stream()
                        .map(installation -> installation.name())
                        .toList());
        choice("print-backend", slicerNames.indexOf("Prusa second"));
        ready();
        var selected = store.require(
                dev.voxelbrew.slicer.SlicerInstallation.selectedId(document().printSetup()));
        assertThat(selected.name()).isEqualTo("Prusa second");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> node("#print-slice").isDisabled()) && System.nanoTime() < deadline) Thread.sleep(25);
        click("print-slice");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        assertThat(document().printArtifacts().get("plate-1").metadata()).containsEntry("backend", "prusa-slicer");

        click("menu-slicer");
        click("slicer-settings");
        fx(() -> {
            var list = (ListView<?>) node("#slicer-installations");
            list.getSelectionModel().select(list.getItems().indexOf(selected));
            return null;
        });
        click("slicer-installation-remove");
        key(KeyCode.ESCAPE);
        assertThat(store.require(selected.id().toString())).isEqualTo(selected);
        click("slicer-installation-remove");
        click("slicer-installation-remove-confirm");
        assertThat(store.load())
                .filteredOn(installation -> !installation.bundled())
                .extracting(installation -> installation.name())
                .containsExactly("Prusa first");
        key(KeyCode.ESCAPE);
        click("print-tab-process");
        assertThat(fx(() -> ((ComboBox<?>) node("#print-backend")).getItems().contains(selected)))
                .isFalse();

        choice("appearance", 2);
        click("menu-slicer");
        click("slicer-settings");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-installations-dark.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
    }

    @Test
    void slicerListShowsOnlyProviderVersionsThatDifferFromTheApp() throws Exception {
        var store = new dev.voxelbrew.slicer.SlicerInstallationStore(configuration);
        store.save(new dev.voxelbrew.slicer.SlicerInstallation(
                UUID.randomUUID(), "probe-slicer", "Third-party fixture", "Backend 7.4.0", "", Map.of()));
        ready();
        click("menu-slicer");
        click("slicer-settings");
        fx(() -> {
            var list = node("#slicer-installations");
            assertThat(list.lookupAll(".slicer-installation-name").stream()
                            .map(Label.class::cast)
                            .map(Label::getText))
                    .contains("PrusaSlicer", "Third-party fixture (1)")
                    .noneMatch(name -> name.contains("(" + dev.voxelbrew.util.update.BuildVersion.current() + ")"));
            assertThat(list.lookupAll(".slicer-installation-version").stream()
                            .map(Label.class::cast)
                            .map(Label::getText))
                    .contains("API fixture slicer · 7.4.0");
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "slicer-provider-versions.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
    }

    @Test
    void curaInstallationShowsReadableLabelsAndFilePickers() throws Exception {
        ready();
        click("menu-slicer");
        click("slicer-settings");
        chooseSlicerProvider("cura");
        click("slicer-installation-add");
        fx(() -> {
            assertThat(node("#slicer-input-executable")).isInstanceOf(TextField.class);
            assertThat(node("#slicer-input-executable-browse")).isInstanceOf(Button.class);
            assertThat(node("#slicer-input-definition-browse")).isInstanceOf(Button.class);
            assertThat(node("#slicer-input-settings-browse")).isInstanceOf(Button.class);
            var labels = stage.getScene().getRoot().lookupAll(".export-dialog-field-label");
            assertThat(labels.stream().map(Label.class::cast).map(Label::getText))
                    .contains(
                            "Installation name",
                            "Slicer executable",
                            "Machine definition (JSON)",
                            "Settings overrides (optional)");
            assertThat(node("#slicer-input-executable").localToScene(0, 0).getY())
                    .isLessThan(
                            node("#slicer-input-definition").localToScene(0, 0).getY());
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "cura-installation.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
        key(KeyCode.ESCAPE);
    }

    private void openPrusaInstallation(String name) throws Exception {
        chooseSlicerProvider("prusa-slicer");
        click("slicer-installation-add");
        text("slicer-input-voxelbrew-installation-name", name);
    }

    private void chooseSlicerProvider(String id) throws Exception {
        String combo = "slicer-installation-provider";
        int index = fx(() -> ((ComboBox<?>) node("#" + combo))
                .getItems().stream()
                        .map(dev.voxelbrew.api.slicer.SlicerDescriptor.class::cast)
                        .map(dev.voxelbrew.api.slicer.SlicerDescriptor::id)
                        .toList()
                        .indexOf(id));
        choice(combo, index);
    }

    private void assertSlicerInstallationRejected(String button, String message) throws Exception {
        click(button);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!fx(() -> stage.getScene().lookup("#export-error") instanceof Label label
                        && label.isVisible()
                        && label.getText().contains(message))
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((Label) node("#export-error")).getText())).contains(message);
    }

    private void saveSlicerInstallation(String name) throws Exception {
        click("export-confirm");
        var store = new dev.voxelbrew.slicer.SlicerInstallationStore(configuration);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (store.load().stream().noneMatch(entry -> entry.name().equals(name)) && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(store.load())
                .extracting(dev.voxelbrew.slicer.SlicerInstallation::name)
                .contains(name);
    }

    @Test
    void selectedSketchHighlightsThePlateAroundBothHoles() throws Exception {
        var rectangle = Sketches.rectangle("plate", -10, 0, 80, 30, false);
        var entities = new ArrayList<>(rectangle.entities());
        entities.add(Sketches.entity("left", SketchGeometry.Kind.CIRCLE, false, 5, 15, 8));
        entities.add(Sketches.entity("right", SketchGeometry.Kind.CIRCLE, false, 55, 15, 8));
        entities.add(Sketches.entity("spacing", SketchGeometry.Kind.LINE, false, 5, 15, 55, 15));
        var geometry = new SketchGeometry(
                entities,
                rectangle.constraints(),
                entities.stream().map(SketchGeometry.Entity::id).toList());
        var sketch =
                new Feature.Sketch("plate", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(geometry));
        var file = directory.resolve("plate-with-holes.vxb");
        var other = new Feature.Sketch("other", "circle", sketch.plane(), new Feature.Circle(-25, -25, 5));
        DocumentWriter.save(new CadDocument("plate", List.of(sketch, other), 2), file, false);
        open(file);
        standardView(1);
        click("menu-fit");
        click("history-0");
        var originalHighlight = fx(() -> {
            var root = ((SubScene) workbench.viewport().getChildren().getFirst()).getRoot();
            var highlight = (javafx.scene.shape.Path) root.lookup(".sketch-profile-highlight");
            assertThat(highlight.contains(30, 20)).isTrue();
            assertThat(highlight.contains(5, 15)).isFalse();
            assertThat(highlight.contains(55, 15)).isFalse();
            assertThat(highlight.contains(80, 15)).isFalse();
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "selected-sketch-profile.png"));
            return highlight;
        });
        click("history-1");
        fx(() -> {
            var root = ((SubScene) workbench.viewport().getChildren().getFirst()).getRoot();
            assertThat(root.lookup(".sketch-profile-highlight")).isNull();
            var tree = (TreeView<?>) node("#model-tree");
            tree.getSelectionModel().selectPrevious();
            assertThat(root.lookup(".sketch-profile-highlight")).isSameAs(originalHighlight);
            return null;
        });
    }

    @Test
    void largeExtrusionRegionListScrollsIndependently() throws Exception {
        var entities = new ArrayList<SketchGeometry.Entity>();
        for (int i = 0; i < 12; i++) {
            entities.add(
                    Sketches.entity("circle-" + i, SketchGeometry.Kind.CIRCLE, false, (i % 4) * 8, (i / 4) * 8, 3));
        }
        var geometry = new SketchGeometry(
                entities,
                List.of(),
                entities.stream().map(SketchGeometry.Entity::id).toList());
        var sketch =
                new Feature.Sketch("circles", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(geometry));
        var file = directory.resolve("many-regions.vxb");
        DocumentWriter.save(new CadDocument("regions", List.of(sketch), 1), file, false);
        open(file);
        click("history-0");
        click("extrude");
        ready();
        modelClick(24, 16, 0);
        ready();
        assertThat(volume()).isCloseTo(45 * Math.PI, org.assertj.core.data.Offset.offset(.001));
        fx(() -> {
            var list = (javafx.scene.control.ScrollPane) node("#extrude-region-list");
            assertThat(list.getViewportBounds().getHeight())
                    .isLessThan(list.getContent().getLayoutBounds().getHeight());
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "extrusion-profile-list.png"));
            return null;
        });
    }

    @Test
    void extrusionRegionChoiceKeepsOnlyRectangle() throws Exception {
        var rectangle = Sketches.rectangle("r", 0, 0, 20, 10, false);
        var entities = new ArrayList<>(rectangle.entities());
        entities.add(Sketches.entity("roof-left", SketchGeometry.Kind.LINE, false, 0, 10, 10, 20));
        entities.add(Sketches.entity("roof-right", SketchGeometry.Kind.LINE, false, 10, 20, 20, 10));
        var geometry = new SketchGeometry(
                entities,
                rectangle.constraints(),
                entities.stream().map(SketchGeometry.Entity::id).toList());
        var sketch = new Feature.Sketch(
                "house", "profile", new Feature.Plane("origin-xy", 0), new Feature.Constrained(geometry));
        var file = directory.resolve("adjacent-regions.vxb");
        DocumentWriter.save(new CadDocument("regions", List.of(sketch), 1), file, false);
        open(file);
        click("history-0");
        click("extrude");
        ready();
        assertThat(volume()).isCloseTo(1500, org.assertj.core.data.Offset.offset(.001));
        assertExtrusionBodyVisible(
                fx(() -> workbench.controller().build().bodies().getFirst().id()));
        modelClick(4, 4, 0);
        ready();
        assertThat(volume()).isCloseTo(1000, org.assertj.core.data.Offset.offset(.001));
        modelClick(10, 15, 0);
        ready();
        assertThat(volume()).isCloseTo(1500, org.assertj.core.data.Offset.offset(.001));
        click("extrude-region-1");
        ready();
        assertThat(volume()).isCloseTo(500, org.assertj.core.data.Offset.offset(.001));
        click("extrude-region-1");
        click("extrude-region-2");
        text("extrude-distance", "8");
        key(KeyCode.ENTER);
        ready();
        assertThat(volume()).isCloseTo(1600, org.assertj.core.data.Offset.offset(.001));
        assertThat(document().features().getFirst()).isEqualTo(sketch);
        click("undo");
        ready();
        assertThat(document().features()).isEqualTo(List.of(sketch));
    }

    @Test
    void insertsExtrusionAtTheTimelineMarkerAndReplaysLaterSteps() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "profile", plane, new Feature.Rectangle(0, 0, 20, 10));
        var later = new Feature.Sketch("later", "circle", plane, new Feature.Circle(30, 30, 6));
        var file = directory.resolve("insert-extrusion.vxb");
        DocumentWriter.save(new CadDocument("insert", List.of(base, later), 2), file, false);
        open(file);
        click("timeline-previous");
        ready();
        click("history-0");
        click("extrude");
        ready();
        click("commit-extrusion");
        ready();
        var operations = document().features();
        assertThat(operations).hasSize(3);
        assertThat(operations.get(1)).isInstanceOf(Feature.Extrude.class);
        assertThat(operations.getLast()).isEqualTo(later);
        assertThat(document().cursor()).isEqualTo(2);
        assertThat(fx(() -> node("#history-1").getStyleClass().contains("history-selected")))
                .isTrue();
        click("timeline-last");
        ready();
        assertThat(document().cursor()).isEqualTo(3);
        assertThat(volume()).isCloseTo(1000, within(.001));
    }

    @Test
    void editsTheRegionAndTargetsOfAHistoricalThroughCut() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "outline", plane, new Feature.Rectangle(0, 0, 40, 20));
        var plate = new Feature.Extrude("plate", new Feature.ProfileRef("base", "outline"), 5);
        var copy = new BodyPattern(
                        BodyPattern.Kind.RECTANGULAR,
                        new Feature.BodyRef("plate", "body"),
                        BodyPattern.Axis.Y,
                        1,
                        2,
                        0,
                        10)
                .feature("copies");
        var holes = new SketchGeometry(
                List.of(
                        Sketches.entity("small", SketchGeometry.Kind.CIRCLE, false, 8, 10, 2),
                        Sketches.entity("large", SketchGeometry.Kind.CIRCLE, false, 28, 10, 4)),
                List.of(),
                List.of("small", "large"));
        var sketch = new Feature.Sketch("holes", "profile", plane, new Feature.Constrained(holes));
        var targets = List.of(new Feature.BodyRef("copies", "copy-0-1"), new Feature.BodyRef("plate", "body"));
        var cut = new CutTargets(targets).throughFeature("cut", new Feature.ProfileRef("holes", "profile"));
        var later = new BodyPattern(
                        BodyPattern.Kind.MIRROR, new Feature.BodyRef("cut", "body"), BodyPattern.Axis.X, 2, 1, 0, 0)
                .feature("later");
        var path = directory.resolve("edit-through-cut.vxb");
        var history = List.of(base, plate, copy, sketch, cut, later);
        var session = new ModelSession(new CadDocument("history", history, 6));
        session.renameBody("plate.body", "Panel");
        DocumentWriter.save(session.document(), path, false);
        open(path);
        click("history-4");
        fx(() -> {
            var list = (javafx.scene.layout.VBox) node("#cut-target-list");
            assertThat(list.getChildren().stream()
                            .map(n -> ((Label) n).getText())
                            .toList())
                    .containsExactly("Panel 2", "Panel");
            assertThat(workbench.lookup("#add-cut-target")).isNull();
            assertThat(workbench.lookup("#remove-cut-target")).isNull();
            assertThat(workbench.lookup("#repair-body")).isNull();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "through-cut-preview.png"));
            return null;
        });
        doubleClick("history-4");
        assertThat(fx(() -> ((ComboBox<?>) node("#cut-target")).getValue())).isEqualTo(targets.getFirst());
        assertThat(fx(() -> ((ComboBox<?>) node("#cut-target-2")).getValue())).isEqualTo(targets.getLast());
        click("remove-cut-target");
        modelClick(28, 10, 0);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "edit-through-cut.png"));
            return null;
        });
        click("apply-cut-profile");
        ready();
        var edited = document();
        var region = dev.voxelbrew.engine.sketch.SketchProfiles.regionAt(holes, new SketchGeometry.Vec(28, 10))
                .orElseThrow();
        assertThat(edited.features().get(4))
                .isEqualTo(new Feature.ThroughCut(
                        "cut", new Feature.ProfileRef("holes", "profile/region/" + region), targets.getFirst()));
        assertThat(edited.features().getLast()).isEqualTo(later);
        assertThat(fx(() -> workbench.controller().build().bodies().stream()
                        .map(DocumentController.Body::volume)
                        .toList()))
                .satisfiesExactly(
                        v -> assertThat(v).isCloseTo(4000, within(.001)),
                        v -> assertThat(v).isCloseTo(4000 - 80 * Math.PI, within(.001)),
                        v -> assertThat(v).isCloseTo(4000 - 80 * Math.PI, within(.001)));
        click("history-4");
        click("edit-cut-profile");
        assertThat(fx(() -> ((CheckBox) node("#extrude-whole")).isSelected())).isFalse();
        click("cancel-tool");
        click("undo");
        ready();
        assertThat(document().features()).isEqualTo(history);
    }

    @Test
    void createsEditsRollsAndReopensTimelineGroups() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "outline", plane, new Feature.Rectangle(0, 0, 20, 10));
        var wall = new Feature.Extrude("wall", new Feature.ProfileRef("base", "outline"), 5);
        var inset = new Feature.Sketch("inset", "outline", plane, new Feature.Rectangle(24, 0, 10, 10));
        var boss = new Feature.Extrude("boss", new Feature.ProfileRef("inset", "outline"), 3);
        List<Feature> history = List.of(base, wall, inset, boss);
        var source = directory.resolve("timeline-original.vxb");
        DocumentWriter.save(new CadDocument("timeline", history, 4), source, false);
        open(source);
        double originalVolume = volume();

        click("history-1");
        var last = centerOf("history-2");
        fx(() -> {
            robot.mouseMove(last);
            robot.keyPress(KeyCode.SHIFT);
            robot.mouseClick(MouseButton.PRIMARY);
            robot.keyRelease(KeyCode.SHIFT);
            return null;
        });
        rightClickTimeline("history-2");
        click("timeline-group-create");
        text("timeline-group-name", "Housing");
        choice("timeline-group-color", 1);
        click("timeline-group-apply");
        var group = document().timelineGroups().getFirst();
        assertThat(group.firstFeatureId()).isEqualTo("wall");
        assertThat(group.lastFeatureId()).isEqualTo("inset");
        assertThat(group.color()).isEqualTo(dev.voxelbrew.api.model.TimelineGroup.Color.BLUE);
        assertThat(volume()).isCloseTo(originalVolume, within(.001));
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();

        String header = "timeline-group-" + group.id();
        var originalTint = fx(() -> ((Region) node("#timeline-group-members-" + group.id())).getBackground());
        rightClickTimeline(header);
        click("timeline-group-edit-range");
        double initialWidth = fx(() -> node("#" + header).getBoundsInParent().getWidth());
        dragTimelineHandle("timeline-range-last", centerOf("history-3").getX() + 10);
        assertThat(document().timelineGroups()).containsExactly(group);
        fx(() -> {
            var label = node("#" + header);
            var apply = (Button) node("#timeline-range-apply");
            var cancel = (Button) node("#timeline-range-cancel");
            var labelBounds = label.localToScreen(label.getBoundsInLocal());
            var applyBounds = apply.localToScreen(apply.getBoundsInLocal());
            var cancelBounds = cancel.localToScreen(cancel.getBoundsInLocal());
            assertThat(labelBounds.getWidth()).isGreaterThan(initialWidth);
            assertThat(apply.getText()).isEqualTo("✓");
            assertThat(cancel.getText()).isEqualTo("×");
            assertThat(applyBounds.getMinX() - labelBounds.getMaxX()).isBetween(0.0, 8.0);
            assertThat(cancelBounds.getMinX() - applyBounds.getMaxX()).isBetween(0.0, 6.0);
            assertThat(applyBounds.getCenterY()).isCloseTo(labelBounds.getCenterY(), within(2.0));
            Screenshot.save(
                    node("#feature-timeline"),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "timeline-group-range-edit.png"));
            return null;
        });
        click("timeline-range-apply");
        assertThat(document().timelineGroups().getFirst().lastFeatureId()).isEqualTo("boss");
        rightClickTimeline(header);
        click("timeline-group-change-color");
        choice("timeline-group-color", 2);
        click("timeline-group-apply");
        assertThat(document().timelineGroups().getFirst().lastFeatureId()).isEqualTo("boss");
        assertThat(document().timelineGroups().getFirst().color())
                .isEqualTo(dev.voxelbrew.api.model.TimelineGroup.Color.TEAL);
        double unrolledWidth = fx(() -> {
            var members = (Region) node("#timeline-group-members-" + group.id());
            assertThat(members.getBackground()).isNotEqualTo(originalTint);
            return node("#" + header).getBoundsInParent().getWidth();
        });
        fx(() -> {
            Screenshot.save(
                    node("#feature-timeline"),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "timeline-group-unrolled.png"));
            return null;
        });

        click("timeline-previous");
        ready();
        assertThat(document().cursor()).isEqualTo(3);
        rightClickTimeline(header);
        click("timeline-group-toggle");
        ready();
        assertThat(document().cursor()).isEqualTo(4);
        assertThat(volume()).isCloseTo(originalVolume, within(.001));
        assertThat(fx(() -> workbench.lookup("#history-1"))).isNull();
        assertThat(fx(() -> node("#" + header).getBoundsInParent().getWidth())).isLessThan(unrolledWidth);
        var rolledGroup = document().timelineGroups().getFirst();
        rightClickTimeline(header);
        click("timeline-group-edit-range");
        assertThat(fx(() -> workbench.lookup("#history-1"))).isNotNull();
        dragTimelineHandle("timeline-range-first", centerOf("history-1").getX() + 10);
        click("timeline-range-cancel");
        assertThat(document().timelineGroups()).containsExactly(rolledGroup);
        assertThat(fx(() -> workbench.lookup("#history-1"))).isNull();
        fx(() -> {
            Screenshot.save(
                    node("#feature-timeline"),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "timeline-group-rolled.png"));
            return null;
        });
        click("timeline-previous");
        ready();
        assertThat(document().cursor()).isEqualTo(1);
        click("timeline-next");
        ready();
        assertThat(document().cursor()).isEqualTo(4);

        var saved = directory.resolve("timeline-grouped.vxb");
        save(saved);
        var savedGroup = document().timelineGroups().getFirst();
        open(saved);
        assertThat(document().timelineGroups()).containsExactly(savedGroup);
        assertThat(document().cursor()).isEqualTo(4);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        assertThat(fx(() -> workbench.lookup("#history-1"))).isNull();

        var edited = new Feature.Extrude("wall", wall.profile(), 6);
        fx(() -> {
            workbench.controller().replaceFeature(edited);
            return null;
        });
        ready();
        click("undo");
        ready();
        assertThat(document().features()).isEqualTo(history);
        assertThat(document().timelineGroups().getFirst().rolled()).isFalse();
        assertThat(fx(() -> workbench.lookup("#history-1"))).isNotNull();
        click("redo");
        ready();
        assertThat(document().features().get(1)).isEqualTo(edited);
        rightClickTimeline(header);
        click("timeline-group-ungroup");
        assertThat(document().timelineGroups()).isEmpty();
        assertThat(document().features()).containsExactly(base, edited, inset, boss);
    }

    private void dragTimelineHandle(String id, double targetX) throws Exception {
        var start = centerOf(id);
        fx(() -> {
            robot.mouseMove(start);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        try {
            for (int step = 1; step <= 4; step++) {
                double x = start.getX() + (targetX - start.getX()) * step / 4;
                fx(() -> {
                    robot.mouseMove(x, start.getY());
                    return null;
                });
                Thread.sleep(45);
            }
        } finally {
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
        }
    }

    private void rightClickTimeline(String id) throws Exception {
        var point = centerOf(id);
        fx(() -> {
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.SECONDARY);
            return null;
        });
    }

    @Test
    void editsAnEarlierExtrusionProfileAndRebuildsItsDependents() throws Exception {
        var entities = List.of(
                Sketches.entity("small", SketchGeometry.Kind.CIRCLE, false, 0, 0, 2),
                Sketches.entity("large", SketchGeometry.Kind.CIRCLE, false, 15, 0, 4),
                Sketches.entity("center", SketchGeometry.Kind.CIRCLE, false, 15, 0, 1));
        var geometry = new SketchGeometry(entities, List.of(), List.of("small", "large", "center"));
        var sketch =
                new Feature.Sketch("base", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(geometry));
        var small = dev.voxelbrew.engine.sketch.SketchProfiles.regionAt(geometry, new SketchGeometry.Vec(0, 0))
                .orElseThrow();
        var extrude = new Feature.Extrude("first", new Feature.ProfileRef("base", "profile/region/" + small), 8);
        var mirror = new BodyPattern(
                        BodyPattern.Kind.MIRROR, new Feature.BodyRef("first", "body"), BodyPattern.Axis.Z, 2, 1, 0, 0)
                .feature("later");
        var file = directory.resolve("earlier-extrusion.vxb");
        DocumentWriter.save(new CadDocument("history", List.of(sketch, extrude, mirror), 3), file, false);
        open(file);
        renderStyle("technical");
        click("history-1");
        assertThat(fx(() -> ((SubScene) node("#viewport-scene"))
                        .getRoot()
                        .lookupAll(".sketch-curves")
                        .size()))
                .isEqualTo(3);
        fx(() -> {
            workbench.viewport().standardView("Front");
            return null;
        });
        doubleClick("history-1");
        assertThat(fx(() -> workbench.viewport().orientationProperty().get())).isEqualTo(ViewOrientation.named("Top"));
        assertExtrusionBodyVisible(
                fx(() -> workbench.controller().build().bodyIds().get(new Feature.BodyRef("first", "body"))));
        assertThat(fx(() -> ((CheckBox) node("#extrude-whole")).isSelected())).isFalse();
        modelClick(0, 0, 0);
        assertThat(fx(() -> node("#apply-extrusion-profile").isDisabled())).isTrue();
        modelClick(18, 0, 0);
        click("extrude-include-enclosed");
        fx(() -> {
            var view = workbench.viewport();
            var p = view.screenToLocal(view.modelToScreen(new Point3D(2, 0, 0)));
            var pixels = view.snapshot(null, null).getPixelReader();
            boolean outlineVisible = false;
            for (int dx = -2; dx <= 2; dx++) {
                var pixel = pixels.getColor((int) p.getX() + dx, (int) p.getY());
                outlineVisible |= pixel.getBlue() - pixel.getRed() > .2;
            }
            assertThat(outlineVisible)
                    .as("The unselected source circle has a visible outline")
                    .isTrue();
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "historical-extrusion-profile.png"));
            return null;
        });
        click("apply-extrusion-profile");
        ready();
        assertThat(document().features().getLast()).isEqualTo(mirror);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .isEqualTo(ViewOrientation.named("Front"));
        assertThat(document().cursor()).isEqualTo(3);
        assertThat(fx(() -> workbench.controller().build().bodies().stream()
                        .map(DocumentController.Body::volume)
                        .toList()))
                .hasSize(2)
                .allSatisfy(v -> assertThat(v).isCloseTo(128 * Math.PI, within(.001)));
        click("undo");
        ready();
        assertThat(document().features()).containsExactly(sketch, extrude, mirror);
    }

    @Test
    void constructionMenuCreatesEditablePlaneAndCancelsDraftWithoutHistory() throws Exception {
        ready();
        assertThat(modelPlaneLabels()).as("Planes group before creation").isNull();
        click("construction-menu");
        assertThat(fx(() -> ((MenuButton) node("#construction-menu")).isShowing()))
                .as("Construct menu stays open after mouse click")
                .isTrue();
        assertThat(fx(() -> ((MenuButton) node("#construction-menu"))
                                .getItems().stream()
                                        .filter(item -> !(item instanceof SeparatorMenuItem))
                                        .count())
                        .intValue())
                .isEqualTo(20);
        click("construct-offset-plane");
        assertThat(fx(() -> constructionChoices(0).getItems().stream()
                        .map(ConstructionFeature.Input::selection)
                        .toList()))
                .containsExactly(
                        ConstructionFeature.Selection.ORIGIN_PLANE,
                        ConstructionFeature.Selection.ORIGIN_PLANE,
                        ConstructionFeature.Selection.ORIGIN_PLANE);
        choice("construction-input-0", 2);
        assertThat(fx(() -> constructionChoices(0).getValue())).isEqualTo(ConstructionFeature.Input.originPlane(2));
        text("construction-value", "12");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> constructionDraft().getChildren().isEmpty()) && System.nanoTime() < deadline) Thread.sleep(40);
        assertThat(fx(() -> constructionDraft().getChildren().size())).isEqualTo(1);
        assertThat(fx(() -> constructionDraft()
                        .getChildren()
                        .getFirst()
                        .getLocalToParentTransform()
                        .getTy()))
                .isEqualTo(-12);
        assertThat(document().features().isEmpty())
                .as("Preview does not create a history entry")
                .isTrue();
        assertThat(modelPlaneLabels()).as("Planes group during preview").isNull();
        click("construction-apply");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (document().features().isEmpty() && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        var feature = (ConstructionFeature) document().features().getFirst();
        assertThat(feature.value()).isEqualTo(12);
        assertThat(fx(() -> ((dev.voxelbrew.api.model.construction.ConstructionGeometry.Plane)
                                workbench.controller().build().construction().get(feature.id()))
                        .origin()
                        .z()))
                .isEqualTo(12);
        assertThat(modelPlaneLabels()).containsExactly("Offset plane");
        bodyTreeClick("Offset plane", MouseButton.PRIMARY, 1);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "model-tree-planes.png"));
            return null;
        });
        click("construction-edit");
        text("construction-value", "20");
        fx(() -> {
            ((Button) node("#construction-cancel")).fire();
            return null;
        });
        assertThat(fx(() -> constructionDraft().getChildren().isEmpty())).isTrue();
        assertThat(document().features().getFirst()).isEqualTo(feature);
        click("construction-menu");
        click("construct-point-vertex");
        key(KeyCode.ESCAPE);
        assertThat(document().features().size()).isEqualTo(1);
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().features().isEmpty()).isTrue();
        assertThat(modelPlaneLabels()).as("Planes group after undo").isNull();
        shortcut(KeyCode.Z, true);
        ready();
        assertThat(document().features().getFirst()).isEqualTo(feature);
        assertThat(modelPlaneLabels()).containsExactly("Offset plane");
        fx(() -> {
            workbench
                    .controller()
                    .replaceFeature(new ConstructionFeature(
                            feature.id(),
                            feature.tool(),
                            List.of(new ConstructionFeature.Input(
                                    ConstructionFeature.Selection.DATUM,
                                    "missing",
                                    "",
                                    0,
                                    new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(0, 0, 0))),
                            12,
                            false));
            return null;
        });
        ready();
        assertThat(fx(() -> workbench.controller().build().valid())).isFalse();
        assertThat(modelPlaneLabels()).singleElement().asString().startsWith("Offset plane  [");
        bodyTreeClick(modelPlaneLabels().getFirst(), MouseButton.PRIMARY, 1);
        click("construction-edit");
        choice("construction-input-0", 2);
        click("construction-apply");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!fx(() -> workbench.controller().build().valid()) && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(fx(() -> workbench.controller().build().valid()))
                .as("Broken construction can be repaired in its editor")
                .isTrue();
        assertThat(document().features().getFirst()).isEqualTo(feature);
    }

    private List<String> modelPlaneLabels() throws Exception {
        return fx(() -> {
            var root = stage.getScene().getRoot();
            root.applyCss();
            root.layout();
            var view = (TreeView<?>) node("#model-tree");
            return view.getRoot().getChildren().stream()
                    .filter(row -> row.getValue().toString().equals("Planes"))
                    .findFirst()
                    .map(group -> group.getChildren().stream()
                            .map(row -> row.getValue().toString())
                            .toList())
                    .orElse(null);
        });
    }

    @Test
    void angledPlanePicksAnOriginPlaneAndAxisAndPreviewsBeforeApply() throws Exception {
        ready();
        click("construction-menu");
        click("construct-angled-plane");
        assertThat(fx(() -> constructionChoices(1).getItems().stream()
                        .map(ConstructionFeature.Input::selection)
                        .toList()))
                .containsExactly(
                        ConstructionFeature.Selection.ORIGIN_AXIS,
                        ConstructionFeature.Selection.ORIGIN_AXIS,
                        ConstructionFeature.Selection.ORIGIN_AXIS);
        click("sketch-plane-label-xy");
        assertThat(fx(() -> workbench.lookup("#sketch-plane-label-xy"))).isNull();
        modelClick(17, 0, 0);
        assertThat(fx(() -> constructionChoices(1).getValue()))
                .extracting(ConstructionFeature.Input::selection, ConstructionFeature.Input::index)
                .containsExactly(ConstructionFeature.Selection.ORIGIN_AXIS, 0);
        assertThat(fx(() -> node("#construction-value"))).isInstanceOf(FormulaField.class);
        assertThat(fx(() -> ((FormulaField) node("#construction-value")).bounds()))
                .isEqualTo(new NumericFieldBounds(-180, true, 180, true));
        text("construction-value", "=180 + 1");
        click("construction-apply");
        assertThat(fx(() -> ((Label) node("#construction-error")).getText())).contains("180");
        assertThat(document().features()).isEmpty();
        text("construction-value", "=20 + 15");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> constructionDraft().getChildren().isEmpty()) && System.nanoTime() < deadline) Thread.sleep(40);
        assertThat(fx(() -> constructionDraft().getChildren().size())).isEqualTo(1);
        assertThat(fx(() -> constructionDraft()
                        .getChildren()
                        .getFirst()
                        .getLocalToParentTransform()
                        .getMyz()))
                .isCloseTo(-Math.sin(Math.toRadians(35)), within(1e-9));
        assertThat(document().features()).isEmpty();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "construction-plane-preview.png"));
            return null;
        });
        click("construction-apply");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (document().features().isEmpty() && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(fx(() -> constructionDraft().getChildren().isEmpty())).isTrue();
        assertThat(fx(() -> workbench.lookup("#construction-axis-x-label"))).isNull();
        var feature = (ConstructionFeature) document().features().getFirst();
        var target = new ParameterSet.Target(feature.id(), "value");
        assertThat(feature.value()).isEqualTo(35);
        assertThat(document().parameters().binding(target)).isEqualTo("=20 + 15");
        click("history-0");
        click("construction-edit");
        assertThat(fx(() -> ((FormulaField) node("#construction-value")).expression()))
                .isEqualTo("=20 + 15");
        text("construction-value", "45");
        click("construction-apply");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!document().parameters().binding(target).isEmpty() && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().parameters().binding(target)).isEmpty();
        assertThat(((ConstructionFeature) document().features().getFirst()).value())
                .isEqualTo(45);
    }

    @Test
    void constructionPathDisplaysPercentagesAndKeepsFractionBindings() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(
                new Feature.Sketch("base", "profile", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 20, 10)));
        session.add(new Feature.Extrude("block", new Feature.ProfileRef("base", "profile"), 15));
        var edge = new ConstructionFeature.Input(
                ConstructionFeature.Selection.EDGE,
                "block",
                "body",
                0,
                new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(0, 0, 0));
        var feature = new ConstructionFeature(
                "path-plane",
                dev.voxelbrew.api.model.construction.ConstructionTools.Tool.PLANE_ALONG_PATH,
                List.of(edge),
                .25,
                false);
        var target = new ParameterSet.Target(feature.id(), "value");
        session.add(feature, session.document().parameters().bind(target, "=1/4"));
        var file = directory.resolve("construction-path.vxb");
        DocumentWriter.save(session.document(), file, false);
        fx(() -> workbench.controller().open(file)).get(20, TimeUnit.SECONDS);
        ready();
        click("history-2");
        click("construction-edit");
        assertThat(fx(() -> ((FormulaField) node("#construction-value")).bounds()))
                .isEqualTo(new NumericFieldBounds(0, true, 100, true));
        assertThat(fx(() -> ((FormulaField) node("#construction-value")).value()))
                .isEqualTo(25);
        text("construction-value", "101%");
        click("construction-apply");
        assertThat(fx(() -> ((Label) node("#construction-error")).getText())).contains("100");
        assertThat(document().parameters().binding(target)).isEqualTo("=1/4");
        text("construction-value", "=20 + 30");
        click("construction-apply");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (document().parameters().binding(target).equals("=1/4") && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().parameters().binding(target)).isEqualTo("=(20 + 30)/100");
        assertThat(((ConstructionFeature) document().features().getLast()).value())
                .isEqualTo(.5);
        click("construction-edit");
        assertThat(fx(() -> ((FormulaField) node("#construction-value")).expression()))
                .isEqualTo("=20 + 30");
        text("construction-value", "100%");
        click("construction-apply");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!document().parameters().binding(target).isEmpty() && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().parameters().binding(target)).isEmpty();
        assertThat(((ConstructionFeature) document().features().getLast()).value())
                .isEqualTo(1);
    }

    @Test
    void constructionPlaneChoicesExcludeAxesAndCurvedFaces() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("round", "profile", Feature.Plane.origin("XY"), new Feature.Circle(0, 0, 20)));
        session.add(new Feature.Extrude("cylinder", new Feature.ProfileRef("round", "profile"), 15));
        session.add(new ConstructionFeature(
                "datum-axis",
                dev.voxelbrew.api.model.construction.ConstructionTools.Tool.AXIS_EDGE,
                List.of(new ConstructionFeature.Input(
                        ConstructionFeature.Selection.ORIGIN_AXIS,
                        "",
                        "",
                        0,
                        new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(0, 0, 0))),
                0,
                false));
        var file = directory.resolve("construction-references.vxb");
        DocumentWriter.save(session.document(), file, false);
        fx(() -> workbench.controller().open(file)).get(20, TimeUnit.SECONDS);
        ready();
        click("construction-menu");
        click("construct-offset-plane");
        var choices = fx(() -> List.copyOf(constructionChoices(0).getItems()));
        assertThat(choices)
                .filteredOn(input -> input.selection() != ConstructionFeature.Selection.ORIGIN_PLANE)
                .hasSize(2)
                .allSatisfy(input -> {
                    assertThat(input.selection()).isEqualTo(ConstructionFeature.Selection.FACE);
                    assertThat(input.source()).isEqualTo("cylinder");
                });
    }

    @SuppressWarnings("unchecked")
    private ComboBox<ConstructionFeature.Input> constructionChoices(int slot) {
        return (ComboBox<ConstructionFeature.Input>) node("#construction-input-" + slot);
    }

    private javafx.scene.Group constructionDraft() {
        return (javafx.scene.Group)
                ((SubScene) node("#viewport-scene")).getRoot().lookup("#construction-draft");
    }

    @Test
    void fullyConstrainedLinesAndPointsRenderBlackWhileFreeGeometryStaysBlue() throws Exception {
        var a = Sketches.entity("fixed", SketchGeometry.Kind.LINE, false, 10, 10, 30, 10);
        var b = Sketches.entity("free", SketchGeometry.Kind.LINE, false, 10, 30, 30, 30);
        var c = Sketches.entity("partial", SketchGeometry.Kind.LINE, false, 40, 10, 60, 10);
        var g = new SketchGeometry(List.of(a, b, c), List.of(), List.of());
        for (var constraint : List.of(
                dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g,
                        "x",
                        SketchGeometry.Type.DISTANCE_X,
                        List.of(SketchGeometry.ORIGIN, a.ref(SketchGeometry.Part.START)),
                        10),
                dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g,
                        "y",
                        SketchGeometry.Type.DISTANCE_Y,
                        List.of(SketchGeometry.ORIGIN, a.ref(SketchGeometry.Part.START)),
                        10),
                dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g, "length", SketchGeometry.Type.LENGTH, List.of(a.ref()), 20),
                dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g, "horizontal", SketchGeometry.Type.HORIZONTAL, List.of(a.ref()), 0),
                dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g, "partial-anchor", SketchGeometry.Type.FIX, List.of(c.ref(SketchGeometry.Part.START)), 0))) {
            g = g.add(constraint);
        }
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("sketch", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(g)));
        Path file = directory.resolve("constraint-colors.vxb");
        DocumentWriter.save(session.document(), file, false);
        open(file);
        choice("appearance", 1);
        doubleClick("history-0");
        sketchReady();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                                .controller()
                                .result()
                                .degreesOfFreedom()
                        > 0))
                .isTrue();
        click("sketch-fit");
        // Probe the strokes away from midpoint dimension labels.
        assertSketchGeometryColor(26, 10, true);
        assertSketchGeometryColor(10, 10, true);
        assertSketchGeometryColor(26, 30, false);
        assertSketchGeometryColor(40, 10, true);
        assertSketchGeometryColor(50, 10, false);
        sketchReference("fixed");
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText().isBlank()))
                .isFalse();
        click("sketch-clear-selection");
        assertSketchGeometryColor(26, 10, true);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-constraint-colors.png"));
            return null;
        });
        click("constraint-cancel");
    }

    private void assertSketchGeometryColor(double x, double y, boolean black) throws Exception {
        boolean matches = fx(() -> {
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var pixel = canvas.screenToLocal(
                    ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(x, y)));
            var image = canvas.snapshot(null, null);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    var color = image.getPixelReader().getColor((int) pixel.getX() + dx, (int) pixel.getY() + dy);
                    if (black
                            ? color.getBrightness() < .4 && Math.abs(color.getRed() - color.getBlue()) < .04
                            : color.getBlue() > color.getRed() + .2 && color.getBlue() > .4) {
                        return true;
                    }
                }
            }
            return false;
        });
        assertThat(matches)
                .as((black ? "Constrained black" : "Unconstrained blue") + " geometry at " + x + ", " + y)
                .isTrue();
    }

    @Test
    void dimensionToolMeasuresFixedEndpointsWhileOtherGeometryCanMove() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        var line = dev.voxelbrew.engine.sketch.Sketches.entity("edge", SketchGeometry.Kind.LINE, false, 10, 10, 10, 40);
        var point = dev.voxelbrew.engine.sketch.Sketches.entity("free", SketchGeometry.Kind.POINT, true, 35, 25);
        var geometry = new SketchGeometry(List.of(line, point), List.of(), List.of(line.id()));
        fx(() -> {
            ((SketchEditor) node("#sketch-editor"))
                    .controller()
                    .edit(geometry.add(dev.voxelbrew.engine.sketch.SketchConstraints.create(
                            geometry, "fixed", SketchGeometry.Type.FIX, List.of(line.ref()), 0)));
            return null;
        });
        sketchReady();
        click("sketch-dimension");
        sketchReference("edge.start");
        sketchReference("edge.end");
        sketchReady();
        var reference = sketchGeometry().constraints().getLast();
        assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.referenceDimension(reference))
                .isTrue();
        assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.measuredValue(sketchGeometry(), reference))
                .isEqualTo(30);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-inline-dimension")))
                .isNull();
        key(KeyCode.ESCAPE);
        click("sketch-dimension");
        sketchReference("edge.start");
        sketchReference("free.point");
        assertThat(fx(() -> node("#sketch-inline-dimension").isDisabled())).isFalse();
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
    }

    @Test
    void sketchSettingsConvertLengthsAndToggleCanvasAnnotationsIndependently() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        click("sketch-dimension");
        sketchClick(0, 0, false);
        sketchClick(0, 40, false);

        click("sketch-settings");
        fx(() -> {
            var units = (ComboBox<?>) node("#sketch-settings-length-unit");
            assertThat(units.getValue()).isEqualTo(ParameterUnit.MM);
            assertThat(units.getItems().stream().map(Object::toString).toList())
                    .containsExactly("mm", "cm", "m", "in", "ft");
            assertThat(((CheckBox) node("#sketch-settings-show-dimensions")).isSelected())
                    .isTrue();
            assertThat(((CheckBox) node("#sketch-settings-show-constraints")).isSelected())
                    .isTrue();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-settings.png"));
            units.getSelectionModel().select(1);
            return null;
        });
        click("sketch-settings-confirm");
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).declaredValue()))
                .isCloseTo(4, org.assertj.core.data.Offset.offset(1e-6));
        text("sketch-inline-dimension", "=2 * 10");
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isEqualTo(20);
        text("sketch-inline-dimension", "5");
        key(KeyCode.ENTER);
        sketchReady();
        key(KeyCode.ESCAPE);
        var geometry = sketchGeometry();
        assertThat(geometry.constraints())
                .filteredOn(c -> c.type() == SketchGeometry.Type.DISTANCE_Y)
                .singleElement()
                .satisfies(c -> assertThat(c.values().getFirst()).isEqualTo(50));
        double x = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            return 20
                    / editor.modelToScreen(new SketchGeometry.Vec(1, 20))
                            .distance(editor.modelToScreen(new SketchGeometry.Vec(0, 20)));
        });
        assertDimensionLineInk(x, 8, true);

        click("sketch-settings");
        click("sketch-settings-show-dimensions");
        click("sketch-settings-confirm");
        assertDimensionLineInk(x, 8, false);
        click("sketch-settings");
        assertThat(fx(() -> ((ComboBox<?>) node("#sketch-settings-length-unit")).getValue()))
                .isEqualTo(ParameterUnit.CM);
        assertThat(fx(() -> ((CheckBox) node("#sketch-settings-show-constraints")).isSelected()))
                .isTrue();
        click("sketch-settings-show-dimensions");
        click("sketch-settings-show-constraints");
        click("sketch-settings-confirm");
        assertDimensionLineInk(x, 8, true);
        assertThat(sketchGeometry()).isEqualTo(geometry);
        click("constraint-cancel");
    }

    @Test
    void dimensionLabelsAndLinesDragWithoutChangingGeometryAndEscapeRestoresPlacement() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(0, 0, false);
        sketchClick(0, 40, false);
        text("sketch-inline-dimension", "40");
        key(KeyCode.ENTER);
        sketchReady();
        key(KeyCode.ESCAPE);
        var before = sketchGeometry();
        double x = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            return 20
                    / editor.modelToScreen(new SketchGeometry.Vec(1, 20))
                            .distance(editor.modelToScreen(new SketchGeometry.Vec(0, 20)));
        });
        sketchDrag(x, 20, x + 10, 25, false);
        assertDimensionLineInk(x + 10, 8, true);
        assertDimensionLineInk(x, 8, false);
        assertThat(sketchGeometry().entities()).isEqualTo(before.entities());
        sketchDrag(x + 10, 8, x + 20, 8, false);
        assertDimensionLineInk(x + 20, 8, true);
        assertDimensionLineInk(x + 10, 8, false);
        sketchDrag(x + 20, 8, x + 30, 8, true);
        assertDimensionLineInk(x + 20, 8, true);
        assertDimensionLineInk(x + 30, 8, false);
        assertThat(sketchGeometry().entities()).isEqualTo(before.entities());
        click("sketch-undo");
        sketchReady();
        assertDimensionLineInk(x + 10, 8, true);
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(before);
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().constraints().stream().anyMatch(c -> c.type() == SketchGeometry.Type.DISTANCE_Y))
                .isFalse();
        click("constraint-cancel");
    }

    private void assertDimensionLineInk(double x, double y, boolean expected) throws Exception {
        boolean ink = fx(() -> {
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var editor = (SketchEditor) node("#sketch-editor");
            var pixel = canvas.screenToLocal(editor.modelToScreen(new SketchGeometry.Vec(x, y)));
            var image = canvas.snapshot(null, null);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    if (image.getPixelReader()
                                    .getColor((int) pixel.getX() + dx, (int) pixel.getY() + dy)
                                    .getBrightness()
                            < .65) {
                        return true;
                    }
                }
            }
            return false;
        });
        assertThat(ink).as("Dimension line at " + x + ", " + y).isEqualTo(expected);
    }

    @Test
    void polygonSideCountCanBeSetAtThePointer() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-polygon");
        moveSketchPointer(20, 20);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-polygon-sides"))).isNull();
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).contains("Sides 6");
        sketchClick(20, 20, false);
        // Keep the sampled edge clear of the dashed circumcircle on low-resolution displays.
        moveSketchPointer(50, 20);
        double edgeY = 20 + 30 * Math.sin(Math.PI / 3);
        int solid = yellowPreviewPixels(12, 28, edgeY);
        assertThat(solid).isGreaterThan(10);
        key(KeyCode.X);
        assertThat(yellowPreviewPixels(12, 28, edgeY)).isBetween(solid / 3, solid * 5 / 6);
        key(KeyCode.X);
        key(KeyCode.TAB);
        assertThat(fx(() -> node("#sketch-polygon-sides").isFocused())).isTrue();
        key(KeyCode.DIGIT2);
        key(KeyCode.ENTER);
        assertThat(fx(() -> ((Label) node("#sketch-error")).getText())).contains("3–32");
        key(KeyCode.DIGIT8);
        key(KeyCode.ENTER);
        choice("sketch-polygon-mode", 1);
        moveSketchPointer(30, 32);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-polygon-sides.png"));
            return null;
        });
        sketchClick(30, 32, false);
        sketchReady();
        assertThat(sketchGeometry().entities()).hasSize(8);
        assertThat(sketchGeometry().entities().getFirst().at(0).distance(new SketchGeometry.Vec(30, 32)))
                .isLessThan(.3);
        click("constraint-cancel");
    }

    @Test
    void rectangleOriginSnapCreatesACornerConstraint() throws Exception {
        ready();
        fireOriginSnapControl("constrained-sketch");
        fireOriginSnapControl("choose-plane-xy");
        sketchReady();
        fireOriginSnapControl("sketch-tool-rectangle");
        dispatchSketchClick(0, 0);
        dispatchSketchClick(24, 16);
        sketchReady();

        fx(() -> {
            Platform.runLater(((ButtonBase) node("#sketch-create-type"))::fire);
            return null;
        });
        fx(() -> {
            ((ListView<?>) node("#sketch-type-results"))
                    .getSelectionModel()
                    .select(SketchTools.Tool.RECTANGLE_TWO_POINT.ordinal());
            return null;
        });
        fireOriginSnapControl("sketch-type-confirm");
        dispatchSketchClick(-24, -16);
        dispatchSketchClick(0, 0);
        sketchReady();

        var geometry = sketchGeometry();
        assertThat(geometry.entities()).hasSize(8);
        var originSnaps = geometry.constraints().stream()
                .filter(c ->
                        c.type() == SketchGeometry.Type.COINCIDENT && c.refs().contains(SketchGeometry.ORIGIN))
                .toList();
        assertThat(originSnaps).hasSize(2).allSatisfy(c -> {
            var corner = c.refs().getFirst();
            assertThat(geometry.point(corner).length()).isLessThan(.001);
        });
        fireOriginSnapControl("constraint-cancel");
    }

    @Test
    void lineSnapsToConstructionLineAndSmallCircleRim() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-line");
        click("sketch-construction");
        sketchClick(45, 8, false);
        sketchClick(45, 40, false);
        sketchReady();
        var guide = sketchGeometry().entities().getFirst();
        assertThat(guide.construction()).isTrue();
        key(KeyCode.ESCAPE);
        click("sketch-construction");
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(20, 20);
        sketchNumericPoint(21.5, 20);
        var circle = sketchGeometry().entities().getLast();

        click("sketch-tool-line");
        sketchClick(guide.at(0).x() - .5, 25, false);
        sketchClick(21.6, 20, false);
        sketchReady();
        var geometry = sketchGeometry();
        assertThat(geometry.entities()).hasSize(3);
        var line = geometry.entities().getLast();
        assertThat(line.at(0).x()).isCloseTo(guide.at(0).x(), within(.001));
        assertThat(line.at(1).distance(circle.point(SketchGeometry.Part.CENTER)))
                .isCloseTo(1.5, within(.001));
        assertThat(geometry.constraints().stream()
                        .filter(c -> c.type() == SketchGeometry.Type.COINCIDENT)
                        .map(SketchGeometry.Constraint::refs))
                .containsExactly(
                        List.of(line.ref(SketchGeometry.Part.START), guide.ref()),
                        List.of(line.ref(SketchGeometry.Part.END), circle.ref()));
        key(KeyCode.ESCAPE);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "line-snap-circle-rim.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void lineLengthGuideFollowsTheEndpointAndAcceptsAnExactLength() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-line");
        sketchClick(10, 10, false);
        moveSketchPointer(40, 10);
        fx(() -> {
            assertThat(((Label) node("#sketch-pointer-hint")).getText()).contains("Length", "mm", "Angle 0°");
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-line-length.png"));
            return null;
        });
        key(KeyCode.TAB);
        double preview = fx(() -> Double.parseDouble(((TextField) node("#sketch-size-length")).getText()));
        // Both the start click and the pointer move are quantized to screen pixels.
        double pointerTolerance = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            return 2
                    / editor.modelToScreen(new SketchGeometry.Vec(0, 0))
                            .distance(editor.modelToScreen(new SketchGeometry.Vec(1, 0)));
        });
        assertThat(preview).isCloseTo(30, within(pointerTolerance));
        key(KeyCode.DIGIT2);
        key(KeyCode.DIGIT5);
        key(KeyCode.TAB);
        assertThat(fx(() -> node("#sketch-size-angle").isFocused())).isTrue();
        key(KeyCode.MINUS);
        key(KeyCode.DIGIT3);
        key(KeyCode.DIGIT0);
        key(KeyCode.TAB);
        assertThat(fx(() -> node("#sketch-size-length").isFocused())).isTrue();
        key(KeyCode.TAB);
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().constraints())
                .extracting(SketchGeometry.Constraint::type)
                .contains(SketchGeometry.Type.LENGTH, SketchGeometry.Type.ANGLE);
        var line = sketchGeometry().entities().getFirst();
        assertThat(line.at(0).distance(line.at(1))).isCloseTo(25, within(1e-6));
        var delta = line.at(1).minus(line.at(0));
        assertThat(Math.toDegrees(Math.atan2(delta.y(), delta.x()))).isCloseTo(-30, within(1e-6));
        moveSketchPointer(line.at(1).x(), line.at(1).y() + 20);
        key(KeyCode.TAB);
        double next = fx(() -> Double.parseDouble(((TextField) node("#sketch-size-length")).getText()));
        assertThat(next).isCloseTo(20, within(pointerTolerance));
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
    }

    @Test
    void drawingSizeAcceptsAndKeepsAParameterFormula() throws Exception {
        ready();
        fx(() -> {
            ((ButtonBase) node("#constrained-sketch")).fire();
            ((ButtonBase) node("#choose-plane-xy")).fire();
            var controller = ((SketchEditor) node("#sketch-editor")).controller();
            controller.edit(
                    controller.definition(), controller.parameters().put("diameter", ParameterUnit.MM, "32", ""));
            return null;
        });
        sketchReady();
        var field = fx(() -> {
            ((ButtonBase) node("#sketch-tool-circle")).fire();
            var canvas = node("#sketch-canvas");
            var point = canvas.localToScreen(40, 40);
            canvas.fireEvent(new MouseEvent(
                    MouseEvent.MOUSE_CLICKED,
                    40,
                    40,
                    point.getX(),
                    point.getY(),
                    MouseButton.PRIMARY,
                    1,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    true,
                    null));
            canvas.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, "=", "", KeyCode.UNDEFINED, false, false, false, false));
            var input = (TextField) node("#sketch-size-radius");
            assertThat(input.getText()).isEqualTo("=");
            return input;
        });
        var enter = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false);
        fx(() -> {
            field.fireEvent(enter);
            assertThat(field.getStyleClass()).contains("invalid");
            return null;
        });
        assertThat(sketchGeometry().entities()).isEmpty();
        String expression = "=diameter / 2";
        fx(() -> {
            field.setText(expression);
            return null;
        });
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-size-formula.png"));
            field.fireEvent(enter);
            return null;
        });
        sketchReady();
        var geometry = sketchGeometry();
        assertThat(geometry.entities())
                .singleElement()
                .satisfies(circle -> assertThat(circle.value(2)).isCloseTo(16, within(1e-6)));
        var radius = geometry.constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.RADIUS)
                .findFirst()
                .orElseThrow();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .parameters()
                        .bindings()))
                .anySatisfy(binding -> {
                    assertThat(binding.target().field()).isEqualTo("constraint:" + radius.id());
                    assertThat(binding.expression()).isEqualTo(expression);
                });
        fx(() -> {
            ((ButtonBase) node("#constraint-cancel")).fire();
            return null;
        });
    }

    @Test
    void typeRadiusAndTabThroughRectangleSizeAtPointer() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-circle");
        sketchClick(10, 10, false);
        key(KeyCode.DIGIT7);
        assertThat(fx(() -> ((TextField) node("#sketch-size-radius")).getText()))
                .isEqualTo("7");
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entities().getFirst().value(2)).isCloseTo(7, within(1e-6));
        click("sketch-tool-rectangle");
        sketchClick(40, 30, false);
        moveSketchPointer(28, 20);
        key(KeyCode.DIGIT2);
        key(KeyCode.DIGIT4);
        key(KeyCode.TAB);
        assertThat(fx(() -> node("#sketch-size-height").isFocused())).isTrue();
        key(KeyCode.DIGIT1);
        key(KeyCode.DIGIT2);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-size-entry.png"));
            return null;
        });
        key(KeyCode.ENTER);
        sketchReady();
        var lines = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.LINE)
                .toList();
        assertThat(lines).hasSize(4);
        var bottom = lines.getFirst();
        assertThat(bottom.at(1).x() - bottom.at(0).x()).isCloseTo(24, within(1e-6));
        assertThat(lines.get(1).at(1).y() - bottom.at(0).y()).isCloseTo(12, within(1e-6));
        assertThat(bottom.at(0).x()).isLessThan(25);
        assertThat(sketchGeometry().constraints().stream()
                        .filter(c -> c.type().dimension())
                        .map(c -> c.values().getFirst()))
                .containsExactlyInAnyOrder(7., 24., 12.);
        click("sketch-tool-circle");
        sketchClick(45, 15, false);
        key(KeyCode.TAB);
        assertThat(fx(() -> node("#sketch-size-radius").isFocused())).isTrue();
        key(KeyCode.DIGIT0);
        key(KeyCode.ENTER);
        assertThat(fx(() -> node("#sketch-size-radius").getStyleClass())).contains("invalid");
        key(KeyCode.ESCAPE);
        assertThat(sketchGeometry().entities()).hasSize(5);
        click("constraint-cancel");
    }

    @Test
    void axisAlignmentToolChoosesTheNearestScreenAxisForALineOrTwoPoints() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        fx(() -> {
            var menu = (MenuButton) node("#sketch-constraint-menu");
            assertThat(menu.getItems())
                    .extracting(MenuItem::getId)
                    .contains("constraint-menu-alignment")
                    .doesNotContain("constraint-menu-horizontal", "constraint-menu-vertical");
            return null;
        });
        for (boolean horizontal : List.of(true, false)) {
            click("sketch-tool-line");
            sketchClick(horizontal ? 10 : -25, 10, false);
            sketchClick(horizontal ? 20 : 0, horizontal ? 35 : 20, false);
            key(KeyCode.ESCAPE);
            sketchReady();
            var entity = sketchGeometry().entities().getLast();
            if (horizontal) {
                sketchReference(entity.id());
                click("constraint-alignment");
            } else {
                click("constraint-alignment");
                sketchReference(entity.ref(SketchGeometry.Part.START).toString());
                assertThat(sketchGeometry().constraints()).hasSize(1);
                sketchReference(entity.ref(SketchGeometry.Part.END).toString());
            }
            sketchReady();
            fx(() -> {
                var editor = (SketchEditor) node("#sketch-editor");
                var line = editor.controller().definition().entity(entity.id());
                var delta = editor.modelToScreen(line.at(1)).subtract(editor.modelToScreen(line.at(0)));
                assertThat(horizontal ? delta.getY() : delta.getX()).isCloseTo(0, within(1e-4));
                assertThat(Math.abs(horizontal ? delta.getX() : delta.getY())).isGreaterThan(1);
                var list = (ListView<?>) node("#sketch-constraints");
                assertThat(list.lookupAll(".list-cell").stream()
                                .map(cell -> ((ListCell<?>) cell).getText())
                                .filter(java.util.Objects::nonNull))
                        .contains(horizontal ? "— Horizontal" : "│ Vertical");
                return null;
            });
        }
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-axis-alignment.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void sketchShowsWhichTextCrossesTheExtrusionBoundary() throws Exception {
        ready();
        rectangleDraft(60, 20, 0);
        sketchType(SketchTools.Tool.TEXT);
        text("sketch-text-content", "Door");
        text("sketch-text-angle", "0");
        text("sketch-text-height", "10");
        sketchNumericPoint(10, 18);
        key(KeyCode.ESCAPE);
        click("sketch-fit");
        fx(() -> {
            var warning = (Label) node("#sketch-profile-warning");
            assertThat(warning.isVisible()).isTrue();
            assertThat(warning.getText()).contains("Door", "-top");
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-profile-warning.png"));
            return null;
        });
        click("sketch-undo");
        sketchReady();
        assertThat(fx(() -> stage.getScene().lookup("#sketch-profile-warning").isVisible()))
                .isFalse();
        click("constraint-cancel");
    }

    @Test
    void pointerGuidesCirclePlacementAndDimensionSelection() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-circle");
        moveSketchPointer(20, 20);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).isEqualTo("Place center");
        sketchClick(20, 20, false);
        moveSketchPointer(32, 20);
        fx(() -> {
            var guide = (Label) node("#sketch-pointer-hint");
            assertThat(guide.isVisible()).isTrue();
            assertThat(guide.isMouseTransparent()).isTrue();
            assertThat(guide.getText()).contains("radius", "mm");
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-pointer-guide.png"));
            return null;
        });
        sketchClick(32, 20, false);
        sketchReady();
        key(KeyCode.D);
        moveSketchPointer(20, 20);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText()))
                .isEqualTo("Select geometry to dimension");
        sketchClick(20, 20, false);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).isEqualTo("Select the second reference");
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-pointer-hint").isVisible()))
                .isFalse();
        click("sketch-tool-rectangle");
        moveSketchPointer(5, 5);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).isEqualTo("Place first corner");
        sketchClick(5, 5, false);
        moveSketchPointer(10, 10);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).contains("opposite corner", "×");
        click("sketch-tool-point");
        moveSketchPointer(12, 12);
        assertThat(fx(() -> ((Label) node("#sketch-pointer-hint")).getText())).contains("place a sketch point");
        click("constraint-cancel");
    }

    private void moveSketchPointer(double x, double y) throws Exception {
        fx(() -> {
            robot.mouseMove(((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(x, y)));
            return null;
        });
        Thread.sleep(100);
    }

    @Test
    void dimensionShortcutSetsTheRadiusOfASmallCircleInEitherClickOrder() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-circle");
        double radius = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var center = editor.modelToScreen(new SketchGeometry.Vec(20, 20));
            var unit = editor.modelToScreen(new SketchGeometry.Vec(21, 20));
            return 5 / center.distance(unit);
        });
        sketchClick(20, 20, false);
        sketchClick(20 + radius, 20, false);
        sketchReady();
        var circle = sketchGeometry().entities().getFirst();
        var rim = circle.at(0);
        var center = circle.point(SketchGeometry.Part.CENTER);
        key(KeyCode.D);
        sketchClick(rim.x(), rim.y(), false);
        sketchClick(center.x(), center.y(), false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(circle.value(2), within(.001));
        key(KeyCode.ESCAPE);
        key(KeyCode.ESCAPE);
        key(KeyCode.D);
        sketchClick(center.x(), center.y(), false);
        sketchClick(rim.x(), rim.y(), false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(circle.value(2), within(.001));
        text("sketch-inline-dimension", "5");
        key(KeyCode.ENTER);
        sketchReady();
        var geometry = sketchGeometry();
        assertThat(geometry.entity(circle.id()).value(2)).isCloseTo(5, within(.001));
        assertThat(geometry.constraints().stream().filter(c -> c.type() == SketchGeometry.Type.RADIUS))
                .singleElement()
                .satisfies(c -> assertThat(c.refs()).containsExactly(circle.ref()));
        key(KeyCode.ESCAPE);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "small-circle-radius-dimension.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void dimensionBetweenConcentricRimsEditsTheRadialGap() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        for (int radius : List.of(10, 25)) {
            sketchType(SketchTools.Tool.CIRCLE_CENTER);
            sketchNumericPoint(0, 0);
            sketchNumericPoint(radius, 0);
            sketchReady();
            click("sketch-tool-select");
        }
        key(KeyCode.D);
        sketchClick(10, 0, false);
        sketchClick(25, 0, false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(15, within(.001));
        text("sketch-inline-dimension", "12");
        key(KeyCode.ENTER);
        sketchReady();
        var circles = sketchGeometry().entities();
        assertThat(circles.getLast().value(2) - circles.getFirst().value(2)).isCloseTo(12, within(.001));
        key(KeyCode.ESCAPE);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "concentric-gap.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void dimensionFromCircleCenterToRectangleSide() throws Exception {
        rectangleDraft(60, 40, 0);
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(40, 20);
        sketchNumericPoint(45, 20);
        sketchReady();
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(40, 20, false);
        sketchClick(60, 18, false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(20, within(.001));
        text("sketch-inline-dimension", "15");
        key(KeyCode.ENTER);
        sketchReady();
        var dimension = sketchGeometry().constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.DISTANCE)
                .findFirst()
                .orElseThrow();
        assertThat(dimension.refs().getFirst().part()).isEqualTo(SketchGeometry.Part.CENTER);
        assertThat(dimension.values().getFirst()).isEqualTo(15.);
        assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.labelPosition(dimension))
                .isPresent();
        key(KeyCode.ESCAPE);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "center-to-line-dimension.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void constructionModeChangesTheActiveRectanglePreviewAndItsGeometry() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() ->
                        ((javafx.scene.text.Text) node("#sketch-construction").lookup(".shortcut-key")).getText()))
                .isEqualTo("X");
        click("sketch-tool-rectangle");
        sketchClick(10, 10, false);
        moveSketchPointer(45, 30);
        int solid = yellowPreviewPixels();
        assertThat(solid).as("Visible solid preview edge").isGreaterThan(20);
        key(KeyCode.X);
        int dashed = yellowPreviewPixels();
        // A 7-on, 5-off stroke gains antialiased end caps on each dash.
        assertThat(dashed).as("Preview edge contains both dashes and gaps").isBetween(solid / 2, solid * 5 / 6);
        key(KeyCode.X);
        assertThat(yellowPreviewPixels()).isEqualTo(solid);
        key(KeyCode.X);
        sketchClick(45, 30, false);
        sketchReady();
        assertThat(sketchGeometry().entities()).hasSize(4).allMatch(SketchGeometry.Entity::construction);
        assertThat(sketchGeometry().boundary()).isEmpty();
        click("constraint-cancel");
    }

    private int yellowPreviewPixels() throws Exception {
        return yellowPreviewPixels(12, 43, 10);
    }

    private int yellowPreviewPixels(double fromX, double toX, double modelY) throws Exception {
        return fx(() -> {
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var editor = (SketchEditor) node("#sketch-editor");
            var start = canvas.screenToLocal(editor.modelToScreen(new SketchGeometry.Vec(fromX, modelY)));
            var end = canvas.screenToLocal(editor.modelToScreen(new SketchGeometry.Vec(toX, modelY)));
            var image = canvas.snapshot(null, null);
            int count = 0;
            var direction = end.subtract(start).normalize();
            var normal = new javafx.geometry.Point2D(-direction.getY(), direction.getX());
            for (int distance = 0; distance < start.distance(end); distance++) {
                var point = start.add(direction.multiply(distance));
                for (int offset = -2; offset <= 2; offset++) {
                    var sample = point.add(normal.multiply(offset));
                    var color = image.getPixelReader().getColor((int) sample.getX(), (int) sample.getY());
                    if (color.getRed() > color.getBlue() + .25) {
                        count++;
                        break;
                    }
                }
            }
            return count;
        });
    }

    @Test
    void constructionShortcutRestoresTheRectangleBoundary() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        sketchClick(30, 0, false);
        key(KeyCode.X);
        sketchReady();
        var guide = sketchGeometry().entities().stream()
                .filter(SketchGeometry.Entity::construction)
                .findFirst()
                .orElseThrow();
        assertThat(sketchGeometry().boundary()).doesNotContain(guide.id());
        click("sketch-tool-select");
        sketchClick(30, 0, false);
        key(KeyCode.X);
        sketchReady();
        assertThat(sketchGeometry().entity(guide.id()).construction()).isFalse();
        assertThat(sketchGeometry().boundary()).contains(guide.id());
        click("constraint-cancel");
    }

    @Test
    void standalonePointsOpenAndDriveActualPointToPointDistance() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-point");
        sketchClick(10, 10, false);
        sketchReady();
        click("sketch-tool-point");
        sketchClick(40, 50, false);
        sketchReady();
        assertThat(sketchGeometry().entities().size()).isEqualTo(2);
        var placed = sketchGeometry().entities();
        double initialDistance = placed.get(0).at(0).distance(placed.get(1).at(0));
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(10, 10, false);
        sketchClick(40, 50, false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(initialDistance, org.assertj.core.data.Offset.offset(1e-4));
        text("sketch-inline-dimension", "60");
        key(KeyCode.ENTER);
        sketchReady();
        var g = sketchGeometry();
        var dimension = g.constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.DISTANCE)
                .findFirst()
                .orElseThrow();
        assertThat(g.point(dimension.refs().get(0))
                        .distance(g.point(dimension.refs().get(1))))
                .isCloseTo(60, org.assertj.core.data.Offset.offset(1e-6));
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
    }

    @Test
    void dimensionSnapsAndHighlightsNearbyLinesAndPointsWithoutAutoConstraints() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        assertThat(fx(() -> node("#sketch-auto").getParent()))
                .isSameAs(fx(() -> node("#sketch-constraint-menu").getParent()));
        click("sketch-auto");
        click("sketch-tool-select");
        click("sketch-fit");
        key(KeyCode.D);
        dimensionSnapClick(60, 40, 7, 0);
        String pointSelection = fx(() -> ((Label) node("#sketch-selection")).getText());
        assertThat(pointSelection.contains(".start") || pointSelection.contains(".end"))
                .as(pointSelection)
                .isTrue();
        assertThat(fx(() -> stage.getScene().lookup("#sketch-inline-dimension")))
                .as("Snapping selects the point instead of placing a label")
                .isNull();
        click("sketch-clear-selection");
        dimensionSnapClick(0, 20, -7, 0);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText().contains("left")))
                .isTrue();
        dimensionSnapClick(60, 20, 7, 0);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText().contains("right")))
                .isTrue();
        assertThat(fx(() -> node("#sketch-inline-dimension")))
                .as("Second line opens the field immediately")
                .isNotNull();
        String pair = fx(() -> ((Label) node("#sketch-selection")).getText());
        sketchClick(30, 0, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText()))
                .as("Third line cannot change the active dimension")
                .isEqualTo(pair);
        text("sketch-inline-dimension", "80");
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .result()
                        .solved()))
                .isTrue();
        assertThat(sketchGeometry().constraints().stream()
                        .anyMatch(c -> c.type() == SketchGeometry.Type.DISTANCE
                                && c.values().getFirst() == 80))
                .isTrue();
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
    }

    @Test
    void deletingClickedDimensionPreservesGeometryAndSupportsUndoRedo() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(0, 0, false);
        sketchClick(0, 40, false);
        text("sketch-inline-dimension", "40");
        key(KeyCode.ENTER);
        sketchReady();
        key(KeyCode.ESCAPE);
        var before = sketchGeometry();
        var dimension = before.constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.DISTANCE_Y)
                .findFirst()
                .orElseThrow();
        var origin = new SketchGeometry.Vec(0, 0);
        var point = new SketchGeometry.Vec(0, 20);
        var initial = fx(() -> ((SketchEditor) node("#sketch-editor")).modelToScreen(point));
        click("sketch-view-clockwise");
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var delta = editor.modelToScreen(point).subtract(editor.modelToScreen(origin));
            assertThat(delta.getX()).isCloseTo(0, within(.01));
            assertThat(delta.getY()).isPositive();
            return null;
        });
        click("sketch-view-anticlockwise");
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .modelToScreen(point)
                        .distance(initial)))
                .isLessThan(.01);
        click("sketch-view-clockwise");
        assertThat(sketchGeometry()).isEqualTo(before);
        // Pick near the end of the now vertical dimension label.
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var midpoint = editor.modelToScreen(new SketchGeometry.Vec(0, 20));
            var axis = editor.modelToScreen(new SketchGeometry.Vec(1, 20))
                    .subtract(midpoint)
                    .normalize();
            robot.mouseMove(midpoint.add(axis.multiply(20)).add(0, 15));
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "rotated-sketch-dimension.png"));
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
        assertThat(fx(() -> ((ListView<?>) node("#sketch-constraints"))
                        .getSelectionModel()
                        .getSelectedItem()))
                .isEqualTo(dimension);
        key(KeyCode.DELETE);
        sketchReady();
        var after = sketchGeometry();
        assertThat(after.entities())
                .as("Deleting a dimension must preserve its geometry")
                .isEqualTo(before.entities());
        assertThat(after.boundary()).isEqualTo(before.boundary());
        assertThat(after.constraints())
                .isEqualTo(before.constraints().stream()
                        .filter(c -> !c.id().equals(dimension.id()))
                        .toList());
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(before);
        click("sketch-redo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(after);
        sketchClick(30, 0, false);
        key(KeyCode.DELETE);
        sketchReady();
        assertThat(sketchGeometry().entities().size())
                .as("Selecting geometry afterwards must still allow geometry deletion")
                .isEqualTo(before.entities().size() - 1);
        click("constraint-cancel");
    }

    private void dimensionSnapClick(double x, double y, double dx, double dy) throws Exception {
        fx(() -> {
            var target = ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(x, y));
            robot.mouseMove(target.add(dx, dy));
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        boolean highlighted;
        do {
            Thread.sleep(30);
            highlighted = fx(() -> {
                var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
                var screen = ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(x, y));
                var pixel = canvas.screenToLocal(screen);
                var image = canvas.snapshot(null, null);
                for (int ox = -2; ox <= 2; ox++) {
                    for (int oy = -2; oy <= 2; oy++) {
                        var color = image.getPixelReader().getColor((int) pixel.getX() + ox, (int) pixel.getY() + oy);
                        if (color.getBlue() > .8 && color.getRed() < .3 && color.getGreen() > .4) return true;
                    }
                }
                return false;
            });
        } while (!highlighted && System.nanoTime() < deadline);
        assertThat(highlighted)
                .as("Nearby dimension reference must visibly highlight before clicking")
                .isTrue();
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(60);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
    }

    @Test
    void revolvesASketchFromTheSolidMenuAndEditsTheAngleInHistory() throws Exception {
        var sketch =
                new Feature.Sketch("profile", "section", Feature.Plane.origin("XY"), new Feature.Rectangle(2, 0, 2, 3));
        var input = directory.resolve("revolution.vxb");
        DocumentWriter.save(new CadDocument("revolution", List.of(sketch), 1), input, false);
        open(input);
        click("history-0");
        click("operations-menu");
        fx(() -> {
            assertThat(revolveMenuItem().isDisable()).isFalse();
            var hint = (javafx.scene.text.Text) node("#revolve").lookup(".shortcut-key");
            assertThat(hint).isNotNull();
            assertThat(hint.getText()).isEqualTo("R");
            assertThat(hint.isUnderline()).isTrue();
            return null;
        });
        key(KeyCode.ESCAPE);
        key(KeyCode.R);
        ready();
        assertThat(awaitRevolutionPreview()).hasSize(1);
        assertThat(document().features()).containsExactly(sketch);
        fx(() -> {
            assertThat(((ComboBox<?>) node("#revolve-axis")).getItems())
                    .noneMatch(item -> item instanceof BodyRevolution.AxisReference ref
                            && ref.input().index() == 2);
            ((ComboBox<?>) node("#revolve-extent")).getSelectionModel().select(1);
            return null;
        });
        text("revolve-angle", "90");
        var partial = awaitRevolutionPreview().getFirst();
        assertThat(fx(() -> partial.getBoundsInLocal().getWidth())).isCloseTo(4, within(1e-4));
        assertThat(document().features()).containsExactly(sketch);
        fx(() -> {
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "revolve.png"));
            return null;
        });
        click("revolve-apply");
        ready();
        assertThat(fx(() -> revolutionPreview().getChildren().isEmpty())).isTrue();
        var created = document().features().getLast();
        assertThat(BodyRevolution.from(created).angle()).isEqualTo(90);
        assertThat(volume()).isCloseTo(9 * Math.PI, within(1e-6));

        click("history-1");
        click("edit-revolution");
        awaitRevolutionEditor();
        text("revolve-angle", "180");
        var editedPreview = awaitRevolutionPreview().getFirst();
        assertThat(fx(() -> editedPreview.getBoundsInLocal().getWidth())).isCloseTo(8, within(1e-4));
        assertThat(document().features().getLast()).isEqualTo(created);
        click("cancel-tool");
        assertThat(fx(() -> revolutionPreview().getChildren().isEmpty())).isTrue();
        assertThat(document().features().getLast()).isEqualTo(created);
        click("edit-revolution");
        awaitRevolutionEditor();
        text("revolve-angle", "180");
        awaitRevolutionPreview();
        click("revolve-apply");
        ready();
        var edited = document().features().getLast();
        assertThat(edited.id()).isEqualTo(created.id());
        assertThat(BodyRevolution.from(edited).angle()).isEqualTo(180);
        assertThat(volume()).isCloseTo(18 * Math.PI, within(1e-6));
    }

    @Test
    void revolveRejectsAZeroVolumeAxisPickedFromAnotherSketch() throws Exception {
        var profile =
                new Feature.Sketch("profile", "section", Feature.Plane.origin("XY"), new Feature.Rectangle(2, 0, 2, 3));
        var line = new SketchGeometry.Entity("line", SketchGeometry.Kind.LINE, List.of(1d, 0d, 1d, 6d), true);
        var axis = new Feature.Sketch(
                "axis",
                "axis",
                Feature.Plane.origin("XZ"),
                new Feature.Constrained(new SketchGeometry(List.of(line), List.of(), List.of())));
        var file = directory.resolve("zero-volume-axis.vxb");
        DocumentWriter.save(new CadDocument("zero-volume", List.of(profile, axis), 2), file, false);
        fx(() -> workbench.controller().openOriginal(file)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) workbench.lookup("#history-0")).fire();
            assertThat(revolveMenuItem().isDisable()).isFalse();
            revolveMenuItem().fire();
            return null;
        });
        awaitRevolutionPreview();
        var invalid = new BodyRevolution.SketchLine("axis", "line");
        fx(() -> {
            var choices = (ComboBox<?>) workbench.lookup("#revolve-axis");
            int index = choices.getItems().indexOf(invalid);
            assertThat(index).isNotNegative();
            choices.getSelectionModel().select(index);
            assertThat(workbench.lookup("#revolve-apply").isDisabled()).isTrue();
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline
                && fx(() -> workbench.lookup("#revolve-preview-error") == null
                        || !workbench.lookup("#revolve-preview-error").isVisible())) {
            Thread.sleep(25);
        }
        fx(() -> {
            var choices = (ComboBox<?>) workbench.lookup("#revolve-axis");
            assertThat(choices.getValue()).isNull();
            assertThat(choices.getItems().stream().anyMatch(invalid::equals)).isFalse();
            assertThat(((Label) workbench.lookup("#revolve-preview-error")).getText())
                    .contains("zero volume");
            assertThat(workbench.lookup("#revolve-apply").isDisabled()).isTrue();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "revolve-zero-volume.png"));
            return null;
        });
        assertThat(document().features()).containsExactly(profile, axis);
    }

    @Test
    void editsRevolutionUsingBodiesAndEdgesFromBeforeLaterModifiers() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var block = new Feature.BodyRef("block", "body");
        var section = new Feature.ProfileRef("section", "profile");
        var y = new BodyRevolution.AxisReference(new dev.voxelbrew.api.model.ConstructionFeature.Input(
                dev.voxelbrew.api.model.ConstructionFeature.Selection.ORIGIN_AXIS,
                "",
                "",
                1,
                new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(0, 0, 0)));
        var revolution = new BodyRevolution(
                new BodyRevolution.SketchProfile(section),
                y,
                false,
                BodyRevolution.Extent.FULL,
                0,
                0,
                BodyRevolution.Operation.NEW_BODY,
                List.of());
        var document = new CadDocument(
                "historical-revolution",
                List.of(
                        new Feature.Sketch("base", "profile", plane, new Feature.Rectangle(-5, -2, 10, 10)),
                        new Feature.Extrude("block", new Feature.ProfileRef("base", "profile"), 6),
                        new Feature.Sketch("section", "profile", plane, new Feature.Rectangle(0, 0, 2, 3)),
                        revolution.feature("revolution"),
                        new Feature.EdgeFinish("round", block, Feature.EdgeFinish.Kind.FILLET, .25, List.of(1))),
                5);
        var file = directory.resolve("historical-revolution.vxb");
        DocumentWriter.save(document, file, false);
        open(file);
        var historical = fx(() -> {
                    assertThat(workbench.controller().build().bodies())
                            .extracting(DocumentController.Body::output)
                            .contains(new Feature.BodyRef("round", "body"))
                            .doesNotContain(block);
                    return workbench.controller().buildBefore(document, "revolution");
                })
                .get(20, TimeUnit.SECONDS);
        click("history-3");
        click("edit-revolution");
        awaitRevolutionEditor();
        fx(() -> {
            var axis = (ComboBox<?>) node("#revolve-axis");
            var edge = axis.getItems().stream()
                    .filter(item -> item instanceof BodyRevolution.AxisReference ref
                            && ref.input().selection() == dev.voxelbrew.api.model.ConstructionFeature.Selection.EDGE
                            && ref.input().source().equals("block")
                            && ref.input().index() == 0)
                    .findFirst()
                    .orElseThrow();
            var body = historical.bodies().getFirst();
            pickFirstRevolutionEdge(body);
            assertThat(axis.getValue()).isEqualTo(edge);
            axis.getSelectionModel().select(axis.getItems().indexOf(y));
            ((ComboBox<?>) node("#revolve-operation"))
                    .getSelectionModel()
                    .select(BodyRevolution.Operation.CUT.ordinal());
            assertThat(((ComboBox<?>) node("#revolve-target")).getValue()).isEqualTo(block);
            return null;
        });
        var cutPreview = awaitRevolutionPreview();
        assertThat(cutPreview).extracting(Node::getId).containsExactly("revolution-preview-block.body");
        assertThat(BodyRevolution.from(document().features().get(3)).operation())
                .isEqualTo(BodyRevolution.Operation.NEW_BODY);
        click("revolve-apply");
        ready();
        var edited = BodyRevolution.from(document().features().get(3));
        assertThat(edited.operation()).isEqualTo(BodyRevolution.Operation.CUT);
        assertThat(edited.targets()).containsExactly(block);
        assertThat(document().cursor()).isEqualTo(5);
        fx(() -> {
            workbench.controller().cursor(4);
            return null;
        });
        ready();
        assertThat(volume()).isCloseTo(600 - 6 * Math.PI, within(1e-6));
    }

    private void pickFirstRevolutionEdge(DocumentController.Body body) {
        var view = findBodyView(workbench.viewport(), "body-" + body.id());
        assertThat(view).isNotNull();
        var mesh = body.mesh();
        int triangle = java.util.stream.IntStream.range(0, mesh.triangleCount())
                .filter(index -> body.edgesOnFace(mesh.faceIndex(index)).contains(1))
                .findFirst()
                .orElseThrow();
        double[] samples = body.edgeSamples();
        assertThat(samples[16]).isEqualTo(1);
        var sample = workbench.viewport().modelToScreen(new Point3D(samples[17], samples[18], samples[19]));
        var pick = new PickResult(view, Point3D.ZERO, 0, triangle, null);
        view.fireEvent(new MouseEvent(
                MouseEvent.MOUSE_CLICKED,
                0,
                0,
                sample.getX(),
                sample.getY(),
                MouseButton.PRIMARY,
                1,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                true,
                pick));
    }

    private void awaitRevolutionEditor() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (fx(() -> workbench.lookup("#revolve-axis") != null)) return;
            Thread.sleep(25);
        }
        fail("The revolution editor did not finish loading its historical inputs");
    }

    private Group revolutionPreview() {
        return (Group)
                ((SubScene) workbench.lookup("#viewport-scene")).getRoot().lookup("#revolution-preview");
    }

    private List<Node> awaitRevolutionPreview() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            var results = fx(() -> List.copyOf(revolutionPreview().getChildren()));
            if (!results.isEmpty()) return results;
            Thread.sleep(25);
        }
        throw new AssertionError("Missing revolution preview");
    }

    @Test
    void polishRibPicksAnOpenCurveAndCommitsThePreview() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "base-profile", plane, new Feature.Rectangle(0, 0, 40, 10));
        var solid = new Feature.Extrude("solid", new Feature.ProfileRef("base", "base-profile"), 10);
        var first = Sketches.entity("a", SketchGeometry.Kind.LINE, false, 8, 11, 32, 11);
        var second = Sketches.entity("b", SketchGeometry.Kind.LINE, false, 8, 13, 32, 13);
        var geometry = new SketchGeometry(List.of(first, second), List.of(), List.of());
        var profile = new Feature.Sketch(
                "section", "section-profile", new Feature.Plane("section-plane", 5), new Feature.Constrained(geometry));
        var input = directory.resolve("open rib profile.vxb");
        DocumentWriter.save(new CadDocument("rib-preview", List.of(base, solid, profile), 3), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();

        fx(() -> {
            var item = ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(command -> "rib".equals(command.getId()))
                            .findFirst()
                            .orElseThrow();
            assertThat(item.getText()).isEqualTo("Żebro");
            var caption = (Label) ((CustomMenuItem) item).getContent();
            var fragments = ((Pane) caption.getGraphic()).getChildren().getLast();
            var letter =
                    (javafx.scene.text.Text) ((Pane) fragments).getChildren().get(1);
            assertThat(((javafx.scene.text.Text)
                                    ((Pane) fragments).getChildren().getFirst())
                            .getText())
                    .isEqualTo("Żebro (");
            assertThat(letter.getText()).isEqualTo("I");
            assertThat(letter.isUnderline()).isTrue();
            assertThat(item.getAccelerator()).isEqualTo(KeyboardShortcuts.primary("rib"));
            workbench.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.I, false, false, false, false));
            assertThat(node("#rib-profile")).isNotNull();
            workbench.viewport().standardView("Top");
            return null;
        });
        ready();
        fx(() -> {
            var viewport = node("#viewport-scene");
            var screen = workbench.viewport().modelToScreen(new Point3D(10, 13, 5));
            var local = viewport.screenToLocal(screen);
            viewport.fireEvent(new MouseEvent(
                    MouseEvent.MOUSE_CLICKED,
                    local.getX(),
                    local.getY(),
                    screen.getX(),
                    screen.getY(),
                    MouseButton.PRIMARY,
                    1,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    true,
                    false,
                    true,
                    new PickResult(viewport, local.getX(), local.getY())));
            return null;
        });
        ready();
        fx(() -> {
            assertThat(((ComboBox<?>) node("#rib-profile")).getSelectionModel().getSelectedIndex())
                    .isEqualTo(1);
            ((FormulaField) node("#rib-thickness")).setText("1 mm + 2 mm");
            return null;
        });
        ready();
        fx(() -> {
            ((CheckBox) node("#rib-reverse")).setSelected(true);
            return null;
        });
        ready();
        assertThat(volume()).isCloseTo(4000, within(1e-6));
        fx(() -> {
            var message = (Label) node("#tool-error");
            assertThat(message.getText()).contains("Część profilu omija bryłę");
            assertThat(message.getHeight()).isGreaterThan(30);
            assertThat(node("#rib-apply").isDisabled()).isTrue();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "rib-preview-error.png"));
            ((CheckBox) node("#rib-reverse")).setSelected(false);
            ((ComboBox<?>) node("#rib-extent")).getSelectionModel().select(1);
            var depth = (FormulaField) node("#rib-depth");
            depth.setText("2 mm + 2 mm");
            depth.requestFocus();
            return null;
        });
        ready();
        fx(() -> {
            ((ScrollPane) node("#modeling-properties-scroll")).setVvalue(1);
            stage.getScene().getRoot().layout();
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "rib-preview.png"));
            var apply = (Button) node("#rib-apply");
            assertThat(apply.isDisabled()).isFalse();
            apply.fire();
            return null;
        });
        ready();
        var saved = document();
        var feature = saved.features().getLast();
        var rib = Rib.from(feature);
        assertThat(rib.thickness()).isEqualTo(3);
        assertThat(saved.parameters().binding(new ParameterSet.Target(feature.id(), "thickness")))
                .isEqualTo("1 mm + 2 mm");
        assertThat(saved.parameters().binding(new ParameterSet.Target(feature.id(), "depth")))
                .isEqualTo("2 mm + 2 mm");
        assertThat(volume()).isCloseTo(4216, within(1e-6));
        fx(() -> {
            ((Button) node("#edit-rib")).fire();
            assertThat(((FormulaField) node("#rib-thickness")).getText()).isEqualTo("1 mm + 2 mm");
            assertThat(((FormulaField) node("#rib-depth")).getText()).isEqualTo("2 mm + 2 mm");
            return null;
        });
    }

    @Test
    void savedRibCanBeRetargetedToAnotherEarlierBody() throws Exception {
        retargetSavedRib(false);
    }

    @Test
    void savedRibWithMissingTargetCanBeRepaired() throws Exception {
        retargetSavedRib(true);
    }

    private void retargetSavedRib(boolean missingTarget) throws Exception {
        var plane = Feature.Plane.origin("XY");
        var first = new Feature.Sketch("first", "rectangle", plane, new Feature.Rectangle(0, 0, 40, 10));
        var firstBody = new Feature.Extrude("first-body", new Feature.ProfileRef("first", "rectangle"), 10);
        var second = new Feature.Sketch("second", "rectangle", plane, new Feature.Rectangle(0, 16, 40, 10));
        var secondBody = new Feature.Extrude("second-body", new Feature.ProfileRef("second", "rectangle"), 10);
        var line = Sketches.entity("line", SketchGeometry.Kind.LINE, false, 8, 13, 32, 13);
        var geometry = new SketchGeometry(List.of(line), List.of(), List.of());
        var section = new Feature.Sketch(
                "section", "profile", new Feature.Plane("section-plane", 5), new Feature.Constrained(geometry));
        var open = dev.voxelbrew.engine.sketch.SketchProfiles.openProfiles(geometry)
                .getFirst();
        var firstTarget = new Feature.BodyRef(firstBody.id(), "body");
        var secondTarget = new Feature.BodyRef(secondBody.id(), "body");
        var savedTarget = missingTarget ? new Feature.BodyRef("missing-body", "body") : firstTarget;
        var rib = new Rib(
                new Feature.ProfileRef(section.id(), open.id()),
                savedTarget,
                2,
                Rib.ThicknessDirection.SYMMETRIC,
                false,
                null);
        var features = List.of(first, firstBody, second, secondBody, section, rib.feature("rib-feature"));
        var input = directory.resolve("saved rib.vxb");
        DocumentWriter.save(new CadDocument("saved-rib", features, features.size()), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();

        fx(() -> {
            ((Button) node("#history-5")).fire();
            ((Button) node("#edit-rib")).fire();
            var targets = (ComboBox<?>) node("#rib-target");
            assertThat(targets.getItems().stream()
                            .map(Feature.BodyRef.class::cast)
                            .toList())
                    .containsExactlyElementsOf(
                            missingTarget
                                    ? List.of(firstTarget, secondTarget, savedTarget)
                                    : List.of(firstTarget, secondTarget));
            assertThat(targets.getValue()).isEqualTo(savedTarget);
            targets.getSelectionModel().select(1);
            ((CheckBox) node("#rib-reverse")).setSelected(true);
            return null;
        });
        ready();
        fx(() -> {
            var apply = (Button) node("#rib-apply");
            assertThat(apply.isDisabled()).isFalse();
            apply.fire();
            return null;
        });
        ready();
        var saved = directory.resolve("retargeted rib.vxb");
        DocumentWriter.save(document(), saved, false);
        fx(() -> workbench.controller().openOriginal(saved)).get(20, TimeUnit.SECONDS);
        ready();
        assertThat(Rib.from(document().features().getLast()).target()).isEqualTo(secondTarget);
        assertThat(volume()).isCloseTo(8144, within(1e-6));
    }

    @Test
    void extrusionOffersPlanarBodyFacesAndPicksTheClickedFace() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "base-profile", plane, new Feature.Rectangle(0, 0, 25, 20));
        var solid = new Feature.Extrude("solid", new Feature.ProfileRef("base", "base-profile"), 12);
        var profile = new Feature.Sketch("profile", "circle", plane, new Feature.Circle(10, 10, 4));
        var input = directory.resolve("body plane.vxb");
        DocumentWriter.save(new CadDocument("extrusion-face", List.of(base, solid, profile), 3), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-2")).fire();
            ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(item -> "extrude".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            workbench.viewport().standardView("Top");
            return null;
        });
        ready();
        fx(() -> {
            robot.mouseMove(workbench.viewport().modelToScreen(new Point3D(12, 12, 12)));
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        ready();
        fx(() -> {
            assertThat(((ComboBox<?>) node("#extrude-start"))
                            .getSelectionModel()
                            .getSelectedIndex())
                    .isEqualTo(2);
            assertThat(((ComboBox<?>) node("#extrude-start-plane")).getItems())
                    .hasSize(2)
                    .allMatch(ExtrusionStart.BodyFace.class::isInstance);
            var selected = (ExtrusionStart.BodyFace) ((ComboBox<?>) node("#extrude-start-plane")).getValue();
            assertThat(selected.nz()).isCloseTo(1, within(1e-8));
            ((Button) node("#commit-extrusion")).fire();
            return null;
        });
        ready();
        assertThat(BodyExtrusion.from(document().features().getLast()).start())
                .isInstanceOf(ExtrusionStart.BodyFace.class);
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree"))
                        .getRoot()
                        .getChildren()
                        .getFirst()
                        .getChildren()
                        .getLast()
                        .getValue()
                        .toString()))
                .isEqualTo("4  Extrude");
        assertThat(fx(() -> workbench
                        .controller()
                        .build()
                        .bodies()
                        .getLast()
                        .bounds()
                        .minZ()))
                .isCloseTo(12, within(1e-6));
    }

    @Test
    void embossPicksTheBodyFaceAndSignedDepthSelectsTheEffect() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var base = new Feature.Sketch("base", "base-profile", plane, new Feature.Rectangle(0, 0, 25, 20));
        var solid = new Feature.Extrude("solid", new Feature.ProfileRef("base", "base-profile"), 12);
        var profile = new Feature.Sketch("profile", "circle", plane, new Feature.Circle(10, 10, 4));
        var input = directory.resolve("emboss.vxb");
        DocumentWriter.save(new CadDocument("emboss-face", List.of(base, solid, profile), 3), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-2")).fire();
            var operations = (MenuButton) node("#operations-menu");
            var item = (CustomMenuItem) operations.getItems().stream()
                    .filter(candidate -> "emboss".equals(candidate.getId()))
                    .findFirst()
                    .orElseThrow();
            var caption = (Label) item.getContent();
            var graphic = (javafx.scene.layout.HBox) caption.getGraphic();
            var fragments = (javafx.scene.layout.HBox) graphic.getChildren().getLast();
            var underlined = (javafx.scene.text.Text) fragments.lookup(".shortcut-key");
            assertThat(underlined.getText()).isEqualTo("b");
            assertThat(underlined.isUnderline()).isTrue();
            caption.setText("Wypukłość");
            assertThat(fragments.getChildren())
                    .extracting(fragment -> ((javafx.scene.text.Text) fragment).getText())
                    .containsExactly("Wypukłość (", "B", ")");
            assertThat(fragments.lookup(".shortcut-key")).isNull();
            caption.setText(item.getText());
            operations.requestFocus();
            javafx.event.Event.fireEvent(
                    operations, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.B, false, false, false, false));
            assertThat(node("#commit-emboss").isDisabled()).isTrue();
            var body = workbench.controller().build().bodies().getFirst();
            var top = body.planarFaces().stream()
                    .filter(face -> face.nz() > .99)
                    .findFirst()
                    .orElseThrow();
            int triangle = java.util.stream.IntStream.range(0, body.mesh().triangleCount())
                    .filter(index -> body.mesh().faceIndex(index) == top.faceIndex())
                    .findFirst()
                    .orElseThrow();
            var view = findBodyView(workbench.viewport(), "body-" + body.id());
            assertThat(view).isNotNull();
            view.fireEvent(new MouseEvent(
                    view,
                    view,
                    MouseEvent.MOUSE_CLICKED,
                    0,
                    0,
                    0,
                    0,
                    MouseButton.PRIMARY,
                    1,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    true,
                    new PickResult(view, Point3D.ZERO, 0, triangle, null)));
            return null;
        });
        ready();
        fx(() -> {
            assertThat(node("#commit-emboss").isDisabled()).isFalse();
            ((TextField) node("#emboss-depth")).setText("-2");
            assertThat(((ComboBox<?>) node("#emboss-effect"))
                            .getSelectionModel()
                            .getSelectedIndex())
                    .isEqualTo(1);
            ((Button) node("#commit-emboss")).fire();
            return null;
        });
        ready();
        var definition =
                dev.voxelbrew.engine.model.BodyEmboss.from(document().features().getLast());
        assertThat(definition.depth()).isEqualTo(-2);
        assertThat(fx(() -> workbench.controller().build().bodies().getFirst().volume()))
                .isCloseTo(6000 - 8 * Math.PI, within(1e-5));
    }

    @Test
    void extrusionJoinListsOnlyBodiesThatCanUnionWithItsCurrentOffset() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var lower = new Feature.Sketch("lower-profile", "lower", plane, new Feature.Rectangle(0, 0, 10, 10));
        var lowerBody = new Feature.Extrude("lower", new Feature.ProfileRef(lower.id(), lower.profileId()), 4);
        var upper = new Feature.Sketch(
                "upper-profile", "upper", new Feature.Plane("elevated", 12), new Feature.Rectangle(0, 0, 10, 10));
        var upperBody = new Feature.Extrude("upper", new Feature.ProfileRef(upper.id(), upper.profileId()), 4);
        var sketch = new Feature.Sketch("tool", "profile", plane, new Feature.Circle(5, 5, 4));
        var input = directory.resolve("join targets.vxb");
        DocumentWriter.save(
                new CadDocument("join-targets", List.of(lower, lowerBody, upper, upperBody, sketch), 5), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-4")).fire();
            ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(item -> "extrude".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            ((ComboBox<?>) node("#extrude-operation"))
                    .getSelectionModel()
                    .select(BodyExtrusion.Operation.JOIN.ordinal());
            return null;
        });
        awaitExtrusionTargets("lower");
        fx(() -> {
            ((ComboBox<?>) node("#extrude-start")).getSelectionModel().select(1);
            ((TextField) node("#extrude-start-offset")).setText("12");
            return null;
        });
        awaitExtrusionTargets("upper");
        fx(() -> {
            ((Button) node("#commit-extrusion")).fire();
            return null;
        });
        ready();
        assertThat(BodyExtrusion.from(document().features().getLast()).target())
                .isEqualTo(new Feature.BodyRef("upper", "body"));
    }

    @Test
    void extrusionExplainsWhenThereIsNoOtherParallelPlane() throws Exception {
        var profile = new Feature.Sketch("profile", "circle", Feature.Plane.origin("XY"), new Feature.Circle(0, 0, 4));
        var input = directory.resolve("sketch only.vxb");
        DocumentWriter.save(new CadDocument("extrusion-without-plane", List.of(profile), 1), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-0")).fire();
            ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(item -> "extrude".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            var start = (ComboBox<?>) node("#extrude-start");
            assertThat(start.getTooltip().getText()).contains("parallel");
            start.getSelectionModel().select(2);
            assertThat(start.getSelectionModel().getSelectedIndex()).isZero();
            return null;
        });
    }

    @Test
    void extrusionEndsAtAPlaneAndCanReturnToDistance() throws Exception {
        var plane = new ConstructionFeature(
                "datum",
                dev.voxelbrew.api.model.construction.ConstructionTools.Tool.ANGLED_PLANE,
                List.of(
                        ConstructionFeature.Input.originPlane(2),
                        new ConstructionFeature.Input(
                                ConstructionFeature.Selection.ORIGIN_AXIS,
                                "",
                                "",
                                0,
                                new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(0, 0, 0))),
                45,
                false);
        var sketch = new Feature.Sketch(
                "profile", "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 14, 10, 8));
        Path input = directory.resolve("extrusion start.vxb");
        DocumentWriter.save(new CadDocument("extrusion-start", List.of(plane, sketch), 2), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-1")).fire();
            ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(item -> "extrude".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            ((ComboBox<?>) node("#extrude-start")).getSelectionModel().select(1);
            ((TextField) node("#extrude-start-offset")).setText("1 cm");
            assertThat(((ComboBox<?>) node("#extrude-start")).getTooltip().getText())
                    .contains("parallel");
            ((ComboBox<?>) node("#extrude-end")).getSelectionModel().select(1);
            ((ComboBox<?>) node("#extrude-end-plane")).getSelectionModel().selectFirst();
            return null;
        });
        ready();
        fx(() -> {
            Screenshot.save(
                    workbench.getCenter(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "extrude-end-plane.png"));
            ((Button) node("#commit-extrusion")).fire();
            return null;
        });
        ready();
        assertThat(BodyExtrusion.from(document().features().getLast()).end())
                .isEqualTo(new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, "datum"));
        assertThat(fx(() -> workbench
                        .controller()
                        .build()
                        .bodies()
                        .getFirst()
                        .bounds()
                        .maxZ()))
                .isCloseTo(22, within(1e-6));
        fx(() -> {
            ((ComboBox<?>) node("#extrude-end")).getSelectionModel().select(0);
            ((Button) node("#apply-extrude-start")).fire();
            return null;
        });
        ready();
        assertThat(BodyExtrusion.from(document().features().getLast()).end()).isNull();
    }

    @Test
    void extrusionStartsFromOffsetAndCanBeEditedToUseAReferencePlane() throws Exception {
        var plane = new ConstructionFeature(
                "datum",
                dev.voxelbrew.api.model.construction.ConstructionTools.Tool.OFFSET_PLANE,
                List.of(ConstructionFeature.Input.originPlane(2)),
                24,
                false);
        var sketch = new Feature.Sketch(
                "profile", "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 10, 8));
        Path input = directory.resolve("extrusion start.vxb");
        DocumentWriter.save(new CadDocument("extrusion-start", List.of(plane, sketch), 2), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-1")).fire();
            ((MenuButton) node("#operations-menu"))
                    .getItems().stream()
                            .filter(item -> "extrude".equals(item.getId()))
                            .findFirst()
                            .orElseThrow()
                            .fire();
            ((ComboBox<?>) node("#extrude-start")).getSelectionModel().select(1);
            ((TextField) node("#extrude-start-offset")).setText("1 cm");
            return null;
        });
        ready();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "extrude-start-offset.png"));
            return null;
        });
        fx(() -> {
            var commit = (Button) node("#commit-extrusion");
            assertThat(commit.isDisabled()).isFalse();
            commit.fire();
            return null;
        });
        ready();
        assertThat(BodyExtrusion.from(document().features().getLast()).start())
                .isEqualTo(new ExtrusionStart.Offset(10));

        fx(() -> {
            ((ComboBox<?>) node("#extrude-start")).getSelectionModel().select(2);
            ((Button) node("#apply-extrude-start")).fire();
            return null;
        });
        ready();
        var saved = document();
        assertThat(BodyExtrusion.from(saved.features().getLast()).start())
                .isEqualTo(new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, "datum"));
        assertThat(saved.parameters().bindings()).isEmpty();
        assertThat(fx(() -> workbench
                        .controller()
                        .build()
                        .bodies()
                        .getFirst()
                        .bounds()
                        .minZ()))
                .isCloseTo(24, within(1e-6));
    }

    @Test
    void twoParallelLinesDimensionUsesInlineFormulaParametersAndPersists() throws Exception {
        ready();
        click("parameters");
        parameter("plateWidth", "80");
        click("parameters-apply");
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        sketchClick(0, 20, false);
        sketchClick(60, 20, true);
        key(KeyCode.D);
        var field = fx(() -> node("#sketch-inline-dimension"));
        assertThat(field).isInstanceOf(FormulaField.class);
        assertThat(((FormulaField) field).expressionType()).isEqualTo(FormulaField.ExpressionType.NUMBER);
        assertThat(fx(() -> field.lookup(".formula-mark") != null)).isTrue();
        assertThat(fx(() -> field.getBoundsInLocal().getWidth() >= 200))
                .as("Inline input must display the expression, not just the fx mark")
                .isTrue();
        fx(() -> {
            field.lookup(".formula-help").setId("inline-dimension-help");
            return null;
        });
        for (String expression : List.of("=$missing", "=$plateWidth")) {
            text("sketch-inline-dimension", expression);
            click("inline-dimension-help");
            fx(() -> {
                assertThat(stage.getScene().lookup("#sketch-inline-dimension")).isSameAs(field);
                var help = Window.getWindows().stream()
                        .filter(ContextMenu.class::isInstance)
                        .map(ContextMenu.class::cast)
                        .filter(menu -> menu.getOwnerNode() == field)
                        .findFirst();
                assertThat(help)
                        .as("Clicking ? opens help without submitting the dimension")
                        .isPresent();
                assertThat(((Label) node("#sketch-error")).getText()).isBlank();
                help.orElseThrow().hide();
                return null;
            });
        }
        text("sketch-inline-dimension", "=missingParameter");
        key(KeyCode.ENTER);
        assertThat(fx(() -> node("#sketch-inline-dimension")))
                .as("Invalid input stays open for repair")
                .isNotNull();
        assertThat(fx(() -> ((Label) node("#sketch-error")).getText().isBlank()))
                .isFalse();
        focus(stage);
        text("sketch-inline-dimension", "=$");
        assertThat(completionNames())
                .startsWith("plateWidth")
                .containsSubsequence("vb.project.version", "vb.slicer.layer_height", "vb.slicer.nozzle_diameter");
        completionScreenshot("inline-dimension-parameter-order.png");
        text("sketch-inline-dimension", "=$plateW");
        key(KeyCode.TAB);
        assertThat(fx(() -> ((TextField) field).getText())).isEqualTo("=$plateWidth");
        fx(() -> {
            assertThat(((FormulaField) field).value()).isEqualTo(80);
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "inline-dimension-formula.png"));
            return null;
        });
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(fx(() -> stage.getScene().lookup("#sketch-inline-dimension")))
                .isNull();
        var geometry = sketchGeometry();
        var distance = geometry.constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.DISTANCE)
                .findFirst()
                .orElseThrow();
        assertThat(distance.values().getFirst()).isCloseTo(80, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .result()
                        .solved()))
                .isTrue();
        dev.voxelbrew.engine.sketch.SketchConstraints.requireSatisfied(geometry);
        assertThat(fx(() -> ((Label) node("#sketch-error")).getText())).isEqualTo("");
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().constraints().stream().anyMatch(c -> c.id().equals(distance.id())))
                .isFalse();
        click("sketch-redo");
        sketchReady();
        key(KeyCode.ESCAPE);
        click("constraint-finish");
        ready();
        var feature = (Feature.Sketch) document().features().getFirst();
        assertThat(document()
                        .parameters()
                        .binding(new ParameterSet.Target(feature.id(), "constraint:" + distance.id())))
                .isEqualTo("=$plateWidth");
        Path saved = directory.resolve("line-distance-formula.vxb");
        save(saved);
        open(saved);
        assertThat(document()
                        .parameters()
                        .binding(new ParameterSet.Target(feature.id(), "constraint:" + distance.id())))
                .isEqualTo("=$plateWidth");
    }

    @Test
    void secondPointImmediatelyOpensVerticalDimensionAndRejectsThirdReference() throws Exception {
        ready();
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(0, 0, false);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-inline-dimension")))
                .isNull();
        sketchClick(0, 40, false);
        assertThat(fx(() -> ((FormulaField) node("#sketch-inline-dimension")).value()))
                .isCloseTo(40, org.assertj.core.data.Offset.offset(1e-6));
        String pair = fx(() -> ((Label) node("#sketch-selection")).getText());
        sketchClick(60, 0, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo(pair);
        text("sketch-inline-dimension", "50");
        key(KeyCode.ENTER);
        sketchReady();
        var dimension = sketchGeometry().constraints().stream()
                .filter(c -> c.type() == SketchGeometry.Type.DISTANCE_Y)
                .findFirst()
                .orElseThrow();
        assertThat(dimension.refs().size()).isEqualTo(2);
        assertThat(dimension.values().getFirst()).isCloseTo(50, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .result()
                        .solved()))
                .isTrue();
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
    }

    @Test
    void designerOrbitsAroundBodyAndBackgroundPresses() throws Exception {
        ready();
        var mesh = new dev.voxelbrew.api.model.mesh.MeshData(
                new double[] {100, 60, 0, 130, 60, 0, 130, 80, 0, 100, 80, 0},
                new int[] {0, 1, 2, 0, 2, 3},
                new int[] {1, 1});
        var body = new DocumentController.Body("plate", new Feature.BodyRef("plate", "body"), mesh, 0);
        var view = workbench.viewport();
        var witness = new Point3D(126, 76, 0);
        var selectedBody = new AtomicReference<String>();
        fx(() -> {
            view.showBodies(List.of(body));
            view.onSelection((id, face) -> selectedBody.set(id));
            return null;
        });
        for (var pivot : List.of(new Point3D(107, 67, 0), new Point3D(95, 70, 0))) {
            var start = fx(() -> {
                view.standardView("Top");
                view.fit(Map.of("plate", mesh));
                return view.modelToScreen(pivot);
            });
            var before = fx(() -> view.modelToScreen(witness));
            primaryDrag(start, 65, -38);
            assertThat(fx(() -> view.modelToScreen(pivot).distance(start)))
                    .as("The point under the pointer stays fixed for a press at %s", pivot)
                    .isLessThan(2);
            assertThat(fx(() -> view.modelToScreen(witness).distance(before)))
                    .as("The view rotated around the press")
                    .isGreaterThan(5);
            assertThat(selectedBody.get()).as("A drag does not select the body").isNull();
        }
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "designer-orbit.png"));
            view.standardView("Top");
            view.fit(Map.of("plate", mesh));
            return null;
        });
        modelClick(107, 67, 0);
        assertThat(selectedBody.get())
                .as("A plain click still selects the body")
                .isEqualTo("plate");
        assertThat(fx(() -> view.orientationProperty().get())).isEqualTo(ViewOrientation.named("Top"));
    }

    @Test
    void shadedDesignerDrawsFaceBoundariesWithoutTriangulationLines() throws Exception {
        var mesh = new dev.voxelbrew.api.model.mesh.MeshData(
                new double[] {0, 0, 0, 30, 0, 0, 30, 20, 0, 0, 20, 0}, new int[] {0, 1, 2, 0, 2, 3}, new int[] {1, 1});
        var plate = new DocumentController.Body("plate", new Feature.BodyRef("plate", "body"), mesh, 0);
        fx(() -> {
            var view = workbench.viewport();
            view.setRendering(Rendering.Style.SHADED);
            view.showBodies(List.of(plate));
            view.fit(Map.of("plate", mesh));
            return null;
        });
        fx(() -> {
            var outline = findBodyView(workbench.viewport(), "outline-plate");
            assertThat(outline.getParent().isVisible()).isTrue();
            var ribbons = (javafx.scene.shape.TriangleMesh) outline.getMesh();
            assertThat(ribbons.getFaces().size() / ribbons.getFaceElementSize()).isEqualTo(8);
            var surface = findBodyView(workbench.viewport(), "body-plate");
            var second = new DocumentController.Body("second", new Feature.BodyRef("second", "body"), mesh, 0);
            workbench.viewport().showBodies(List.of(second, plate));
            assertThat(findBodyView(workbench.viewport(), "body-plate")).isSameAs(surface);
            assertThat(findBodyView(workbench.viewport(), "outline-plate")).isSameAs(outline);
            return null;
        });
    }

    @Test
    void designerUsesGlobalLightingInEveryRenderingStyle() throws Exception {
        fx(() -> {
            for (var style : Rendering.Style.values()) {
                workbench.viewport().setRendering(style);
                var root = ((SubScene) node("#viewport-scene")).getRoot();
                assertThat(root.getChildrenUnmodifiable().stream().filter(LightBase.class::isInstance))
                        .singleElement()
                        .isInstanceOfSatisfying(AmbientLight.class, light -> {
                            assertThat(light.isLightOn()).isTrue();
                            assertThat(light.getColor()).isEqualTo(javafx.scene.paint.Color.WHITE);
                            assertThat(light.getScope()).isEmpty();
                        });
            }
            return null;
        });
    }

    @Test
    void technicalDrawingRenderingHidesRearEdgesKeepsPickingAndRemembersStyle() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch(
                "plate", "profile", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 60, 40)));
        session.add(new Feature.Extrude("thickness", new Feature.ProfileRef("plate", "profile"), 8));
        session.add(new Feature.Sketch("hole", "profile", Feature.Plane.origin("XY"), new Feature.Circle(10, 10, 4)));
        session.add(new Feature.ThroughCut(
                "cut", new Feature.ProfileRef("hole", "profile"), new Feature.BodyRef("thickness", "body")));
        // A separate body completely behind the plate tests occlusion across bodies.
        session.add(new Feature.Sketch(
                "hidden", "profile", new Feature.Plane("offset", -5), new Feature.Rectangle(20, 10, 10, 10)));
        session.add(new Feature.Extrude("hidden-solid", new Feature.ProfileRef("hidden", "profile"), 2));
        session.setBodyStyle("thickness.body", new BodyStyle("PETG", "#FF0000"));
        session.add(new Feature.Sketch("boss", "profile", new Feature.Plane("top", 8), new Feature.Circle(42, 22, 12)));
        session.add(new Feature.Extrude("boss-solid", new Feature.ProfileRef("boss", "profile"), 10));
        Path file = directory.resolve("technical rendering.vxb");
        DocumentWriter.save(session.document(), file, false);
        open(file);
        var snapshot = fx(() -> workbench.controller().snapshot());
        var bytes = Files.readAllBytes(file);
        assertThat(fx(() -> command(workbench, "rendering-dimensions").isDisable()))
                .isTrue();
        renderStyle("technical");
        standardView(1);
        click("history-3");
        Thread.sleep(250);
        fx(() -> {
            var view = workbench.viewport();
            assertThat(view.rendering()).isEqualTo(Rendering.Style.TECHNICAL);
            assertThat(workbench.viewport().lookup("#drawing-dimensions").isVisible())
                    .isFalse();
            var scene = (SubScene) node("#viewport-scene");
            assertThat(scene.getFill()).isEqualTo(javafx.scene.paint.Color.WHITE);
            var image = scene.snapshot(null, null);
            for (var point : List.of(new Point3D(30, 20, 8), new Point3D(20, 15, -3), new Point3D(25, 10, -3))) {
                var screen = view.modelToScreen(point);
                var pixel = scene.screenToLocal(screen);
                var color = image.getPixelReader().getColor((int) pixel.getX(), (int) pixel.getY());
                assertThat(color.getBrightness() > .97)
                        .as("White face conceals internal triangles, grid and rear-body edges: " + color)
                        .isTrue();
            }
            var start = scene.screenToLocal(view.modelToScreen(new Point3D(0, 0, 8)));
            var end = scene.screenToLocal(view.modelToScreen(new Point3D(60, 0, 8)));
            for (int step = 1; step < 20; step++) {
                var pixel = start.add(end.subtract(start).multiply(step / 20.0));
                boolean ink = false;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        ink |= image.getPixelReader()
                                        .getColor((int) pixel.getX() + dx, (int) pixel.getY() + dy)
                                        .getBrightness()
                                < .6;
                    }
                }
                assertThat(ink)
                        .as("Visible outline is continuous at sample " + step)
                        .isTrue();
            }
            var outline = findBodyView(view, "outline-thickness.body");
            assertThat(outline).isNotNull();
            assertThat(((javafx.scene.shape.TriangleMesh) outline.getMesh())
                                    .getFaces()
                                    .size()
                            > 0)
                    .isTrue();
            return null;
        });
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        click("menu-view");
        click("menu-rendering");
        click("rendering-dimensions");
        modelClick(35, 25, 8);
        assertThat(fx(() -> node("#body-material-name")))
                .as("Visible solid remains pickable with dimensions enabled")
                .isNotNull();
        assertThat(fx(this::drawingDimensionLabels)).containsExactlyInAnyOrder("60 mm", "40 mm");
        standardView(0);
        fx(() -> {
            var bounds = Screen.getPrimary().getVisualBounds();
            stage.setWidth(Math.min(1400, bounds.getWidth() - 60));
            stage.setHeight(Math.min(900, bounds.getHeight() - 80));
            stage.centerOnScreen();
            return null;
        });
        Thread.sleep(250);
        assertThat(fx(this::drawingDimensionLabels)).containsExactlyInAnyOrder("60 mm", "40 mm", "8 mm");
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "technical-drawing-" + (palette == 1 ? "light" : "dark") + ".png"));
                return null;
            });
        }
        click("history-3");
        assertThat(fx(this::drawingDimensionLabels)).containsExactlyInAnyOrder("60 mm", "40 mm", "23 mm");
        // The normal creation path remains available while this style is active.
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("constraint-cancel");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
        renderStyle("shaded");
        assertThat(fx(() -> workbench.viewport().rendering())).isEqualTo(Rendering.Style.SHADED);
        assertThat(fx(() -> workbench.viewport().lookup("#drawing-dimensions").isVisible()))
                .isFalse();
        assertThat(fx(() -> ((javafx.scene.paint.PhongMaterial)
                                findBodyView(workbench.viewport(), "body-thickness.body")
                                        .getMaterial())
                        .getDiffuseColor()))
                .isEqualTo(javafx.scene.paint.Color.RED);
        renderStyle("technical");
        assertThat(fx(() -> workbench.viewport().lookup("#drawing-dimensions").isVisible()))
                .isTrue();
        assertThat(configuration.readUserConfig("rendering.style").orElse("")).isEqualTo("TECHNICAL");
        assertThat(configuration.readUserConfig("rendering.dimensions").orElse(""))
                .isEqualTo("true");
        assertThat(configuration.readUserConfig("external.setting").orElse("")).isEqualTo("preserve me");
        fx(() -> {
            workbench.close();
            return null;
        });
        workbench.whenClosed().toCompletableFuture().get(20, TimeUnit.SECONDS);
        fx(() -> {
            workbench = Workbench.create(
                    stage,
                    directory.resolve("plugins with spaces"),
                    new dev.voxelbrew.util.di.ApplicationModule(
                            configuration, updates::service, startupTranslations(configuration, CONFIG_FILE_NAME)),
                    new dev.voxelbrew.gui.FileIoModule());
            stage.setScene(workbench.createScene(964, 648));
            stage.toFront();
            stage.requestFocus();
            return null;
        });
        Thread.sleep(400);
        open(file);
        assertThat(fx(() -> workbench.viewport().rendering())).isEqualTo(Rendering.Style.TECHNICAL);
        assertThat(fx(() -> workbench.viewport().lookup("#drawing-dimensions").isVisible()))
                .isTrue();
        click("menu-view");
        click("menu-rendering");
        click("rendering-dimensions");
        assertThat(fx(() -> workbench.viewport().lookup("#drawing-dimensions").isVisible()))
                .isFalse();
        assertThat(configuration.readUserConfig("rendering.dimensions").orElse(""))
                .isEqualTo("false");
        assertThat(Files.readAllBytes(file)).containsExactly(bytes);
    }

    private List<String> drawingDimensionLabels() {
        var overlay = (Pane) workbench.viewport().lookup("#drawing-dimensions");
        assertThat(overlay.isVisible()).isTrue();
        return overlay.getChildren().stream()
                .map(Group.class::cast)
                .map(group -> ((javafx.scene.text.Text) group.getChildren().getLast()).getText())
                .toList();
    }

    private TranslationService startupTranslations(UserConfigServiceImpl config, String fileName) {
        String previousHome =
                System.setProperty("voxelbrew.home", config.homeFolder().toString());
        String previousConfig = System.setProperty("voxelbrew.config", fileName);
        try {
            return new TranslationServiceImpl();
        } finally {
            if (previousHome == null) System.clearProperty("voxelbrew.home");
            else System.setProperty("voxelbrew.home", previousHome);
            if (previousConfig == null) System.clearProperty("voxelbrew.config");
            else System.setProperty("voxelbrew.config", previousConfig);
        }
    }

    private void renderStyle(String style) throws Exception {
        click("menu-view");
        click("menu-rendering");
        click("rendering-" + style);
        Thread.sleep(200);
        assertThat(fx(() -> ((RadioMenuItem) command(workbench, "rendering-" + style)).isSelected()))
                .isTrue();
    }

    @Test
    void projectBodyShortcutCreatesFixedReferencesOnAnOriginPlane() throws Exception {
        openPrepared("plate-5mm.vxb");
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();

        key(KeyCode.P);
        sketchClick(30, 0, false);
        sketchReady();
        var projected = sketchGeometry();
        assertThat(projected.entities()).hasSize(4).allMatch(SketchGeometry.Entity::construction);
        assertThat(projected.boundary()).isEmpty();
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entities()).isEmpty();
        click("sketch-redo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(projected);
        sketchDrag(30, 0, 30, 5, false);
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(projected);

        click("sketch-tool-line");
        sketchClick(15, 12, false);
        sketchClick(45, 12, false);
        sketchReady();
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(30, 0, false);
        sketchClick(30, 12, false);
        text("sketch-inline-dimension", "18");
        key(KeyCode.ENTER);
        sketchReady();
        var constrained = sketchGeometry();
        assertThat(constrained.entities()).containsAll(projected.entities());
        var line = constrained.entities().getLast();
        assertThat(line.at(.5).y()).isCloseTo(18, within(.001));
        assertThat(constrained.boundary()).containsExactly(line.id());
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-projection.png"));
            return null;
        });

        click("constraint-finish");
        ready();
        Path file = directory.resolve("projected body.vxb");
        save(file);
        open(file);
        click("history-2");
        click("edit-sketch-constraints");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(constrained);
        click("constraint-cancel");
    }

    @Test
    void projectsAnotherSketchBeforeAnyBodyExists() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() -> node("#sketch-project").isDisabled())).isTrue();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(10, 10);
        sketchNumericPoint(50, 40);
        click("constraint-finish");
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(60, 10);
        sketchNumericPoint(100, 40);
        click("constraint-finish");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies())).isEmpty();

        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        fx(() -> {
            var project = (Button) node("#sketch-project");
            var caption = (javafx.scene.layout.HBox) project.getGraphic();
            assertThat(project.getText()).isEqualTo("Project Geometry");
            assertThat(caption.getChildren())
                    .extracting(part -> ((javafx.scene.text.Text) part).getText())
                    .containsExactly("", "P", "roject Geometry");
            var key = (javafx.scene.text.Text) caption.getChildren().get(1);
            assertThat(key.isUnderline()).isTrue();
            project.setText("Rzutuj geometrię");
            assertThat(caption.getChildren())
                    .extracting(part -> ((javafx.scene.text.Text) part).getText())
                    .containsExactly("Rzutuj geometrię (", "P", ")");
            project.setText("Project Geometry");

            var dimension = (Button) node("#sketch-dimension");
            var dimensionCaption = (javafx.scene.layout.HBox) dimension.getGraphic();
            assertThat(dimension.getText()).isEqualTo("Dimension");
            assertThat(dimensionCaption.getChildren())
                    .extracting(part -> ((javafx.scene.text.Text) part).getText())
                    .containsExactly("", "D", "imension");
            assertThat(((javafx.scene.text.Text) dimensionCaption.getChildren().get(1)).isUnderline())
                    .isTrue();
            dimension.setText("Wymiar");
            assertThat(dimensionCaption.getChildren())
                    .extracting(part -> ((javafx.scene.text.Text) part).getText())
                    .containsExactly("Wymiar (", "D", ")");
            dimension.setText("Dimension");
            return null;
        });
        key(KeyCode.P);
        key(KeyCode.ESCAPE);
        assertThat(sketchGeometry().entities()).isEmpty();
        click("sketch-project");
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            robot.mouseMove(editor.modelToScreen(new SketchGeometry.Vec(100, 25)));
            return null;
        });
        Thread.sleep(150);
        assertThat(fx(() -> ((Label) node("#sketch-projection-hover")).getText()))
                .startsWith("2.");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "projection-picker.png"));
            return null;
        });
        sketchClick(100, 25, false);
        sketchReady();
        var projected = sketchGeometry();
        assertThat(projected.entities()).hasSize(4).allMatch(SketchGeometry.Entity::construction);
        assertThat(projected.boundary()).isEmpty();
        assertThat(projected.entities()).allMatch(entity -> entity.at(0).x() >= 60 - 1e-6);
        sketchDrag(80, 10, 80, 17, false);
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(projected);
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-projection.png"));
            return null;
        });
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(35, 25);
        sketchNumericPoint(42, 25);
        click("constraint-finish");
        ready();
        var features = document().features();
        assertThat(features).hasSize(3);
        fx(() -> {
            var viewportRoot = ((SubScene) node("#viewport-scene")).getRoot();
            var overlay =
                    viewportRoot.lookup("#sketch-overlay-" + features.getLast().id());
            assertThat(overlay).isNotNull();
            assertThat(overlay.lookupAll(".sketch-curves")).hasSize(1);
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "designer-sketch-with-projections.png"));
            return null;
        });
    }

    @Test
    void cutsTwoSelectedBodiesInOneHistoryStep() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var plane = Feature.Plane.origin("XY");
        for (int i = 0; i < 3; i++) {
            String id = "plate" + i;
            session.add(new Feature.Sketch(id, "profile", plane, new Feature.Rectangle((i - 1) * 10, 0, 10, 10)));
            session.add(new Feature.Extrude("solid" + i, new Feature.ProfileRef(id, "profile"), 5));
        }
        session.add(new Feature.Sketch("hole", "circle", plane, new Feature.Circle(0, 5, 4)));
        var path = directory.resolve("cut-targets.vxb");
        DocumentWriter.save(session.document(), path, false);
        open(path);
        for (boolean through : List.of(true, false)) {
            click("history-6");
            click(through ? "cut" : "extrude");
            if (!through) {
                choice("extrude-operation", BodyExtrusion.Operation.CUT.ordinal());
                text("extrude-distance", "2");
                awaitExtrusionTargets("solid0", "solid1");
            }
            click("add-cut-target");
            if (!through) {
                var options = fx(() -> ((ComboBox<?>) node("#cut-target-2"))
                        .getItems().stream().map(Feature.BodyRef.class::cast).toList());
                assertThat(options).containsExactly(new Feature.BodyRef("solid1", "body"));
            }
            if (through) {
                fx(() -> {
                    Screenshot.save(
                            stage.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "multi-body-cut.png"));
                    return null;
                });
            }
            ready();
            click(through ? "cut-confirm" : "commit-extrusion");
            ready();
            var saved = document();
            assertThat(saved.features()).hasSize(8);
            DocumentWriter.save(saved, path, true);
            try (var evaluation = new ModelSession(DocumentReader.load(path)).evaluate()) {
                var bodies = evaluation.requireCompleteDocument();
                assertThat(bodies).hasSize(3);
                for (int i = 0; i < 2; i++) {
                    assertThat(bodies.get(i).solid().volume())
                            .isCloseTo(500 - 2 * Math.PI * (through ? 5 : 2), within(.001));
                    assertThat(bodies.get(i).output())
                            .isEqualTo(new Feature.BodyRef(
                                    saved.features().getLast().id(), CutTargets.output(i)));
                }
                assertThat(bodies.get(2).solid().volume()).isCloseTo(500, within(.001));
            }
            click("history-7");
            if (through) click("edit-cut-profile");
            else click("operation-references");
            click("remove-cut-target");
            click(through ? "apply-cut-profile" : "repair");
            ready();
            assertThat(fx(() -> workbench.controller().build().bodies().get(1).volume()))
                    .isCloseTo(500, within(.001));
            click("undo");
            ready();
            assertThat(document().features()).isEqualTo(saved.features());
            click("undo");
            ready();
        }
    }

    @Test
    void compactHistorySupportsPickingDraggingPlaybackAndIndependentUndo() throws Exception {
        openPrepared("rectangle-0.vxb");
        click("extrude");
        text("extrude-distance", "8");
        click("commit-extrusion");
        ready();
        circle();
        click("cut");
        click("cut-confirm");
        ready();
        var complete = document();
        assertThat(complete.cursor()).isEqualTo(4);
        click("history-1");
        assertThat(document())
                .as("Selecting an icon must not roll back the model")
                .isEqualTo(complete);
        assertThat(fx(() -> node("#history-1").getStyleClass().contains("history-selected")))
                .isTrue();
        assertThat(fx(() -> ((Button) node("#history-1")).getContentDisplay())).isEqualTo(ContentDisplay.GRAPHIC_ONLY);
        assertThat(fx(() -> ((Button) node("#history-1")).getTooltip().getText().contains("2 ·")))
                .isTrue();
        assertThat(fx(() -> node("#feature-timeline").getBoundsInParent().getHeight()) < 80)
                .isTrue();
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "timeline-" + (palette == 1 ? "light" : "dark") + ".png"));
                return null;
            });
        }
        click("timeline-first");
        ready();
        assertThat(document().cursor()).isEqualTo(0);
        assertThat(fx(() -> node("#constrained-sketch").isDisabled())).isFalse();
        assertThat(fx(() -> node("#history-0").getStyleClass().contains("history-future")))
                .isTrue();
        click("timeline-next");
        ready();
        assertThat(document().cursor()).isEqualTo(1);
        click("timeline-last");
        ready();
        click("timeline-previous");
        ready();
        assertThat(document().cursor()).isEqualTo(3);
        assertThat(volume()).isCloseTo(19200, org.assertj.core.data.Offset.offset(.01));
        var start = fx(() -> {
            var bounds = node("#history-cursor")
                    .localToScreen(node("#history-cursor").getBoundsInLocal());
            return new Point2D(bounds.getCenterX(), bounds.getCenterY());
        });
        fx(() -> {
            robot.mouseMove(start);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        try {
            for (int step = 1; step <= 8; step++) {
                double x = start.getX() - 76.0 * step / 8;
                fx(() -> {
                    robot.mouseMove(x, start.getY());
                    return null;
                });
                Thread.sleep(50);
            }
        } finally {
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
        }
        ready();
        assertThat(document().cursor())
                .as("Dragging the marker snaps between feature icons")
                .isEqualTo(1);
        key(KeyCode.END);
        ready();
        assertThat(document()).isEqualTo(complete);
        click("undo");
        ready();
        assertThat(document().features().size())
                .as("Rollback must not create undo entries")
                .isEqualTo(3);
        click("redo");
        ready();
        assertThat(document()).isEqualTo(complete);
        click("timeline-play");
        click("timeline-play");
        int paused = document().cursor();
        Thread.sleep(1400);
        assertThat(document().cursor())
                .as("Pause cancels the pending playback tick")
                .isEqualTo(paused);
        click("history-cursor");
        key(KeyCode.HOME);
        ready();
        key(KeyCode.RIGHT);
        key(KeyCode.RIGHT);
        key(KeyCode.RIGHT);
        ready();
        assertThat(document().cursor())
                .as("Arrow navigation keeps focus on the marker")
                .isEqualTo(3);
        key(KeyCode.LEFT);
        ready();
        assertThat(document().cursor()).isEqualTo(2);
        key(KeyCode.HOME);
        ready();
        click("timeline-play");
        var visited = new HashSet<Integer>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            visited.add(document().cursor());
            if (document().cursor() == 4
                    && fx(() -> !node("#timeline-play")
                            .getPseudoClassStates()
                            .contains(javafx.css.PseudoClass.getPseudoClass("playing")))) {
                break;
            }
            Thread.sleep(40);
        }
        ready();
        assertThat(visited).isEqualTo(Set.of(0, 1, 2, 3, 4));
        assertThat(document()).isEqualTo(complete);
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(.01));
    }

    @Test
    void historyScrollsLongDesignsAndStopsAtFailedOperations() throws Exception {
        ready();
        click("menu-fit");
        var session = new ModelSession(CadDocument.empty());
        for (int i = 0; i < 26; i++) {
            session.add(new Feature.Sketch(
                    "s" + i, "p" + i, Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 20, 10)));
        }
        session.add(new Feature.Extrude("broken", new Feature.ProfileRef("missing", "missing"), 5));
        Path file = directory.resolve("long history.vxb");
        DocumentWriter.save(session.document(), file, false);
        open(file);
        assertThat(fx(() -> node("#timeline-play").isDisabled())).isTrue();
        assertThat(fx(() -> node("#history-26").getStyleClass().contains("history-error")))
                .isTrue();
        click("timeline-previous");
        ready();
        assertThat(document().cursor()).isEqualTo(26);
        assertThat(fx(() -> node("#timeline-play").isDisabled())).isFalse();
        assertThat(fx(() -> ((ScrollPane) node("#timeline-scroll")).getHvalue()) > .9)
                .isTrue();
        click("history-25");
        assertThat(fx(() -> node("#history-25").getStyleClass().contains("history-selected")))
                .isTrue();
        click("timeline-play");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (document().cursor() < 27 && System.nanoTime() < deadline) Thread.sleep(40);
        ready();
        assertThat(document().cursor()).isEqualTo(27);
        assertThat(fx(() -> node("#timeline-play")
                        .getPseudoClassStates()
                        .contains(javafx.css.PseudoClass.getPseudoClass("playing"))))
                .isFalse();
        assertThat(fx(() -> node("#timeline-play").isDisabled())).isTrue();
        click("timeline-first");
        ready();
        assertThat(fx(() -> ((ScrollPane) node("#timeline-scroll")).getHvalue()))
                .isCloseTo(0, org.assertj.core.data.Offset.offset(.01));
        click("history-0");
        assertThat(document().cursor()).isEqualTo(0);
        click("timeline-play");
        click("new");
        click("unsaved-discard");
        ready();
        assertThat(document().features().isEmpty()).isTrue();
        Thread.sleep(900);
        assertThat(document().cursor())
                .as("Changing documents cancels history playback")
                .isEqualTo(0);
    }

    @Test
    void sketchPlanePickerRejectsCurvedFacesAndObsoleteDocumentRevisions() throws Exception {
        ready();
        click("menu-fit");
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("round", "profile", Feature.Plane.origin("XY"), new Feature.Circle(40, 30, 20)));
        session.add(new Feature.Extrude("cylinder", new Feature.ProfileRef("round", "profile"), 15));
        var file = directory.resolve("curved support.vxb");
        DocumentWriter.save(session.document(), file, false);
        open(file);
        var before = fx(() -> workbench.controller().snapshot());
        click("constrained-sketch");
        standardView(2);
        modelClick(40, 20, 8);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-editor"))).isNull();
        assertThat(fx(() -> node("#sketch-plane-hint"))).isNotNull();
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(before);
        // An asynchronous external change must invalidate all picks, including origin targets.
        fx(() -> {
            workbench.controller().edit("cylinder", "distance", 20);
            return null;
        });
        ready();
        assertThat(fx(() -> workbench.lookup("#sketch-plane-hint"))).isNull();
        assertThat(fx(() -> ((SubScene) node("#viewport-scene")).getRoot().lookup("#sketch-plane-xy")))
                .isNull();
        assertThat(document().features().size()).isEqualTo(2);
        assertThat(((Feature.Extrude) document().features().getLast()).distance())
                .isEqualTo(20);
    }

    @Test
    void sketchPlanePickerUsesConstructionPlaneClickedInViewport() throws Exception {
        var plane = new ConstructionFeature(
                "datum",
                dev.voxelbrew.api.model.construction.ConstructionTools.Tool.OFFSET_PLANE,
                List.of(ConstructionFeature.Input.originPlane(2)),
                12,
                false);
        var input = directory.resolve("sketch-plane.vxb");
        DocumentWriter.save(new CadDocument("sketch-plane", List.of(plane), 1), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        click("constrained-sketch");
        standardView(1);
        // The negative quadrant is clear of the origin plane targets.
        modelClick(-12, -8, 12);
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(20, 10);
        click("constraint-finish");
        ready();
        var sketch = (Feature.Sketch) document().features().getLast();
        assertThat(sketch.plane().constructionSupport()).isEqualTo(plane.id());
        assertThat(sketch.plane().frame().apply(0, 0, 0)).containsExactly(0, 0, 12);
    }

    @Test
    void sketchPlanePickerCreatesAllOriginOrientationsAndCancelsWithoutHistory() throws Exception {
        ready();
        var empty = fx(() -> workbench.controller().snapshot());
        click("constrained-sketch");
        assertThat(fx(() -> node("#sketch-plane-hint"))).isNotNull();
        assertThat(fx(() -> stage.getScene().lookup("#sketch-editor"))).isNull();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-origin-planes.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(empty);
        int index = 0;
        for (String name : List.of("XY", "XZ", "YZ")) {
            click("constrained-sketch");
            // View perpendicular to the actual 3D pick target, then use a native mouse click.
            standardView(++index);
            var pick = Feature.Plane.origin(name).frame().apply(12, 12, 0);
            modelClick(pick[0], pick[1], pick[2]);
            sketchReady();
            sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
            sketchNumericPoint(0, 0);
            sketchNumericPoint(20, 10);
            click("constraint-finish");
            ready();
            assertThat(((Feature.Sketch) document().features().getFirst()).plane())
                    .isEqualTo(Feature.Plane.origin(name));
            click("extrude");
            text("extrude-distance", "-5");
            click("commit-extrusion");
            ready();
            assertThat(volume()).isCloseTo(1000, org.assertj.core.data.Offset.offset(.01));
            assertThat(document().features().size()).isEqualTo(2);
            var p = Feature.Plane.origin(name).frame().apply(10, 5, -2);
            try (var result = new ModelSession(document()).evaluate()) {
                assertThat(result.bodies().getFirst().solid().contains(p[0], p[1], p[2]))
                        .isTrue();
            }
            click("undo");
            ready();
            click("undo");
            ready();
            assertThat(document().features().isEmpty()).isTrue();
        }
    }

    @Test
    void faceProjectionDrivesANewLineWithoutMovingTheBodyEdge() throws Exception {
        openPrepared("plate-5mm.vxb");
        click("constrained-sketch");
        standardView(1);
        modelClick(40, 30, 5);
        sketchReady();
        click("sketch-tool-line");
        sketchClick(15, 12, false);
        sketchClick(45, 12, false);
        sketchReady();
        click("sketch-tool-select");
        key(KeyCode.D);
        sketchClick(30, 0, false);
        sketchClick(30, 12, false);
        text("sketch-inline-dimension", "18");
        key(KeyCode.ENTER);
        sketchReady();
        var geometry = sketchGeometry();
        assertThat(geometry.entities()).hasSize(2);
        var reference = geometry.entities().stream()
                .filter(SketchGeometry.Entity::construction)
                .findFirst()
                .orElseThrow();
        assertThat(reference.at(.5).y()).isCloseTo(0, within(.001));
        var line = geometry.entities().stream()
                .filter(e -> !e.construction())
                .findFirst()
                .orElseThrow();
        assertThat(line.at(.5).y()).isCloseTo(18, within(.001));
        assertThat(geometry.boundary()).containsExactly(line.id());
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "face-projection-dimension.png"));
            return null;
        });
        click("sketch-tool-select");
        sketchClick(20, 0, false);
        key(KeyCode.X);
        key(KeyCode.DELETE);
        sketchReady();
        assertThat(sketchGeometry().entity(reference.id())).isEqualTo(reference);
        click("constraint-finish");
        ready();
        Path file = directory.resolve("projected edge.vxb");
        save(file);
        open(file);
        click("history-2");
        click("edit-sketch-constraints");
        sketchReady();
        assertThat(sketchGeometry().constraints()).containsAll(geometry.constraints());
        click("constraint-cancel");
    }

    @Test
    void bodyFaceSketchFollowsUpstreamEditAndSupportsPlaneRepair() throws Exception {
        openPrepared("plate-5mm.vxb");
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            click("constrained-sketch");
            standardView(1);
            fx(() -> {
                robot.mouseMove(workbench.viewport().modelToScreen(new Point3D(40, 30, 5)));
                return null;
            });
            Thread.sleep(180);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "sketch-plane-picker-" + (palette == 1 ? "light" : "dark") + ".png"));
                return null;
            });
            if (palette == 1) key(KeyCode.ESCAPE);
        }
        modelClick(40, 30, 5);
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(30, 25);
        sketchNumericPoint(40, 35);
        click("constraint-finish");
        ready();
        var attached = (Feature.Sketch) document().features().get(2);
        assertThat(attached.plane().support()).isNotNull();
        click("extrude");
        text("extrude-distance", "3");
        click("commit-extrusion");
        ready();
        Path saved = directory.resolve("face sketch.vxb");
        save(saved);
        open(saved);
        click("history-1");
        text("dimension-distance", "8");
        click("apply-distance");
        ready();
        assertThat(volume()).isCloseTo(19500, org.assertj.core.data.Offset.offset(.01));
        try (var result = new ModelSession(document()).evaluate()) {
            var boss = result.bodies().getLast().solid();
            assertThat(boss.bounds().minZ()).isCloseTo(8, org.assertj.core.data.Offset.offset(.001));
            assertThat(boss.bounds().maxZ()).isCloseTo(11, org.assertj.core.data.Offset.offset(.001));
        }
        click("history-2");
        click("change-sketch-plane");
        click("choose-plane-yz");
        ready();
        var repaired = (Feature.Sketch) document().features().get(2);
        assertThat(repaired.id()).isEqualTo(attached.id());
        assertThat(repaired.profile()).isEqualTo(attached.profile());
        assertThat(repaired.plane()).isEqualTo(Feature.Plane.origin("YZ"));
        click("undo");
        ready();
        assertThat(((Feature.Sketch) document().features().get(2)).plane()).isEqualTo(attached.plane());
        click("redo");
        ready();
        assertThat(document().features().get(2)).isEqualTo(repaired);
    }

    @BeforeEach
    void window(TestInfo info) throws Exception {
        updates = new UpdateFixture(directory.resolve("update fixture"));
        configuration = new UserConfigServiceImpl(directory, CONFIG_FILE_NAME);
        String testName = info.getTestMethod().orElseThrow().getName();
        if (!Set.of(
                        "namedSlicerInstallationsAreCheckedBeforeTheyCanBeSelected",
                        "processUsesTheDefaultSlicerAndFallsBackAfterRemoval")
                .contains(testName)) {
            var store = new dev.voxelbrew.slicer.SlicerInstallationStore(configuration);
            store.save(new dev.voxelbrew.slicer.SlicerInstallation(
                    UUID.randomUUID(), "prusa-slicer", "PrusaSlicer", "test installation", "", Map.of()));
        }
        boolean firstLaunch = testName.startsWith("firstLaunch");
        if (!firstLaunch) configuration.saveUserConfig("language", testName.startsWith("polish") ? "pl" : "en");
        configuration.saveUserConfig("external.setting", "preserve me");
        Path plugins = Files.createDirectory(directory.resolve("plugins with spaces"));
        Files.copy(Path.of(System.getProperty("voxelbrew.test.plugin")), plugins.resolve("provider.jar"));
        fx(() -> {
            stage = new Stage();
            if (System.getProperty("os.name").startsWith("Windows")) stage.setAlwaysOnTop(true);
            Locale previousDisplay = Locale.getDefault(Locale.Category.DISPLAY);
            try {
                if (firstLaunch) Locale.setDefault(Locale.Category.DISPLAY, Locale.forLanguageTag("pl-PL"));
                workbench = Workbench.create(
                        stage,
                        plugins,
                        new dev.voxelbrew.util.di.ApplicationModule(
                                configuration, updates::service, startupTranslations(configuration, CONFIG_FILE_NAME)),
                        new dev.voxelbrew.gui.FileIoModule());
            } finally {
                Locale.setDefault(Locale.Category.DISPLAY, previousDisplay);
            }
            var screen = Screen.getPrimary().getVisualBounds();
            // Match the hosted Windows runner so clipped inspector fields require
            // scrolling.
            stage.setScene(workbench.createScene(
                    Math.min(964, screen.getWidth() - 60), Math.min(648, screen.getHeight() - 80)));
            stage.show();
            // JavaFX 21's Windows Robot converts coordinates using the nearest monitor
            // center. Keep the fixture away from edges shared with a different DPI screen.
            stage.setX(screen.getMinX() + (screen.getWidth() - stage.getWidth()) / 2);
            stage.setY(screen.getMinY() + (screen.getHeight() - stage.getHeight()) / 2);
            stage.toFront();
            stage.requestFocus();
            return null;
        });
        Thread.sleep(1200);
    }

    @AfterEach
    void close(TestInfo info) throws Exception {
        try {
            fx(() -> {
                if (stage != null && stage.isShowing()) {
                    Screenshot.save(
                            stage.getScene(),
                            Path.of(
                                    System.getProperty("voxelbrew.ui.artifacts"),
                                    info.getTestMethod().orElseThrow().getName() + "-last.png"));
                }
                int index = 0;
                for (var window : new ArrayList<>(Window.getWindows())) {
                    if (window != stage) {
                        if (window.getScene() != null) {
                            Screenshot.save(
                                    window.getScene(),
                                    Path.of(
                                            System.getProperty("voxelbrew.ui.artifacts"),
                                            info.getTestMethod().orElseThrow().getName()
                                                    + "-dialog-"
                                                    + (index++)
                                                    + ".png"));
                        }
                        window.hide();
                    }
                }
                if (workbench != null) workbench.close();
                if (stage != null) stage.hide();
                return null;
            });
            if (workbench != null) workbench.whenClosed().toCompletableFuture().get(20, TimeUnit.SECONDS);
        } finally {
            if (updates != null) updates.close();
        }
    }

    @Test
    void modelTreeEyesToggleIndividualPlanesAndTheGroup() throws Exception {
        var tool = dev.voxelbrew.api.model.construction.ConstructionTools.Tool.OFFSET_PLANE;
        var inputs = List.of(ConstructionFeature.Input.originPlane(2));
        var lower = new ConstructionFeature("lower", tool, inputs, 5, false);
        var upper = new ConstructionFeature("upper", tool, inputs, 20, false);
        Path input = directory.resolve("planes.vxb");
        DocumentWriter.save(new CadDocument("planes", List.of(lower, upper), 2), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            var revision = workbench.controller().snapshot().revision();
            var root = ((SubScene) node("#viewport-scene")).getRoot();
            var lowerPlane = root.lookup("#construction-lower");
            var upperPlane = root.lookup("#construction-upper");
            var eye = (Button) node("#plane-visibility-lower");
            var group = (Button) node("#plane-visibility");
            eye.fire();
            assertThat(lowerPlane.isVisible()).isFalse();
            assertThat(upperPlane.isVisible()).isTrue();
            assertThat(eye.getAccessibleText()).startsWith("Show ");
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "plane-visibility.png"));
            group.fire();
            assertThat(lowerPlane.isVisible()).isFalse();
            assertThat(upperPlane.isVisible()).isFalse();
            assertThat(group.getAccessibleText()).isEqualTo("Show Planes");
            group.fire();
            assertThat(lowerPlane.isVisible()).isTrue();
            assertThat(upperPlane.isVisible()).isTrue();
            assertThat(eye.getAccessibleText()).startsWith("Hide ");
            assertThat(workbench.controller().snapshot().revision()).isEqualTo(revision);
            return null;
        });
    }

    @Test
    void vxbRestoresModelTreeVisibilityAndExpansion() throws Exception {
        createRenameBodies();
        fx(() -> {
            var tool = dev.voxelbrew.api.model.construction.ConstructionTools.Tool.OFFSET_PLANE;
            var inputs = List.of(ConstructionFeature.Input.originPlane(2));
            workbench.controller().add(new ConstructionFeature("lower", tool, inputs, 5, false));
            workbench.controller().add(new ConstructionFeature("upper", tool, inputs, 20, false));
            return null;
        });
        ready();
        Path original = directory.resolve("default-tree.vxb");
        Path saved = directory.resolve("custom-tree.vxb");
        fx(() -> workbench.controller().save(original, false)).get(20, TimeUnit.SECONDS);

        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            var groups = tree.getRoot().getChildren();
            groups.getFirst().setExpanded(false);
            assertThat(workbench.controller().dirty()).isTrue();
            groups.getFirst().setExpanded(true);
            assertThat(workbench.controller().dirty()).isFalse();
            groups.getFirst().setExpanded(false);
            tree.scrollTo(0);
            tree.layout();
            ((Button) node("#body-visibility")).fire();
            ((Button) node("#sketch-visibility-named-sketch0")).fire();
            groups.get(2).setExpanded(false);
            tree.scrollTo(tree.getExpandedItemCount() - 1);
            tree.layout();
            ((Button) node("#plane-visibility-lower")).fire();
            groups.getLast().setExpanded(false);
            return null;
        });
        long revision = fx(() -> workbench.controller().snapshot().revision());
        save(saved);
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(revision);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();

        // Both files contain the same document ID.
        fx(() -> workbench.controller().openOriginal(original)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            assertThat(tree.getRoot().getChildren()).allMatch(javafx.scene.control.TreeItem::isExpanded);
            return null;
        });
        fx(() -> workbench.controller().openOriginal(saved)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            assertThat(tree.getRoot().getChildren())
                    .extracting(javafx.scene.control.TreeItem::isExpanded)
                    .containsExactly(false, true, false, false);
            var root = ((SubScene) node("#viewport-scene")).getRoot();
            for (var body : workbench.controller().build().bodies()) {
                assertThat(findBodyView(root, "body-" + body.id()).isVisible()).isFalse();
            }
            assertThat(root.lookup("#sketch-overlay-named-sketch0")).isNull();
            assertThat(root.lookup("#sketch-overlay-named-sketch1")).isNotNull();
            assertThat(root.lookup("#construction-lower").isVisible()).isFalse();
            assertThat(root.lookup("#construction-upper").isVisible()).isTrue();
            assertThat(workbench.controller().dirty()).isFalse();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "model-tree-restored.png"));
            return null;
        });
    }

    @Test
    void modelTreeEyesToggleSketchesAndBodiesIndependently() throws Exception {
        createRenameBodies();
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            var bodies = tree.getRoot().getChildren().get(1);
            var selected = bodies.getChildren().getLast();
            int row = java.util.stream.IntStream.range(0, tree.getExpandedItemCount())
                    .filter(index -> tree.getTreeItem(index) == selected)
                    .findFirst()
                    .orElseThrow();
            tree.getSelectionModel().select(row);
            tree.scrollTo(row - 2);
            tree.layout();
            var revision = workbench.controller().snapshot().revision();
            var ids = workbench.controller().build().bodies().stream()
                    .map(DocumentController.Body::id)
                    .toList();
            var viewportRoot = ((SubScene) node("#viewport-scene")).getRoot();
            var sketchEye = (Button) node("#sketch-visibility-named-sketch0");
            var sketchesEye = (Button) node("#sketch-visibility");
            var bodiesEye = (Button) node("#body-visibility");
            var firstBodyEye = tree.lookupAll(".model-visibility").stream()
                    .filter(eye -> ("body-visibility-" + ids.getFirst()).equals(eye.getId()))
                    .map(Button.class::cast)
                    .findFirst()
                    .orElseThrow();

            sketchEye.fire();
            assertThat(viewportRoot.lookup("#sketch-overlay-named-sketch0")).isNull();
            assertThat(viewportRoot.lookup("#sketch-overlay-named-sketch1")).isNotNull();
            assertThat(findBodyView(viewportRoot, "body-" + ids.getFirst()).isVisible())
                    .isTrue();
            assertThat(tree.getSelectionModel().getSelectedItem()).isSameAs(selected);
            assertThat(sketchEye.getAccessibleText()).isEqualTo("Show named-sketch0");

            firstBodyEye.fire();
            assertThat(findBodyView(viewportRoot, "body-" + ids.getFirst()).isVisible())
                    .isFalse();
            assertThat(findBodyView(viewportRoot, "outline-" + ids.getFirst()).isVisible())
                    .isFalse();
            assertThat(findBodyView(viewportRoot, "body-" + ids.getLast()).isVisible())
                    .isTrue();
            Screenshot.save(
                    tree.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "model-tree-visibility.png"));

            sketchesEye.fire();
            bodiesEye.fire();
            assertThat(viewportRoot.lookup("#sketch-overlay-named-sketch1")).isNull();
            for (var id : ids) {
                assertThat(findBodyView(viewportRoot, "body-" + id).isVisible()).isFalse();
                assertThat(findBodyView(viewportRoot, "outline-" + id).isVisible())
                        .isFalse();
            }
            assertThat(tree.getSelectionModel().getSelectedItem()).isSameAs(selected);

            bodiesEye.fire();
            sketchesEye.fire();
            assertThat(viewportRoot.lookup("#sketch-overlay-named-sketch0")).isNotNull();
            assertThat(viewportRoot.lookup("#sketch-overlay-named-sketch1")).isNotNull();
            for (var id : ids) {
                assertThat(findBodyView(viewportRoot, "body-" + id).isVisible()).isTrue();
            }
            assertThat(workbench.controller().snapshot().revision()).isEqualTo(revision);
            return null;
        });
    }

    @Test
    void designerGridShowsSolidPositiveAndDashedNegativeAxes() throws Exception {
        ready();
        fx(() -> {
            var scene = (SubScene) workbench.viewport().getChildren().getFirst();
            for (var name : List.of("x", "y", "z")) {
                var axis = (GridAxis) scene.getRoot().lookup("#grid-axis-" + name);
                var mesh = (javafx.scene.shape.TriangleMesh) axis.getMesh();
                var points = mesh.getPoints();
                int coordinate = switch (name) {
                    case "x" -> 0;
                    case "y" -> 2;
                    default -> 1;
                };
                int sign = name.equals("z") ? -1 : 1;
                var spans = new ArrayList<List<Double>>();
                for (int i = coordinate; i < points.size(); i += 24) {
                    spans.add(List.of((double) sign * points.get(i), (double) sign * points.get(i + 12)));
                }
                assertThat(spans).contains(List.of(-10.0, -4.0));
                assertThat(spans).anyMatch(span -> span.getFirst() == 0 && span.getLast() > 0);
                var label = (javafx.scene.text.Text) workbench.viewport().lookup("#grid-axis-" + name + "-label");
                assertThat(label.getText()).isEqualToIgnoringCase(name);
                assertThat(label.isVisible()).isTrue();
                var bounds = label.getBoundsInParent();
                double margin = Math.min(
                        Math.min(bounds.getMinX(), scene.getWidth() - bounds.getMaxX()),
                        Math.min(bounds.getMinY(), scene.getHeight() - bounds.getMaxY()));
                assertThat(margin).isCloseTo(6, within(.5));
            }
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "designer-grid-axes.png"));
            return null;
        });
    }

    @Test
    void narrowHeaderKeepsTheBrandAndShortensTheMiddleOfThePath() throws Exception {
        ready();
        var folder = Files.createDirectories(directory.resolve("project with a long folder name for the title bar"));
        var project = PreparedDocuments.copy("plate-5mm.vxb", folder);
        open(project);
        ready();
        fx(() -> {
            stage.setWidth(850);
            return null;
        });
        fx(() -> {
            var header = node("#window-header");
            stage.getScene().getRoot().layout();
            var brand = (Label) header.lookup(".brand");
            var path = (Label) node("#document-title");
            assertThat(((javafx.scene.text.Text) brand.lookup(".text")).getText())
                    .isEqualTo("VoxelBrew");
            var visiblePath = ((javafx.scene.text.Text) path.lookup(".text")).getText();
            assertThat(path.getText())
                    .isEqualTo(project.toAbsolutePath().normalize().toString());
            assertThat(visiblePath)
                    .startsWith(path.getText().substring(0, 1))
                    .contains(path.getEllipsisString())
                    .endsWith(".vxb");
            return null;
        });
    }

    @Test
    void integratedHeaderMovesResizesMaximizesAndMinimizesWithoutEditing() throws Exception {
        ready();
        assertThat(fx(stage::getStyle)).isEqualTo(StageStyle.UNDECORATED);
        assertThat(fx(() -> stage.getScene().getY())).isCloseTo(0, org.assertj.core.data.Offset.offset(0.1));
        var snapshot = fx(() -> workbench.controller().snapshot());
        var start = windowBounds();
        // Leave room for the bottom-right resize on the runner's 1024 x 768 display.
        // Moving right would put that corner off screen, beyond the native mouse's reach.
        primaryDrag(centerOf("document-title"), -20, -10);
        var moved = windowBounds();
        assertThat(moved.getMinX()).isCloseTo(start.getMinX() - 20, org.assertj.core.data.Offset.offset(2.0));
        assertThat(moved.getMinY()).isCloseTo(start.getMinY() - 10, org.assertj.core.data.Offset.offset(2.0));
        var screen = fx(() -> Screen.getPrimary().getVisualBounds());
        assertThat(screen.contains(moved.getMaxX() + 33, moved.getMaxY() + 23))
                .as("The complete resize gesture must stay inside the primary display")
                .isTrue();
        primaryDrag(new Point2D(moved.getMaxX() - 2, moved.getMaxY() - 2), 35, 25);
        var resized = windowBounds();
        assertThat(resized.getWidth()).isCloseTo(moved.getWidth() + 35, org.assertj.core.data.Offset.offset(2.0));
        assertThat(resized.getHeight()).isCloseTo(moved.getHeight() + 25, org.assertj.core.data.Offset.offset(2.0));
        assertThat(resized.getMinX()).isCloseTo(moved.getMinX(), org.assertj.core.data.Offset.offset(2.0));
        primaryDrag(new Point2D(resized.getMinX() + 2, resized.getMinY() + 2), 15, 10);
        var restored = windowBounds();
        assertThat(restored.getMaxX()).isCloseTo(resized.getMaxX(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(restored.getMaxY()).isCloseTo(resized.getMaxY(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(restored.getWidth()).isCloseTo(resized.getWidth() - 15, org.assertj.core.data.Offset.offset(2.0));
        click("window-maximize");
        var maximized = windowBounds();
        assertThat(fx(() -> Screen.getScreens().stream()
                        .map(Screen::getVisualBounds)
                        .anyMatch(bounds -> Math.abs(bounds.getMinX() - maximized.getMinX()) <= 2
                                && Math.abs(bounds.getMinY() - maximized.getMinY()) <= 2
                                && Math.abs(bounds.getWidth() - maximized.getWidth()) <= 2
                                && Math.abs(bounds.getHeight() - maximized.getHeight()) <= 2)))
                .as("Maximized window should fill the visual bounds of a display")
                .isTrue();
        assertThat(fx(() -> node("#window-maximize").getAccessibleHelp().startsWith("Restore")))
                .isTrue();
        doubleClickHeader();
        assertWindowBounds(restored);
        doubleClickHeader();
        assertWindowBounds(maximized);
        primaryDrag(centerOf("document-title"), 35, 40);
        assertThat(windowBounds().getWidth()).isCloseTo(restored.getWidth(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(windowBounds().getHeight())
                .isCloseTo(restored.getHeight(), org.assertj.core.data.Offset.offset(2.0));
        // Recenter before native input on the mixed-DPI Windows desktop.
        fx(() -> {
            stage.centerOnScreen();
            return null;
        });
        Thread.sleep(250);
        click("window-minimize");
        assertThat(fx(stage::isIconified)).isTrue();
        fx(() -> {
            stage.setIconified(false);
            stage.toFront();
            stage.requestFocus();
            return null;
        });
        Thread.sleep(400);
        assertThat(fx(stage::isIconified)).isFalse();
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        assertButtonDescriptions();
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "window-header-" + (palette == 1 ? "light" : "dark") + ".png"));
                return null;
            });
        }
    }

    @Test
    void integratedCloseRespectsModalCancelSketchDraftsAndSave() throws Exception {
        rectangle(0);
        var original = document();
        click("window-close");
        assertThat(fx(() -> node("#unsaved-cancel"))).isNotNull();
        assertThat(fx(() -> node("#window-close").isDisabled())).isFalse();
        assertThat(fx(() -> node("#main-menu").isDisabled())).isTrue();
        click("window-close"); // The topmost dialog handles Close as Cancel.
        assertThat(fx(stage::isShowing)).isTrue();
        assertThat(fx(workbench::isDisabled)).isFalse();
        assertThat(document()).isEqualTo(original);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() -> node("#window-minimize").isDisabled())).isFalse();
        click("window-close"); // Dismiss the uncommitted sketch, keeping the document open.
        assertThat(fx(stage::isShowing)).isTrue();
        assertThat(document()).isEqualTo(original);
        click("save-as");
        assertThat(fx(() -> node("#file-path"))).isNotNull();
        click("window-close");
        assertThat(fx(stage::isShowing)).isTrue();
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
        assertThat(fx(() -> command(workbench, "exit").getAccelerator()))
                .isEqualTo(KeyCombination.keyCombination("Shortcut+Q"));
        shortcut(KeyCode.Q, false);
        click("unsaved-cancel");
        assertThat(document()).isEqualTo(original);
        click("exit");
        click("unsaved-save");
        Path file = directory.resolve("Saved by integrated Close.vxb");
        text("file-path", file.toString());
        click("file-confirm");
        awaitWindowClosed();
        assertThat(DocumentReader.load(file)).isEqualTo(original);
    }

    @Test
    void fileExitVisitsOtherDesignsAndStopsWhenCancelled() throws Exception {
        rectangle(0);
        var original = document();
        var secondStage = fx(() -> {
            var second = new Stage();
            var other = Workbench.create(
                    second,
                    directory.resolve("plugins with spaces"),
                    new dev.voxelbrew.util.di.ApplicationModule(
                            configuration, updates::service, startupTranslations(configuration, CONFIG_FILE_NAME)),
                    new FileIoModule());
            second.setScene(other.createScene(964, 648));
            second.show();
            Platform.runLater(() -> command(other, "exit").fire());
            return second;
        });
        click("unsaved-cancel");
        assertThat(fx(secondStage::isShowing)).isFalse();
        assertThat(fx(stage::isShowing)).isTrue();
        assertThat(document()).isEqualTo(original);
        click("exit");
        click("unsaved-discard");
        awaitWindowClosed();
    }

    @Test
    void integratedCloseDiscardsOnlyAfterTheExplicitChoice() throws Exception {
        rectangle(0);
        click("window-close");
        assertThat(fx(stage::isShowing)).isTrue();
        click("unsaved-discard");
        awaitWindowClosed();
    }

    private void awaitWindowClosed() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (fx(stage::isShowing) && System.nanoTime() < deadline) Thread.sleep(30);
        assertThat(fx(stage::isShowing)).isFalse();
        workbench.whenClosed().toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private javafx.geometry.Rectangle2D windowBounds() throws Exception {
        return fx(
                () -> new javafx.geometry.Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight()));
    }

    private void assertWindowBounds(javafx.geometry.Rectangle2D expected) throws Exception {
        // Native window managers acknowledge move/resize requests asynchronously.
        // Wait for all four bounds rather than sampling during a partial update.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var actual = windowBounds();
        while ((Math.abs(expected.getMinX() - actual.getMinX()) > 2
                        || Math.abs(expected.getMinY() - actual.getMinY()) > 2
                        || Math.abs(expected.getWidth() - actual.getWidth()) > 2
                        || Math.abs(expected.getHeight() - actual.getHeight()) > 2)
                && System.nanoTime() < deadline) {
            Thread.sleep(30);
            actual = windowBounds();
        }
        assertThat(actual.getMinX()).isCloseTo(expected.getMinX(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(actual.getMinY()).isCloseTo(expected.getMinY(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(actual.getWidth()).isCloseTo(expected.getWidth(), org.assertj.core.data.Offset.offset(2.0));
        assertThat(actual.getHeight()).isCloseTo(expected.getHeight(), org.assertj.core.data.Offset.offset(2.0));
    }

    private Point2D centerOf(String id) throws Exception {
        return fx(() -> {
            var control = node("#" + id);
            var bounds = control.localToScreen(control.getBoundsInLocal());
            return new Point2D(bounds.getCenterX(), bounds.getCenterY());
        });
    }

    private void doubleClickHeader() throws Exception {
        var point = centerOf("document-title");
        fx(() -> {
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(80);
        fx(() -> {
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(250);
    }

    @Test
    void sketchesListTracksNamesAndSelectsTheSourceSketch() throws Exception {
        createRenameBodies();
        bodyTreeClick("named-sketch1", MouseButton.PRIMARY, 1);
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            var row = tree.getSelectionModel().getSelectedItem();
            assertThat(row.getParent().getValue().toString()).isEqualTo("Sketches");
            assertThat(row.getParent().getChildren().stream()
                            .map(item -> item.getValue().toString()))
                    .containsExactly("named-sketch0", "named-sketch1");
            assertThat(node("#history-2").getStyleClass()).contains("history-selected");
            workbench.controller().renameFeature("named-sketch1", "Lid");
            return null;
        });
        ready();
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            var row = tree.getSelectionModel().getSelectedItem();
            assertThat(row.getValue().toString()).isEqualTo("Lid");
            assertThat(row.getParent().getValue().toString()).isEqualTo("Sketches");
            Screenshot.save(
                    tree.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "model-sketches-list.png"));
            return null;
        });
        bodyTreeClick("Lid", MouseButton.PRIMARY, 2);
        sketchReady();
        click("constraint-cancel");
        ready();
    }

    @Test
    void bodyContextRenameAndInlineEditingPersistWithoutChangingGeometry() throws Exception {
        createRenameBodies();
        var original = document();
        long before = fx(() -> workbench.controller().snapshot().revision());
        var ids = fx(() -> workbench.controller().build().bodies().stream()
                .map(DocumentController.Body::id)
                .toList());
        double volume =
                fx(() -> workbench.controller().build().bodies().getFirst().volume());
        bodyTreeClick("Body 1", MouseButton.SECONDARY, 1);
        assertThat(fx(() -> node("#body-rename").getAccessibleHelp().isBlank())).isFalse();
        click("body-rename");
        assertThat(fx(() -> ((TextField) node("#body-rename-field")).getText())).isEqualTo("Body 1");
        text("body-rename-field", "Mounting plate");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-rename-light.png"));
            return null;
        });
        key(KeyCode.ENTER);
        ready();
        assertThat(document().bodyNames()).isEqualTo(Map.of("named0.body", "Mounting plate"));
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(before + 1);
        assertThat(document().features()).isEqualTo(original.features());
        assertThat(fx(() -> workbench.controller().build().bodies().stream()
                        .map(DocumentController.Body::id)
                        .toList()))
                .isEqualTo(ids);
        assertThat(fx(() -> workbench.controller().build().bodies().getFirst().volume()))
                .isCloseTo(volume, org.assertj.core.data.Offset.offset(0.000001));
        click("undo");
        ready();
        assertThat(document().bodyNames().isEmpty()).isTrue();
        click("redo");
        ready();
        long renamed = fx(() -> workbench.controller().snapshot().revision());
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 1);
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .as("A single click must not resize or scroll the selected row before a double-click")
                .isNull();
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 2);
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> workbench.controller().snapshot().revision()))
                .as("Accepting an unchanged name creates no undo entry")
                .isEqualTo(renamed);
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 2);
        text("body-rename-field", "");
        key(KeyCode.ENTER);
        assertThat(fx(() -> ((Label) node("#body-rename-error")).getText().isBlank()))
                .isFalse();
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(renamed);
        text("body-rename-field", "Discard this");
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(renamed);
        assertThat(document().bodyNames().get("named0.body")).isEqualTo("Mounting plate");
        fx(() -> {
            var tree = (TreeView<?>) node("#model-tree");
            var rows = tree.lookupAll(".tree-cell").stream()
                    .map(node -> (TreeCell<?>) node)
                    .filter(cell -> !cell.isEmpty())
                    .toList();
            for (int i = 0; i < tree.getExpandedItemCount(); i++) {
                assertThat(tree.getTreeItem(i).getGraphic())
                        .as("Icon for tree row %d", i)
                        .isNotNull();
            }
            assertThat(rows).isNotEmpty();
            for (var row : rows) {
                var icon = row.getTreeItem().getGraphic();
                var graphic = row.getGraphic();
                if (graphic instanceof HBox group) {
                    assertThat(group.getChildren()).as(row.getText()).contains(icon);
                } else {
                    assertThat(graphic).as(row.getText()).isSameAs(icon);
                }
            }
            Screenshot.save(
                    tree.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "model-tree-icons.png"));
            return null;
        });
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 2);
        text("body-rename-field", "Uncommitted");
        click("body-material-name");
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .isNull();
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(renamed);
        Path file = directory.resolve("named bodies.vxb");
        click("save-as");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(document().bodyNames().get("named0.body")).isEqualTo("Mounting plate");
        assertThat(fx(() -> workbench.controller().build().bodies().stream()
                        .map(DocumentController.Body::id)
                        .toList()))
                .isEqualTo(ids);
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 2);
        text("body-rename-field", "Stale draft");
        fx(() -> {
            workbench.controller().cursor(3);
            return null;
        });
        ready();
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .isNull();
        bodyTreeClick("Mounting plate", MouseButton.SECONDARY, 1);
        assertThat(fx(() -> Window.getWindows().stream()
                        .filter(ContextMenu.class::isInstance)
                        .map(ContextMenu.class::cast)
                        .filter(Window::isShowing)
                        .flatMap(menu -> menu.getItems().stream())
                        .filter(item -> "body-rename".equals(item.getId()))
                        .findFirst()
                        .orElseThrow()
                        .isDisable()))
                .as("Cannot rename while rolled back")
                .isTrue();
        key(KeyCode.ESCAPE);
        bodyTreeClick("Mounting plate", MouseButton.PRIMARY, 2);
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .isNull();
        fx(() -> {
            workbench.controller().cursor(4);
            return null;
        });
        ready();
        assertThat(document().bodyNames().get("named0.body")).isEqualTo("Mounting plate");
        String featureLabel = fx(() -> ((TreeView<?>) node("#model-tree"))
                .getRoot()
                .getChildren()
                .getFirst()
                .getChildren()
                .getFirst()
                .getValue()
                .toString());
        bodyTreeClick(featureLabel, MouseButton.PRIMARY, 2);
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .as("Feature rows support their own name editing")
                .isNotNull();
        text("feature-rename-field", "Base profile");
        key(KeyCode.ENTER);
        ready();
        assertThat(document()
                        .featureNames()
                        .get(document().features().getFirst().id()))
                .isEqualTo("Base profile");
        assertThat(document().bodyNames().get("named0.body")).isEqualTo("Mounting plate");
    }

    @Test
    void facePlaneLabelFollowsBodyRenameInSketchAndExtrusion() throws Exception {
        openPrepared("plate-5mm.vxb");
        var body = fx(() -> workbench.controller().build().bodies().getFirst());
        var face = body.planarFaces().stream()
                .filter(f -> f.nz() > .99)
                .findFirst()
                .orElseThrow();
        var plane = dev.voxelbrew.api.model.FaceSupport.attach(body.output(), body.planarFaces(), face.faceIndex());
        fx(() -> {
            workbench.controller().add(new Feature.Sketch("boss", "profile", plane, new Feature.Circle(0, 0, 4)));
            return null;
        });
        ready();
        click("history-2");
        fx(() -> {
            workbench.controller().renameBody(body.id(), "Housing");
            return null;
        });
        ready();
        assertThat(fx(() -> ((Label) node("#sketch-plane-name")).getText())).isEqualTo("Plane: Housing");
        click("extrude");
        ready();
        assertThat(fx(() -> ((Label) node("#sketch-plane-name")).getText())).isEqualTo("Plane: Housing");
        click("commit-extrusion");
        ready();
        fx(() -> {
            workbench.controller().renameBody(body.id(), "Main casing");
            return null;
        });
        ready();
        click("history-3");
        assertThat(fx(() -> node(".inspector-details").lookupAll(".label").stream()
                        .map(n -> ((Label) n).getText())
                        .toList()))
                .contains("Main casing");
        assertThat(((Feature.Sketch) document().features().get(2)).plane()).isEqualTo(plane);
    }

    @Test
    void renamedSketchIdentifiesNewAndExistingExtrusions() throws Exception {
        createRenameBodies();
        click("history-0");
        text("sketch-name", "Base profile");
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> ((Button) node("#history-0")).getText())).isEqualTo("Base profile");
        click("extrude");
        assertThat(fx(() -> ((Label) node(".selection-title")).getText())).contains("Base profile");
        click("cancel-tool");
        click("history-1");
        assertThat(fx(() -> node(".inspector-details").lookupAll(".label").stream()
                        .map(n -> ((Label) n).getText())
                        .toList()))
                .contains("Base profile");
        assertThat(((Feature.Extrude) document().features().get(1)).profile().sketchId())
                .isEqualTo("named-sketch0");
    }

    @Test
    void polishBodyRenameTargetsTheClickedBodyAndSupportsDarkPalette() throws Exception {
        createRenameBodies();
        choice("appearance", 2);
        var translations = TranslationCatalogs.forLocale(Locale.forLanguageTag("pl"), directory);
        bodyTreeClick(translations.tryTranslate("feature.body", 2).orElseThrow(), MouseButton.SECONDARY, 1);
        assertThat(fx(() -> ((Label) node("#body-rename").lookup(".label")).getText()))
                .isEqualTo("Zmień nazwę");
        fx(() -> {
            Screenshot.save(
                    node("#body-rename").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-context-pl.png"));
            return null;
        });
        click("body-rename");
        text("body-rename-field", "Obudowa");
        fx(() -> {
            var editor = node("#body-rename-field");
            var clip = node("#model-tree").lookup(".clipped-container");
            assertThat(clip).isNotNull();
            var fieldBounds = editor.localToScene(editor.getLayoutBounds());
            var visibleBounds = clip.localToScene(clip.getLayoutBounds());
            assertThat(fieldBounds.getMinY() >= visibleBounds.getMinY() - 1).isTrue();
            assertThat(fieldBounds.getMaxY() <= visibleBounds.getMaxY() + 1)
                    .as("The entire inline editor must remain visible on the last row")
                    .isTrue();
            return null;
        });
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-rename-dark.png"));
            return null;
        });
        key(KeyCode.ENTER);
        ready();
        assertThat(document().bodyNames()).isEqualTo(Map.of("named1.body", "Obudowa"));
        long revision = fx(() -> workbench.controller().snapshot().revision());
        bodyTreeClick("Obudowa", MouseButton.SECONDARY, 1);
        click("body-fit");
        assertThat(fx(() -> workbench.controller().snapshot().revision())).isEqualTo(revision);
        bodyTreeClick("Obudowa", MouseButton.PRIMARY, 2);
        fx(() -> {
            workbench.controller().newDocument();
            return null;
        });
        ready();
        assertThat(document().bodyNames().isEmpty()).isTrue();
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree")).getEditingItem()))
                .isNull();
    }

    private void createRenameBodies() throws Exception {
        fx(() -> {
            for (int i = 0; i < 2; i++) {
                workbench
                        .controller()
                        .add(new Feature.Sketch(
                                "named-sketch" + i,
                                "profile" + i,
                                new Feature.Plane("origin-xy", 0),
                                new Feature.Rectangle(i * 40, 0, 30, 30)));
                workbench
                        .controller()
                        .add(new Feature.Extrude(
                                "named" + i, new Feature.ProfileRef("named-sketch" + i, "profile" + i), 5));
            }
            return null;
        });
        ready();
    }

    private void bodyTreeClick(String label, MouseButton button, int count) throws Exception {
        focus(stage);
        int targetRow = fx(() -> {
            var view = (TreeView<?>) node("#model-tree");
            for (int row = 0; row < view.getExpandedItemCount(); row++) {
                if (label.equals(view.getTreeItem(row).getValue().toString())) {
                    view.scrollTo(row);
                    return row;
                }
            }
            throw new AssertionError("Missing body item " + label);
        });
        Thread.sleep(150);
        var point = fx(() -> {
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var view = (TreeView<?>) node("#model-tree");
            if (targetRow == view.getExpandedItemCount() - 1
                    && view.lookup(".scroll-bar:vertical") instanceof ScrollBar scrollbar) {
                scrollbar.setValue(scrollbar.getMax());
                view.layout();
            }
            var cell = view.lookupAll(".tree-cell").stream()
                    .filter(n ->
                            n instanceof TreeCell<?> row && row.getIndex() == targetRow && label.equals(row.getText()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing body label " + label));
            var bounds = cell.localToScreen(cell.getBoundsInLocal());
            return new Point2D(bounds.getCenterX(), bounds.getCenterY());
        });
        for (int i = 0; i < count; i++) {
            fx(() -> {
                robot.mouseMove(point);
                robot.mouseClick(button);
                return null;
            });
            Thread.sleep(80);
        }
        Thread.sleep(250);
        assertThat(fx(() -> ((TreeView<?>) node("#model-tree"))
                        .getSelectionModel()
                        .getSelectedItem()
                        .getValue()
                        .toString()))
                .as("Native click selects the intended row")
                .isEqualTo(label);
    }

    @Test
    void bodyMaterialAndColorPickingUndoSaveAndBothPalettes() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        for (int i = 0; i < 2; i++) {
            session.add(new Feature.Sketch(
                    "sketch" + i,
                    "profile" + i,
                    new Feature.Plane("origin-xy", 0),
                    new Feature.Rectangle(i * 40, 0, 30, 30)));
            session.add(new Feature.Extrude("solid" + i, new Feature.ProfileRef("sketch" + i, "profile" + i), 5));
        }
        Path file = directory.resolve("red PETG and blue PLA.vxb");
        DocumentWriter.save(session.document(), file, false);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        modelClick(15, 15, 5);
        text("body-material-name", "PETG");
        pickBodyColor(javafx.scene.paint.Color.RED);
        assertThat(document().bodyStyles().isEmpty())
                .as("Editing controls is only a draft")
                .isTrue();
        click("body-style-apply");
        ready();
        var red = new BodyStyle("PETG", "#FF0000");
        assertThat(document().bodyStyle("solid0.body")).isEqualTo(red);
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
        click("undo");
        ready();
        assertThat(document().bodyStyles().isEmpty()).isTrue();
        click("redo");
        ready();
        assertThat(document().bodyStyle("solid0.body")).isEqualTo(red);
        modelClick(55, 15, 5);
        text("body-material-name", "PLA");
        pickBodyColor(javafx.scene.paint.Color.BLUE);
        click("save");
        ready();
        assertThat(document().bodyStyle("solid1.body")).isEqualTo(new BodyStyle("PLA", "#0000FF"));
        assertThat(DocumentReader.load(file)).isEqualTo(document());
        click("new");
        ready();
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            // Selecting a feature clears body highlighting and exposes the exact chosen colors.
            click("history-0");
            fx(() -> {
                for (int i = 0; i < 2; i++) {
                    var view = findBodyView(workbench.viewport(), "body-solid" + i + ".body");
                    assertThat(view).isNotNull();
                    assertThat(((javafx.scene.paint.PhongMaterial) view.getMaterial()).getDiffuseColor())
                            .isEqualTo(i == 0 ? javafx.scene.paint.Color.RED : javafx.scene.paint.Color.BLUE);
                }
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-colors-" + palette + ".png"));
                return null;
            });
        }
        modelClick(55, 15, 5);
        assertThat(fx(() -> ((TextField) node("#body-material-name")).getText()))
                .isEqualTo("PLA");
        assertButtonDescriptions();
        click("body-style-reset");
        ready();
        assertThat(document().bodyStyle("solid1.body")).isEqualTo(BodyStyle.DEFAULT);
        assertThat(document().bodyStyle("solid0.body")).isEqualTo(red);
        text("body-material-name", "Nylon CF");
        pickBodyColor(javafx.scene.paint.Color.BLUE);
        var copy = directory.resolve("custom material.vxb");
        save(copy);
        assertThat(DocumentReader.load(copy).bodyStyle("solid1.body")).isEqualTo(new BodyStyle("Nylon CF", "#0000FF"));
    }

    private void pickBodyColor(javafx.scene.paint.Color color) throws Exception {
        click("body-color");
        fx(() -> {
            Node square = Window.getWindows().stream()
                    .filter(Window::isShowing)
                    .filter(w -> w.getScene() != null)
                    .flatMap(w -> w.getScene().getRoot().lookupAll(".color-square").stream())
                    .filter(n -> n instanceof Parent p
                            && p.getChildrenUnmodifiable().stream()
                                    .anyMatch(c ->
                                            c instanceof javafx.scene.shape.Rectangle r && color.equals(r.getFill())))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing palette color " + color));
            var bounds = square.localToScreen(square.getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(60);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
        assertThat(fx(() -> ((ColorPicker) node("#body-color")).getValue())).isEqualTo(color);
    }

    @Test
    void mcpCredentialsStartMaskedAndCanBeRevealed() throws Exception {
        assertMcpStatus("MCP: Off");
        click("menu-settings");
        click("mcp-server");
        assertThat(fx(() -> node("#mcp-client-setup").isDisabled())).isTrue();
        assertThat(fx(() -> node("#mcp-client-copy").isDisabled())).isTrue();
        assertThat(fx(() -> node("#mcp-token"))).isInstanceOf(PasswordField.class);
        assertThat(fx(() -> stage.getScene().lookup("#mcp-token-visible"))).isNull();
        assertThat(fx(() -> ((Button) node("#mcp-token-toggle")).getGraphic()))
                .isInstanceOf(javafx.scene.shape.SVGPath.class);
        click("mcp-token-toggle");
        assertThat(fx(() -> ((TextField) node("#mcp-token-visible")).getText().isBlank()))
                .isFalse();
        click("mcp-token-toggle");
        assertThat(fx(() -> stage.getScene().lookup("#mcp-token-visible"))).isNull();
        click("mcp-start");
        assertThat(fx(() -> node("#mcp-client-setup").isDisabled())).isFalse();
        assertThat(fx(() -> node("#mcp-client-copy").isDisabled())).isFalse();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "mcp-settings.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
        assertMcpStatus("MCP: 0 connected");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "mcp-status-bar.png"));
            return null;
        });
        click("menu-settings");
        click("mcp-server");
        click("mcp-stop");
        key(KeyCode.ESCAPE);
        assertMcpStatus("MCP: Off");
    }

    private void assertMcpStatus(String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        String actual;
        do {
            actual = fx(() -> ((Label) node("#mcp-status")).getText());
            if (expected.equals(actual)) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void reopensNewerSavedProjectWithoutPromptButOffersOlderBackupIfReadFails() throws Exception {
        ready();
        Path project = directory.resolve("saved.vxb");
        for (int i = 0; i < 2; i++) {
            var session = BackupSession.create(configuration.backupsFolder(), project);
            DocumentWriter.save(CadDocument.empty(), session.backup, false);
            session.finish(project, false);
        }
        DocumentWriter.save(CadDocument.empty(), project, false);
        var newer =
                java.nio.file.attribute.FileTime.from(java.time.Instant.now().plusSeconds(10));
        Files.setLastModifiedTime(project, newer);
        openFromDesktop(project).get(10, TimeUnit.SECONDS);
        openFromDesktop(project).get(10, TimeUnit.SECONDS);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();

        Files.writeString(project, "unreadable project");
        Files.setLastModifiedTime(project, newer);
        var recovered = openFromDesktop(project);
        click("autosave-recover");
        recovered.get(10, TimeUnit.SECONDS);
        assertThat(Files.readString(project)).isEqualTo("unreadable project");
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
    }

    @Test
    void decliningRecoveryPromptsAgainOnlyIfOpeningTheSavedProjectFailed() throws Exception {
        ready();
        Path project = directory.resolve("original.vxb");
        Path olderBackup;
        try (var session = BackupSession.create(configuration.backupsFolder(), project)) {
            olderBackup = session.backup;
            DocumentWriter.save(CadDocument.empty(), olderBackup, false);
            Files.setLastModifiedTime(olderBackup, java.nio.file.attribute.FileTime.fromMillis(1));
        }
        Path backup;
        try (var session = BackupSession.create(configuration.backupsFolder(), project)) {
            backup = session.backup;
            DocumentWriter.save(CadDocument.empty(), backup, false);
        }
        Path otherProject = directory.resolve("another").resolve(project.getFileName());
        Path otherBackup;
        try (var session = BackupSession.create(configuration.backupsFolder(), otherProject)) {
            otherBackup = session.backup;
            DocumentWriter.save(CadDocument.empty(), otherBackup, false);
        }
        var failed = openFromDesktop(project);
        click("autosave-open-original");
        assertThatThrownBy(() -> failed.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThat(backup).isRegularFile();
        assertThat(olderBackup).isRegularFile();

        DocumentWriter.save(CadDocument.empty(), project, false);
        var opened = openFromDesktop(project);
        click("autosave-open-original");
        opened.get(10, TimeUnit.SECONDS);
        fx(() -> {
            assertThat(workbench.controller().dirty()).isFalse();
            workbench.controller().newDocument();
            return null;
        });
        openFromDesktop(project).get(10, TimeUnit.SECONDS);
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(project);
        assertThat(backup).doesNotExist();
        assertThat(olderBackup).doesNotExist();
        try (var other = BackupSession.latest(configuration.backupsFolder(), otherProject)) {
            assertThat(other.backup).isEqualTo(otherBackup).isRegularFile();
        }
    }

    private CompletableFuture<Void> openFromDesktop(Path project) {
        var opened = new CompletableFuture<Void>();
        Platform.runLater(() -> workbench.controller().open(project).whenComplete((unused, failure) -> {
            if (failure == null) opened.complete(null);
            else opened.completeExceptionally(failure);
        }));
        return opened;
    }

    @Test
    void acceptingRecoveryKeepsTheBackupWhenSavingFails() throws Exception {
        ready();
        Path project = Files.writeString(directory.resolve("damaged.vxb"), "damaged original");
        Path backup;
        try (var session = BackupSession.create(configuration.backupsFolder(), project)) {
            backup = session.backup;
            DocumentWriter.save(new CadDocument("recovered", List.of(), 0), backup, false);
        }
        var opened = openFromDesktop(project);
        click("autosave-recover");
        assertThatThrownBy(() -> opened.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
        assertThat(Files.readString(project)).isEqualTo("damaged original");
        assertThat(DocumentReader.load(backup).id()).isEqualTo("recovered");
    }

    @Test
    void acceptingRecoverySavesTheBackupOverTheOriginalProject() throws Exception {
        ready();
        Path project = directory.resolve("recovered.vxb");
        DocumentWriter.save(new CadDocument("original", List.of(), 0), project, false);
        try (var session = BackupSession.create(configuration.backupsFolder(), project)) {
            DocumentWriter.save(new CadDocument("recovered", List.of(), 0), session.backup, false);
        }
        var opened = openFromDesktop(project);
        fx(() -> {
            assertThat(node("#autosave-recover").isVisible()).isTrue();
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "autosave-recovery.png"));
            return null;
        });
        click("autosave-recover");
        opened.get(10, TimeUnit.SECONDS);
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(project);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        assertThat(DocumentReader.load(project).id()).isEqualTo("recovered");
        assertThat(configuration.backupsFolder()).isEmptyDirectory();
    }

    @Test
    void projectAutosaveSettingsPersistAndCanBeDisabled() throws Exception {
        ready();
        click("menu-settings");
        click("autosave");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "autosave-settings.png"));
            ((Spinner<?>) node("#autosave-minutes")).increment();
            ((Spinner<?>) node("#autosave-operations")).increment();
            ((CheckBox) node("#autosave-enabled")).fire();
            assertThat(node("#autosave-minutes").isDisabled()).isTrue();
            assertThat(node("#autosave-operations").isDisabled()).isTrue();
            return null;
        });
        click("autosave-apply");
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (configuration.readUserConfig("autosave.enabled").isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(ProjectBackups.Settings.load(configuration)).isEqualTo(new ProjectBackups.Settings(false, 6, 11));
    }

    @Test
    void firstLaunchUsesSystemDisplayLanguageAndShowsSystemPreference() throws Exception {
        ready();
        assertThat(fx(() -> command(workbench, "save").getText())).isEqualTo("Zapisz");
        assertThat(fx(() -> node("#view-cube-top").getAccessibleText())).isEqualTo("Widok: Góra");
        assertThat(configuration.readUserConfig().containsKey("language")).isFalse();
        fx(() -> {
            var parameters = (Button) node("#parameters");
            var operations = (Button) node("#custom-feature");
            assertThat(parameters.getWidth())
                    .isCloseTo(operations.getWidth(), org.assertj.core.data.Offset.offset(1.0));
            assertThat(parameters.getWidth() + operations.getWidth() + 6)
                    .isCloseTo(
                            parameters.getParent().getLayoutBounds().getWidth(),
                            org.assertj.core.data.Offset.offset(1.0));
            return null;
        });
        click("language");
        assertThat(fx(() -> ((ComboBox<?>) node("#language-choice")).getValue()))
                .isEqualTo("system");
        assertThat(fx(() -> ((Button) node("#language-save")).getText())).isEqualTo("Zapisz");
        fx(() -> {
            assertThat(node("#language-save").getParent())
                    .isSameAs(node("#language-close").getParent());
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "language-settings.png"));
            return null;
        });
        click("language-close");
        assertThat(configuration.readUserConfig().containsKey("language")).isFalse();
        assertThat(configuration.readUserConfig("external.setting").orElse("")).isEqualTo("preserve me");
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
    }

    @Test
    void saveAndExportOfferTheirOwnOutputFolder() throws Exception {
        ready();
        var design = directory.resolve("project.vxb");
        click("save-as");
        text("file-path", directory.resolve("project").toString());
        click("file-confirm");
        ready();
        assertThat(design).isRegularFile();
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(design);
        assertOutputFolder(directory);
        click("export-notification-close");
        click("save");
        ready();
        assertOutputFolder(directory);
        click("export-notification-close");
        var folder = Files.createDirectory(directory.resolve("export results"));
        click("export");
        chooseExporter("json");
        text("export-path", folder.resolve("copy").toString());
        click("export-confirm");
        ready();
        assertThat(folder.resolve("copy.json")).isRegularFile();
        assertOutputFolder(folder);
    }

    private void assertOutputFolder(Path folder) throws Exception {
        assertThat(fx(() -> ((javafx.scene.control.Hyperlink) node("#output-open-folder"))
                        .getTooltip()
                        .getText()))
                .isEqualTo(folder.toString());
    }

    @Test
    void formulaHelpPreservesSelectionsAndInsertsConstantsInExpressions() throws Exception {
        ready();
        var translations = TranslationCatalogs.forLocale(Locale.ENGLISH, directory);
        for (boolean numeric : List.of(true, false)) {
            String theme = numeric ? "light" : "dark";
            var field = fx(() -> {
                var editor = numeric
                        ? FormulaField.number("=tau", ParameterSet::empty, ParameterUnit.NUMBER, translations)
                        : FormulaField.text("=tau", ParameterSet::empty, translations);
                var layout = new javafx.scene.layout.StackPane(editor);
                layout.getStyleClass().add(theme);
                var scene = new Scene(layout, 420, 100);
                scene.getStylesheets()
                        .add(FormulaField.class.getResource("workbench.css").toExternalForm());
                stage.setScene(scene);
                stage.requestFocus();
                editor.requestFocus();
                editor.selectRange(1, 4);
                return editor;
            });
            fx(() -> {
                field.applyCss();
                field.lookup(".formula-help").setId("test-formula-help");
                return null;
            });
            click("test-formula-help");
            var popup = fx(() -> Window.getWindows().stream()
                    .filter(ContextMenu.class::isInstance)
                    .map(ContextMenu.class::cast)
                    .filter(menu -> menu.getOwnerNode() == field)
                    .findFirst()
                    .orElseThrow());
            var instructionRow = fx(() -> {
                var instructions = (CustomMenuItem) popup.getItems().get(1);
                assertThat(instructions.isDisable()).isTrue();
                var row = (javafx.scene.layout.Region) instructions.getStyleableNode();
                var bounds = row.localToScreen(row.getBoundsInLocal());
                robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
                return row;
            });
            fx(() -> {
                assertThat(instructionRow.getOpacity()).isEqualTo(1);
                assertThat(instructionRow.getBackground().getFills())
                        .allMatch(fill -> javafx.scene.paint.Color.TRANSPARENT.equals(fill.getFill()));
                Screenshot.save(
                        popup.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "formula-help-" + theme + ".png"));
                return null;
            });
            fx(() -> {
                popup.hide();
                return null;
            });
            assertThat(fx(field::getSelectedText)).isEqualTo("tau");
            fx(() -> {
                field.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F1, false, false, false, false));
                return null;
            });
            fx(() -> {
                assertThat(popup.isShowing())
                        .as("F1 reopens the same help as clicking ?")
                        .isTrue();
                var item = popup.getItems().stream()
                        .filter(Menu.class::isInstance)
                        .map(Menu.class::cast)
                        .flatMap(WorkbenchUiTest::menuItems)
                        .filter(entry -> "formula-insert-pi".equals(entry.getId()))
                        .findFirst()
                        .orElseThrow();
                assertThat(item.isDisable()).isFalse();
                item.fire();
                popup.hide();
                return null;
            });
            assertThat(fx(() -> field.getText())).isEqualTo("=π");
        }
    }

    @Test
    void exportNotificationShowsDismissIconInBothThemes() throws Exception {
        openPrepared("plate-5mm.vxb");
        for (int palette : List.of(1, 2)) {
            choice("appearance", palette);
            click("export");
            chooseExporter("gcode");
            Thread.sleep(220);
            fx(() -> {
                var close = (Button) node("#export-notification-close");
                var icon = (javafx.scene.shape.SVGPath) close.getGraphic();
                assertThat(icon.getStroke()).isNotNull();
                assertThat(icon.getBoundsInParent().getWidth()).isGreaterThan(0);
                assertThat(close.getBackground().getFills())
                        .allMatch(fill -> javafx.scene.paint.Color.TRANSPARENT.equals(fill.getFill()));
                var scene = close.getScene();
                Screenshot.save(
                        scene,
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "export-notification-" + (palette == 1 ? "light" : "dark") + ".png"));
                close.fire();
                assertThat(scene.getWindow().isShowing()).isFalse();
                return null;
            });
        }
    }

    @Test
    void polishSketchInspectorFitsLongActionsAtMinimumWidth() throws Exception {
        rectangleDraft(60, 40, 0);
        click("sketch-tool-select");
        sketchReference(sketchGeometry().entities().getFirst().id());
        fx(() -> {
            var inspector = (ScrollPane) node(".sketch-inspector");
            inspector.setPrefWidth(inspector.getMinWidth());
            inspector.setVvalue(0);
            return null;
        });
        fx(() -> {
            var inspector = (ScrollPane) node(".sketch-inspector");
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var action = (Button) node("#sketch-all-profile");
            assertThat(action.isWrapText()).isTrue();
            var viewport = inspector.lookup(".viewport");
            double right = viewport.localToScene(viewport.getLayoutBounds()).getMaxX();
            for (var id : List.of(
                    "sketch-clear-selection", "sketch-select-ref", "sketch-dimension-value", "sketch-all-profile")) {
                var control = node("#" + id);
                assertThat(control.localToScene(control.getLayoutBounds()).getMaxX())
                        .as(id)
                        .isLessThanOrEqualTo(right);
            }
            assertThat(((javafx.scene.text.Text) action.lookup(".text")).getText())
                    .isEqualTo(action.getText());
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-inspector-pl.png"));
            inspector.setVvalue(inspector.getVmax());
            return null;
        });
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-geometry-actions-pl.png"));
            return null;
        });
        click("constraint-cancel");
    }

    @Test
    void polishWorkbenchDialogsSketchPrintingAndLanguagePreferenceUseRealControls() throws Exception {
        ready();
        // One translated dialog wiring check; message/resource matrices live in UiTextTest.
        click("about");
        waitForAbout("Dostępna nowa wersja: 1.6.1");
        assertThat(fx(() -> ((Label) node("#about-version")).getText())).isEqualTo("Wersja " + Version.version());
        assertThat(fx(() -> ((Hyperlink) node("#about-updates")).getText())).isEqualTo("Otwórz aktualizator…");
        assertThat(fx(() -> ((Hyperlink) node("#about-license"))
                        .getTooltip()
                        .getText()
                        .contains("licencję")))
                .isTrue();
        click("about-close");
        ready();
        click("keyboard-shortcuts");
        assertThat(fx(() -> node("#keyboard-shortcuts-list"))).isNotNull();
        assertThat(fx(() -> node("#keyboard-shortcuts-list").lookupAll(".label").stream()
                        .filter(Label.class::isInstance)
                        .map(Label.class::cast)
                        .anyMatch(label -> label.getText().equals("PROJEKTOWANIE 3D"))))
                .isTrue();
        closeShortcutHelp();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        text("sketch-point-x", "=$missing");
        assertThat(completionNames()).isEqualTo(List.of());
        assertThat(fx(() -> ((Label) ((ListView<?>) node("#formula-suggestions")).getPlaceholder()).getText()))
                .isEqualTo("Brak pasujących parametrów");
        key(KeyCode.ESCAPE);
        assertNoCompletion();
        assertThat(fx(() -> node("#sketch-point-x")))
                .as("Escape closes suggestions before the tool")
                .isNotNull();
        click("constraint-cancel");
        assertThat(fx(() -> command(workbench, "save").getText())).isEqualTo("Zapisz");
        assertButtonDescriptions();
        assertThat(fx(() -> node("#view-cube-top").getAccessibleText())).isEqualTo("Widok: Góra");
        choice("appearance", 1);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertButtonDescriptions();
        assertThat(fx(() -> ((Button) node("#sketch-tool-rectangle")).getText()))
                .isEqualTo("Prostokąt");
        assertShortcutCaption("sketch-tool-rectangle", "Prostokąt", "r");
        assertShortcutCaption("sketch-tool-circle", "Okrąg (C)", "C");
        assertShortcutCaption("sketch-tool-arc", "Łuk (A)", "A");
        saveShortcutLabels("pl-light");
        assertThat(fx(() -> ((Button) node("#constraint-finish")).getText())).isEqualTo("Zakończ szkic");
        assertThat(fx(() -> ((Button) node("#constraint-alignment"))
                        .getTooltip()
                        .getText()
                        .contains("Wybierz linię")))
                .isTrue();
        click("sketch-create-type");
        text("sketch-type-search", "Elipsa");
        assertThat(fx(() -> ((ListView<?>) node("#sketch-type-results")).getItems()))
                .isEqualTo(List.of(SketchTools.Tool.ELLIPSE));
        assertThat(fx(() -> node("#sketch-type-results").lookupAll(".list-cell").stream()
                        .filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast)
                        .anyMatch(cell -> "Elipsa".equals(cell.getText()))))
                .isTrue();
        key(KeyCode.ENTER);
        click("constraint-cancel");
        click("parameters");
        assertThat(fx(() -> ((Button) node("#parameters-apply")).getText())).isEqualTo("Zastosuj");
        assertButtonDescriptions();
        click("parameters-cancel");
        rectangle(0);
        click("extrude");
        text("extrude-distance", "=1+2/3");
        assertThat(fx(() ->
                        ((TextField) node("#extrude-distance")).getPromptText().startsWith("Liczba")))
                .isTrue();
        assertThat(fx(() -> ((TextField) node("#extrude-distance"))
                        .getTooltip()
                        .getText()
                        .startsWith("ƒx  Wynik:")))
                .isTrue();
        click("commit-extrusion");
        ready();
        var part = document();
        Path file = directory.resolve("polish-model.vxb");
        save(file);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(document()).isEqualTo(part);
        click("export");
        assertThat(fx(() -> ((Button) node("#export-confirm")).getText())).isEqualTo("Eksportuj");
        chooseExporter("3mf");
        assertThat(fx(() -> ((Label) node("#export-notification-message")).getText()))
                .contains("Slicer");
        click("export");
        chooseExporter("gcode");
        assertThat(fx(() -> ((Label) node("#export-notification-message")).getText()))
                .contains("G-code");
        click("export");
        chooseExporter("stl");
        assertThat(fx(() -> ((TextField) node("#export-path")).getText()))
                .isEqualTo(file.resolveSibling("polish-model.stl").toString());
        assertPathRowLabels("export-path");
        assertThat(fx(() -> ((ComboBox<?>) node("#export-space")).getValue())).isEqualTo("DESIGN");
        key(KeyCode.ESCAPE);
        click("workspace-print");
        click("print-tab-supports");
        assertThat(fx(() -> ((CheckBox) node("#print-auto-supports")).getText()))
                .isEqualTo("Podpory automatyczne");
        click("workspace-design");
        for (int palette : new int[] {1, 2}) {
            choice("appearance", palette);
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "polish-" + (palette == 1 ? "light" : "dark") + ".png"));
                return null;
            });
        }
        click("language");
        int englishIndex =
                fx(() -> ((ComboBox<?>) node("#language-choice")).getItems().indexOf("en-EN"));
        assertThat(englishIndex)
                .as("English is available in the language selector")
                .isNotNegative();
        choice("language-choice", englishIndex);
        click("language-save");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!fx(() -> ((Label) node("#language-status")).getText().startsWith("Zapisano"))) {
            assertThat(System.nanoTime() < deadline)
                    .as("Language preference saved")
                    .isTrue();
            Thread.sleep(30);
        }
        assertThat(configuration.readUserConfig("language").orElse("")).isEqualTo("en-EN");
        assertThat(configuration.readUserConfig("external.setting").orElse("")).isEqualTo("preserve me");
        click("language-close");
        assertThat(document()).isEqualTo(part);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        assertThat(fx(() -> command(workbench, "save").getText())).isEqualTo("Zapisz");
        assertButtonDescriptions();
        // A new window reads the saved preference; the existing one retains its own catalog.
        fx(() -> {
            var reopenedStage = new Stage();
            var reopened = Workbench.create(
                    reopenedStage,
                    directory.resolve("plugins with spaces"),
                    new dev.voxelbrew.util.di.ApplicationModule(
                            configuration, updates::service, startupTranslations(configuration, CONFIG_FILE_NAME)),
                    new dev.voxelbrew.gui.FileIoModule());
            try {
                reopenedStage.setScene(reopened.createScene(964, 648));
                reopenedStage.show();
                assertThat(command(reopened, "save").getText()).isEqualTo("Save");
            } finally {
                reopened.close();
                reopenedStage.hide();
            }
            return null;
        });
    }

    @Test
    void serviceScopesIsolateWindowsPreferencesAndWorkerLifetimes() throws Exception {
        fx(() -> {
            String fileName = "isolated.properties";
            var config = new UserConfigServiceImpl(directory, fileName);
            config.saveUserConfig("language", "pl");
            config.saveUserConfig("appearance", "DARK");
            var secondStage = new Stage();
            var graph = GuiComponent.factory()
                    .create(
                            secondStage,
                            directory.resolve("isolated plugins"),
                            new dev.voxelbrew.util.di.ApplicationModule(
                                    config,
                                    () -> {
                                        throw new AssertionError("Startup must not create an updater");
                                    },
                                    startupTranslations(config, fileName)),
                            new dev.voxelbrew.gui.FileIoModule());
            var second = graph.workbench();
            try {
                secondStage.setScene(second.createScene(964, 648));
                secondStage.show();
                assertThat(graph.workbench()).isSameAs(second);
                assertThat(second.controller()).isNotSameAs(workbench.controller());
                assertThat(second.controller().snapshot().document())
                        .isNotSameAs(workbench.controller().snapshot().document());
                assertThat(second.controller().snapshot().document().uuidGenerator())
                        .isNotSameAs(
                                workbench.controller().snapshot().document().uuidGenerator());
                assertThat(command(second, "save").getText())
                        .isEqualTo(TranslationCatalogs.forLocale(Locale.forLanguageTag("pl"), directory)
                                .tryTranslate("action.save")
                                .orElseThrow());
                assertThat(second.getStyleClass().contains("dark")).isTrue();
                second.close();
                second.close();
                var resources = graph.resources();
                assertThat(List.of(
                                        resources.rebuild,
                                        resources.files,
                                        resources.slicing,
                                        resources.validation,
                                        resources.appearance)
                                .stream()
                                .allMatch(ExecutorService::isShutdown))
                        .isTrue();
                workbench.controller().newDocument();
                assertThat(workbench.controller().ioBusy()).isFalse();
            } finally {
                second.close();
                secondStage.hide();
            }
            return null;
        });
        ready();
    }

    @Test
    void openProjectStartsInDefaultSaveFolder() throws Exception {
        ready();
        click("open");
        assertThat(fx(() -> ((FormulaField) node("#file-path")).getText()))
                .isEqualTo(FileDialog.projectsFolder().resolve("Untitled.vxb").toString());
        key(KeyCode.ESCAPE);
    }

    @Test
    void standaloneProjectPickerReturnsTheSelectedPathAndClosesOnCancel() throws Exception {
        ready();
        Path design = directory.resolve("Pièce 本.vxb");
        var translations = new TranslationServiceImpl();
        assertThat(useStandaloneProjectPicker(
                        translations, pane -> ((Button) pane.lookupButton(ButtonType.CANCEL)).fire()))
                .isEmpty();
        assertThat(useStandaloneProjectPicker(translations, pane -> {
                    ((FormulaField) pane.lookup("#file-path")).setText(design.toString());
                    ((Button) pane.lookup("#file-confirm")).fire();
                }))
                .contains(design);
        assertThat(fx(() ->
                        Window.getWindows().stream().filter(Window::isShowing).toList()))
                .containsExactly(stage);
    }

    private Optional<Path> useStandaloneProjectPicker(
            TranslationService translations, java.util.function.Consumer<DialogPane> interact) throws Exception {
        var pick = new FutureTask<>(() -> FileDialog.chooseProject(translations, List.of()));
        Platform.runLater(pick);
        fx(() -> {
            var pane = Window.getWindows().stream()
                    .filter(Window::isShowing)
                    .map(window -> window.getScene().getRoot())
                    .filter(DialogPane.class::isInstance)
                    .map(DialogPane.class::cast)
                    .findFirst()
                    .orElseThrow();
            interact.accept(pane);
            return null;
        });
        return pick.get(20, TimeUnit.SECONDS);
    }

    @Test
    void recentMenuReopensSavedDocument() throws Exception {
        ready();
        openPrepared("plate-5mm.vxb");
        Path saved = directory.resolve("recent design.vxb");
        save(saved);
        var savedDocument = document();
        click("menu-file");
        fx(() -> {
            var recent = (Menu) command(workbench, "menu-open-recent");
            recent.show();
            assertThat(recent.getItems().getFirst().getText()).isEqualTo(saved.toString());
            var first = recent.getItems().getFirst();
            recent.hide();
            Platform.runLater(first::fire);
            return null;
        });
        assertThat(fx(() -> ((Button) node("#project-window-current")).isDefaultButton()))
                .isTrue();
        assertThat(fx(() -> {
                    var button = (Button) node("#project-window-current");
                    button.applyCss();
                    assertThat(button.getTextFill()).isEqualTo(javafx.scene.paint.Color.WHITE);
                    assertThat(button.getFont().getStyle()).containsIgnoringCase("bold");
                    Screenshot.save(
                            stage.getScene(),
                            Path.of(System.getProperty("voxelbrew.ui.artifacts"), "default-project-window.png"));
                    return button.getBackground().getFills().getLast().getFill();
                }))
                .isIn(javafx.scene.paint.Color.web("#6555ce"), javafx.scene.paint.Color.web("#7866de"));
        key(KeyCode.ENTER);
        ready();
        assertThat(document()).isEqualTo(savedDocument);
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(saved);
        Path second = directory.resolve("second recent.vxb");
        Path third = directory.resolve("third recent.vxb");
        save(second);
        save(third);
        shortcut(KeyCode.N, false);
        ready();
        assertThat(document().features()).isEmpty();
        click("open");
        assertThat(fx(() -> ((Hyperlink) node("#file-recent-0")).getText())).isEqualTo(third.toString());
        assertThat(fx(() -> ((Hyperlink) node("#file-recent-1")).getText())).isEqualTo(second.toString());
        assertThat(fx(() -> ((Hyperlink) node("#file-recent-2")).getText())).isEqualTo(saved.toString());
        assertThat(fx(() -> ((javafx.scene.layout.VBox) node("#file-recent-projects"))
                        .getChildren()
                        .size()))
                .isEqualTo(4);
        click("file-recent-2");
        ready();
        assertThat(document()).isEqualTo(savedDocument);
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(saved);
    }

    @Test
    void menusDescribeActionsAndProtectModalEditing() throws Exception {
        var artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        ready();
        assertButtonDescriptions();
        assertThat(fx(() -> workbench.lookup("#modeling-toolbar").lookup("#save")))
                .isNull();
        click("menu-file");
        assertThat(fx(() -> command(workbench, "save").getText())).isEqualTo("Save");
        assertThat(fx(() -> command(workbench, "save-as").getAccelerator())).isNotNull();
        assertThat(fx(() -> node("#save").getAccessibleHelp()))
                .as("Menu description is attached to the popup node")
                .isNotNull();
        fx(() -> {
            var bounds = node("#save").localToScreen(node("#save").getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!fx(() -> Window.getWindows().stream()
                        .anyMatch(window -> window instanceof Tooltip tip
                                && tip.isShowing()
                                && tip.getText().contains("features and parameters")))
                && System.nanoTime() < deadline) {
            Thread.sleep(40);
        }
        assertThat(fx(() -> Window.getWindows().stream()
                        .anyMatch(window -> window instanceof Tooltip tip
                                && tip.isShowing()
                                && tip.getText().contains("features and parameters"))))
                .as("Save description is a real hover popup")
                .isTrue();
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("workbench-menu-light.png"));
            for (var window : Window.getWindows()) {
                if (window instanceof Tooltip && window.isShowing()) {
                    Screenshot.save(window.getScene(), artifacts.resolve("save-tooltip.png"));
                }
            }
            return null;
        });
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> ((MenuBar) workbench.getScene().lookup("#main-menu"))
                        .getMenus()
                        .getFirst()
                        .isShowing()))
                .isFalse();
        String documentId = document().id();
        click("save-as");
        assertButtonDescriptions();
        assertThat(fx(() -> command(workbench, "new").isDisable()))
                .as("Document commands are disabled behind a modal dialog")
                .isTrue();
        shortcut(KeyCode.N, false);
        assertThat(document().id()).isEqualTo(documentId);
        assertThat(fx(() -> node("#file-path"))).isNotNull();
        key(KeyCode.ESCAPE);
        hoverHelp("constrained-sketch");
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() -> node("#sketch-editor")))
                .as("Help must not consume the modeling click")
                .isNotNull();
        click("constraint-cancel");
        hoverHelp("menu-file");
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() -> node("#sketch-editor")))
                .as("Menu help must not cover a neighboring action")
                .isNotNull();
        click("constraint-cancel");
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertButtonDescriptions();
        click("constraint-cancel");
        openPrepared("plate-5mm.vxb");
        save(directory.resolve("help-workspace.vxb"));
        click("workspace-print");
        for (String tab : List.of("placement", "process", "supports", "job")) {
            click("print-tab-" + tab);
            assertButtonDescriptions();
        }
        click("workspace-design");
        choice("appearance", 2);
        assertButtonDescriptions();
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("workbench-dark.png"));
            return null;
        });
        click("menu-file");
        fx(() -> {
            var popup = node("#save").getScene();
            assertThat(popup.getRoot().getStyleClass().contains("dark")).isTrue();
            Screenshot.save(popup, artifacts.resolve("file-menu-dark.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
    }

    private void assertButtonDescriptions() throws Exception {
        fx(() -> {
            for (var node : stage.getScene().getRoot().lookupAll("*")) {
                if (node instanceof ButtonBase button && button.isVisible()) {
                    assertThat(button.getAccessibleHelp())
                            .as("Missing description: " + button.getId() + " " + button.getText())
                            .isNotNull();
                    assertThat(button.getAccessibleHelp().isBlank()).isFalse();
                    assertThat(button.getTooltip() != null
                                    || button.getProperties().containsKey(UiHelp.class))
                            .as("Missing popup: " + button.getId())
                            .isTrue();
                }
            }
            return null;
        });
    }

    private void awaitPrinterControl(String selector) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (fx(() -> {
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                return stage.getScene().getRoot().lookup(selector) != null;
            })) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Missing printer control " + selector);
    }

    private Node node(String selector) {
        var windows = new ArrayList<>(Window.getWindows());
        Collections.reverse(windows);
        for (var window : windows) {
            if (window.isShowing() && window.getScene() != null) {
                for (var node : window.getScene().getRoot().lookupAll(selector)) {
                    if (treeVisible(node)) {
                        return node;
                    }
                }
            }
        }
        // Save As uses the exporter dialog; Open still uses the editable-design dialog.
        if (selector.equals("#file-path")) return node("#export-path");
        if (selector.equals("#file-confirm")) return node("#export-confirm");
        throw new AssertionError("Missing control " + selector);
    }

    private void chooseCurrentProjectWindow() throws Exception {
        if (fx(() -> {
            try {
                node("#project-window-current");
                return true;
            } catch (AssertionError missing) {
                return false;
            }
        })) {
            click("project-window-current");
        }
    }

    private void click(String id) throws Exception {
        if (id.equals("undo") || id.equals("redo")) {
            click("menu-edit");
            click("menu-" + id);
            return;
        }
        String menu = switch (id) {
            case "extrude",
                    "loft",
                    "cut",
                    "fillet",
                    "chamfer",
                    "shell",
                    "split-body",
                    "join-bodies-command",
                    "body-rectangular",
                    "body-circular",
                    "body-mirror" -> "operations-menu";
            case "new", "open", "import", "save", "save-as", "export", "exit" -> "menu-file";
            case "language", "updates", "about", "keyboard-shortcuts" -> "menu-settings";
            case "appearance", "menu-fit" -> "menu-view";
            default -> null;
        };
        if (menu != null) click(menu);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!fx(() -> {
                    try {
                        node("#" + id);
                        return true;
                    } catch (AssertionError missing) {
                        return false;
                    }
                })
                && System.nanoTime() < deadline) {
            Thread.sleep(40);
        }
        var window = fx(() -> node("#" + id).getScene().getWindow());
        if (window instanceof ContextMenu) {
            // Native popup coordinates can belong to a different DPI monitor in Windows Robot.
            // Navigate the visible popup with real keys and observe focus before accepting it.
            var item = fx(() -> node("#" + id));
            assertThat(fx(item::isDisabled)).as(id + " is disabled").isFalse();
            for (int step = 0; step < 100 && !fx(item::isFocused); step++) key(KeyCode.DOWN);
            assertThat(fx(item::isFocused))
                    .as("Native menu selection reached " + id)
                    .isTrue();
            key(KeyCode.ENTER);
            Thread.sleep(180);
            if (id.equals("new")) chooseCurrentProjectWindow();
            return;
        }
        if (!(window instanceof javafx.stage.PopupWindow)) focus(window);
        reveal(id);
        fx(() -> {
            window.getScene().getRoot().applyCss();
            window.getScene().getRoot().layout();
            var node = node("#" + id);
            assertThat(node.isDisabled()).as(id + " is disabled").isFalse();
            var hitTarget = node instanceof CheckBox ? node.lookup(".box") : node;
            var bounds = hitTarget.localToScreen(hitTarget.getBoundsInLocal());
            assertThat(bounds).isNotNull();
            assertThat(bounds.getCenterY() < window.getY() + window.getHeight())
                    .as("Control outside window: " + id)
                    .isTrue();
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return null;
        });
        Thread.sleep(120);
        var target = fx(() -> node("#" + id));
        // Native menu rows may act on hover and redirect input into their submenu popup.
        int expected = target instanceof ButtonBase ? 1 : 0;
        var pressed = new CountDownLatch(expected);
        // Native menu popups can receive the release after the button receives the press.
        var released = new CountDownLatch(target instanceof MenuButton ? 0 : expected);
        boolean[] releaseSent = {false};
        EventHandler<MouseEvent> onPress = e -> pressed.countDown();
        EventHandler<MouseEvent> onRelease = e -> released.countDown();
        boolean pressDelivered = false;
        fx(() -> {
            target.addEventFilter(MouseEvent.MOUSE_PRESSED, onPress);
            target.addEventFilter(MouseEvent.MOUSE_RELEASED, onRelease);
            return null;
        });
        try {
            // Robot queues native input. Wait for delivery rather than assuming the OS and
            // renderer will process each event within a fixed delay; never replay a click.
            fx(() -> {
                var hitTarget = target instanceof CheckBox ? target.lookup(".box") : target;
                var bounds = hitTarget.localToScreen(hitTarget.getBoundsInLocal());
                robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
                robot.mousePress(MouseButton.PRIMARY);
                return null;
            });
            pressDelivered = pressed.await(3, TimeUnit.SECONDS);
            if (pressDelivered) {
                Thread.sleep(60);
                fx(() -> {
                    robot.mouseRelease(MouseButton.PRIMARY);
                    releaseSent[0] = true;
                    return null;
                });
                assertThat(released.await(3, TimeUnit.SECONDS))
                        .as("Mouse release reached " + id)
                        .isTrue();
            }
        } finally {
            fx(() -> {
                if (!releaseSent[0]) robot.mouseRelease(MouseButton.PRIMARY);
                target.removeEventFilter(MouseEvent.MOUSE_PRESSED, onPress);
                target.removeEventFilter(MouseEvent.MOUSE_RELEASED, onRelease);
                return null;
            });
        }
        if (!pressDelivered) {
            if (id.startsWith("menu-") && target instanceof MenuButton menuButton) {
                fx(() -> {
                    menuButton.show();
                    return null;
                });
            } else {
                fail("Mouse press reached " + id);
            }
        }
        Thread.sleep(180);
        if (id.equals("file-confirm") || id.equals("new")) chooseCurrentProjectWindow();
    }

    private void hoverHelp(String id) throws Exception {
        var control = fx(() -> (Control) node("#" + id));
        fx(() -> {
            var bounds = control.localToScreen(control.getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!fx(() -> control.getTooltip().isShowing()) && System.nanoTime() < deadline) Thread.sleep(40);
        assertThat(fx(() -> control.getTooltip().isShowing()))
                .as("Hover help for " + id)
                .isTrue();
    }

    private void reveal(String id) throws Exception {
        for (int attempt = 0; attempt < 20; attempt++) {
            boolean visibleTarget = fx(() -> {
                var target = node("#" + id);
                target.getScene().getRoot().applyCss();
                target.getScene().getRoot().layout();
                var bounds = target.localToScreen(target.getBoundsInLocal());
                for (var parent = target.getParent(); parent != null; parent = parent.getParent()) {
                    if (!(parent instanceof ScrollPane scroll)) continue;
                    var viewport = scroll.lookup(".viewport");
                    var visible = viewport.localToScreen(viewport.getLayoutBounds());
                    // Leave room for focus scrolling between the native press and release.
                    // A combo flush with the inspector edge can move out from under the pointer.
                    double margin = target instanceof ComboBox<?> ? bounds.getHeight() : 0;
                    if (bounds.getMinY() >= visible.getMinY() + margin
                            && bounds.getMaxY() <= visible.getMaxY() - margin) continue;
                    if (bounds.getHeight() > visible.getHeight()
                            && bounds.getCenterY() >= visible.getMinY()
                            && bounds.getCenterY() <= visible.getMaxY()) continue;
                    double overflow = scroll.getContent().getLayoutBounds().getHeight() - visible.getHeight();
                    if (overflow <= 0) continue;
                    double delta = (bounds.getCenterY() - visible.getCenterY()) / overflow;
                    double next = Math.clamp(
                            scroll.getVvalue() + delta * (scroll.getVmax() - scroll.getVmin()),
                            scroll.getVmin(),
                            scroll.getVmax());
                    if (next == scroll.getVvalue()) continue;
                    scroll.setVvalue(next);
                    return false;
                }
                return true;
            });
            if (visibleTarget) return;
            Thread.sleep(50);
        }
        fail("Could not scroll control into view: " + id);
    }

    private void focus(Window window) throws Exception {
        if (!fx(window::isFocused)) {
            fx(() -> {
                if (window instanceof Stage target) target.toFront();
                window.requestFocus();
                return null;
            });
            Thread.sleep(200);
            if (!fx(window::isFocused)) {
                fx(() -> {
                    var point = window.getScene().getRoot().localToScreen(20, 20);
                    robot.mouseMove(point);
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                Thread.sleep(150);
                fx(() -> {
                    window.requestFocus();
                    return null;
                });
                Thread.sleep(200);
            }
        }
    }

    private void key(KeyCode code) throws Exception {
        fx(() -> {
            robot.keyType(code);
            return null;
        });
        Thread.sleep(100);
    }

    private void openShortcutHelp() throws Exception {
        focus(stage);
        if (fx(() -> stage.getScene().lookup("#sketch-editor") == null)) click("keyboard-shortcuts");
        else {
            key(KeyCode.F1);
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!fx(() -> node("#keyboard-shortcuts-close").isFocused()) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(fx(() -> node("#keyboard-shortcuts-close").isFocused()))
                .as("The shortcut reference gives its Close button keyboard focus")
                .isTrue();
    }

    private void closeShortcutHelp() throws Exception {
        key(KeyCode.ESCAPE);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (fx(() -> stage.getScene().lookup("#keyboard-shortcuts-list") != null) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(fx(() -> stage.getScene().lookup("#keyboard-shortcuts-list")))
                .as("One Escape closes the shortcut reference")
                .isNull();
    }

    private void shortcut(KeyCode code, boolean shift) throws Exception {
        KeyCode modifier = System.getProperty("os.name").startsWith("Mac") ? KeyCode.META : KeyCode.CONTROL;
        focus(stage);
        assertThat(fx(stage::isFocused)).as("Window focus before shortcut").isTrue();
        fx(() -> {
            robot.keyPress(modifier);
            return null;
        });
        Thread.sleep(60);
        if (shift) {
            fx(() -> {
                robot.keyPress(KeyCode.SHIFT);
                return null;
            });
            Thread.sleep(60);
        }
        key(code);
        if (shift) {
            fx(() -> {
                robot.keyRelease(KeyCode.SHIFT);
                return null;
            });
            Thread.sleep(60);
        }
        fx(() -> {
            robot.keyRelease(modifier);
            return null;
        });
        Thread.sleep(250);
        if (code == KeyCode.N) chooseCurrentProjectWindow();
    }

    private void text(String id, String value) throws Exception {
        click(id);
        var target = fx(() -> (TextField) node("#" + id));
        for (int attempt = 0; attempt < 2 && !fx(target::isFocused); attempt++) {
            Thread.sleep(250);
            click(id);
        }
        assertThat(fx(target::isFocused)).as("Focused field: " + id).isTrue();
        int length = fx(target::getLength);
        key(KeyCode.HOME);
        assertThat(fx(() -> node("#" + id))).as("Stable inspector field: " + id).isSameAs(target);
        assertThat(fx(target::getCaretPosition)).as("Home key: " + id).isEqualTo(0);
        for (int i = 0; i < length; i++) {
            fx(() -> {
                robot.keyType(KeyCode.DELETE);
                return null;
            });
            Thread.sleep(20);
        }
        Thread.sleep(150);
        assertThat(fx(() -> ((TextField) node("#" + id)).getText()))
                .as("Robot field clearing: " + id)
                .isEqualTo("");
        var entered = new StringBuilder();
        for (char c : value.toCharArray()) {
            fx(() -> {
                boolean shift = Character.isUpperCase(c) || ":_~+$%\"()*^".indexOf(c) >= 0;
                KeyCode code;
                if (Character.isLetter(c)) code = KeyCode.valueOf(Character.toString(Character.toUpperCase(c)));
                else if (Character.isDigit(c)) {
                    code = KeyCode.valueOf("DIGIT" + c);
                } else {
                    code = switch (c) {
                        case '.' -> KeyCode.PERIOD;
                        case '-', '_' -> KeyCode.MINUS;
                        case '/' -> KeyCode.SLASH;
                        case '\\' -> KeyCode.BACK_SLASH;
                        case ':' -> KeyCode.SEMICOLON;
                        case '`', '~' -> KeyCode.BACK_QUOTE;
                        case ' ' -> KeyCode.SPACE;
                        case '=', '+' -> KeyCode.EQUALS;
                        case '$' -> KeyCode.DIGIT4;
                        case '%' -> KeyCode.DIGIT5;
                        case '"' -> KeyCode.QUOTE;
                        case '(' -> KeyCode.DIGIT9;
                        case ')' -> KeyCode.DIGIT0;
                        case '*' -> KeyCode.DIGIT8;
                        case '^' -> KeyCode.DIGIT6;
                        case ',' -> KeyCode.COMMA;
                        default -> throw new IllegalArgumentException("Unsupported test character " + c);
                    };
                }
                if (shift) robot.keyPress(KeyCode.SHIFT);
                robot.keyType(code);
                if (shift) robot.keyRelease(KeyCode.SHIFT);
                return null;
            });
            entered.append(c);
            // Some layouts compose these keys with the next character. Verify the combined
            // prefix after that keystroke; the final field value is always checked exactly.
            if ("~`^".indexOf(c) >= 0) {
                Thread.sleep(30);
                continue;
            }
            String expected = entered.toString();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!expected.equals(fx(target::getText)) && System.nanoTime() < deadline) Thread.sleep(10);
            String actualText = fx(target::getText);
            assertThat(actualText).as("Delivered keyboard input: " + id).isEqualTo(expected);
        }
        Thread.sleep(120);
        assertThat(fx(() -> ((TextField) node("#" + id)).getText()))
                .as("Robot text entry: " + id)
                .isEqualTo(value);
        if (Set.of("file-path", "import-path", "export-path").contains(id)) assertPathRowLabels(id);
    }

    private void assertPathRowLabels(String fieldId) throws Exception {
        fx(() -> {
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var field = (TextField) node("#" + fieldId);
            var browse = (Button) node("#file-browse");
            var row = browse.getParent();
            // Use control layout bounds rather than shadows for the overlap check.
            var fieldBounds = field.localToParent(field.getLayoutBounds());
            var buttonBounds = browse.localToParent(browse.getLayoutBounds());
            assertThat(browse.getWidth() > 0).isTrue();
            assertThat(fieldBounds.getMaxX() <= buttonBounds.getMinX())
                    .as("Path field must not overlap Browse")
                    .isTrue();
            Node panel = row;
            while (!panel.getStyleClass().contains("dialog-overlay")) panel = panel.getParent();
            for (var control : panel.lookupAll(".button")) {
                // Formula skin help may scroll out of view; check translated dialog actions.
                if (control instanceof Button button
                        && !button.getText().isEmpty()
                        && !button.getStyleClass().contains("formula-help")) {
                    assertThat(button.lookup(".text")).isInstanceOf(javafx.scene.text.Text.class);
                    var rendered = (javafx.scene.text.Text) button.lookup(".text");
                    assertThat(rendered.getText())
                            .as("The full translated button label must be displayed: " + button.getId())
                            .isEqualTo(button.getText());
                    var textBounds = rendered.localToScene(rendered.getLayoutBounds());
                    boolean scrollable = false;
                    for (var parent = button.getParent(); parent != panel; parent = parent.getParent()) {
                        if (parent instanceof ScrollPane scroll) {
                            scrollable = true;
                            var viewport = scroll.lookup(".viewport");
                            var viewportBounds = viewport.localToScene(viewport.getLayoutBounds());
                            // Forms may scroll vertically; labels must still fit horizontally.
                            assertThat(textBounds.getMinX() >= viewportBounds.getMinX()
                                            && textBounds.getMaxX() <= viewportBounds.getMaxX())
                                    .as("Button label must not be clipped horizontally: " + button.getId())
                                    .isTrue();
                        }
                    }
                    if (!scrollable) {
                        assertThat(panel.localToScene(panel.getLayoutBounds()).contains(textBounds))
                                .as("Button label must stay visible inside the dialog: " + button.getId())
                                .isTrue();
                    }
                }
            }
            Screenshot.save(
                    stage.getScene(),
                    Path.of(
                            System.getProperty("voxelbrew.ui.artifacts"),
                            "dialog-"
                                    + fieldId
                                    + "-"
                                    + (browse.getText().startsWith("Browse") ? "en" : "pl")
                                    + ".png"));
            return null;
        });
    }

    private void standardView(int index) throws Exception {
        click("menu-view");
        click("view-"
                + List.of("isometric", "top", "front", "right", "back", "left", "bottom")
                        .get(index));
    }

    private void chooseExporter(String id) throws Exception {
        int index = fx(() -> {
            var choices = ((ComboBox<?>) node("#export-format")).getItems();
            for (int i = 0; i < choices.size(); i++) {
                if (choices.get(i) instanceof dev.voxelbrew.api.exporter.ExporterDescriptor choice
                        && choice.id().equals(id)) {
                    return i;
                }
            }
            throw new AssertionError("Missing exporter " + id);
        });
        choice("export-format", index);
        click("export-confirm");
    }

    @Test
    void exportValidationMarksAndClearsInvalidDestination() throws Exception {
        ready();
        rectangle(0);
        click("export");
        chooseExporter("json");
        assertThat(fx(() ->
                        Path.of(((TextField) node("#export-path")).getText()).getParent()))
                .isEqualTo(Path.of(System.getProperty("user.home"), "VoxelBrew"));
        text("export-path", "");
        click("export-confirm");

        assertThat(fx(() -> node("#export-path").getStyleClass().contains("export-dialog-invalid")))
                .isTrue();
        assertThat(fx(() -> node(".export-dialog-inline-error").isVisible())).isTrue();
        assertThat(fx(() -> ((Label) node(".export-dialog-inline-error")).getText()))
                .isEqualTo("Choose a destination");

        text("export-path", directory.resolve("valid.json").toString());
        assertThat(fx(() -> node("#export-path").getStyleClass().contains("export-dialog-invalid")))
                .isFalse();
        key(KeyCode.ESCAPE);
    }

    private void assertDesignRejectsMeshExport(String diagnostic) throws Exception {
        var before = document();
        assertThat(fx(() -> workbench.controller().canExport())).isFalse();
        Path target = directory.resolve("invalid-design.stl");
        click("export");
        chooseExporter("stl");
        text("export-path", target.toString());
        click("export-confirm");
        ready();
        assertThat(Files.exists(target))
                .as("Broken geometry must not produce an export")
                .isFalse();
        String error = fx(() -> ((Label) node("#status")).getText());
        assertThat(error.contains(diagnostic)).as(error).isTrue();
        assertThat(document()).isEqualTo(before);
    }

    private void choice(String id, int index) throws Exception {
        if (id.equals("appearance")) {
            click("menu-view");
            // A submenu opens on hover. Clicking it after the hover delay can close it again.
            fx(() -> {
                var item = node("#menu-appearance");
                var bounds = item.localToScreen(item.getBoundsInLocal());
                robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
                return null;
            });
            long submenuDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!fx(() -> ((Menu) command(workbench, "menu-appearance")).isShowing())
                    && System.nanoTime() < submenuDeadline) {
                Thread.sleep(25);
            }
            assertThat(fx(() -> ((Menu) command(workbench, "menu-appearance")).isShowing()))
                    .as("Appearance submenu opens on native hover")
                    .isTrue();
            click("appearance-" + List.of("system", "light", "dark").get(index));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (fx(() -> ((MenuBar) workbench.getScene().lookup("#main-menu"))
                            .getMenus().stream().anyMatch(Menu::isShowing))
                    && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            assertThat(fx(() -> ((MenuBar) workbench.getScene().lookup("#main-menu"))
                            .getMenus().stream().anyMatch(Menu::isShowing)))
                    .as("Appearance menus closed after selection")
                    .isFalse();
            assertThat(fx(() -> ((RadioMenuItem) command(
                                    workbench,
                                    "appearance-"
                                            + List.of("system", "light", "dark").get(index)))
                            .isSelected()))
                    .isTrue();
            return;
        }
        click(id);
        // The native popup can appear after a later pulse when switching workspace tabs.
        // Wait for the observed popup; do not replay the click or set its selection in code.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!fx(() -> ((ComboBox<?>) node("#" + id)).isShowing()) && System.nanoTime() < deadline) Thread.sleep(25);
        assertThat(fx(() -> ((ComboBox<?>) node("#" + id)).isShowing()))
                .as("Popup opened: " + id)
                .isTrue();
        // Popup windows can select a different DPI monitor than their owner in Windows Robot.
        // Exercise the actual opened popup through native keys, without setting selection in code.
        key(KeyCode.HOME);
        for (int row = 0; row < index; row++) key(KeyCode.DOWN);
        key(KeyCode.ENTER);
        assertThat(fx(() -> ((ComboBox<?>) node("#" + id)).getSelectionModel().getSelectedIndex()))
                .as("Combo selection: " + id)
                .isEqualTo(index);
    }

    private void awaitExtrusionTargets(String... expectedFeatures) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (fx(() -> !node("#commit-extrusion").isDisabled())) {
                var ids = fx(() -> ((ComboBox<?>) node("#extrude-target"))
                        .getItems().stream()
                                .map(item -> ((DocumentController.Body) item)
                                        .output()
                                        .featureId())
                                .toList());
                assertThat(ids).containsExactly(expectedFeatures);
                return;
            }
            Thread.sleep(25);
        }
        fail("The extrusion preview did not offer " + Arrays.toString(expectedFeatures));
    }

    private void ready() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (fx(() -> !workbench.controller().rebuilding()
                    && !workbench.controller().ioBusy())) {
                Thread.sleep(150);
                return;
            }
            Thread.sleep(25);
        }
        fail("GUI operation timed out");
    }

    private CadDocument document() throws Exception {
        return fx(() -> workbench.controller().snapshot().document());
    }

    @Test
    void aboutDetailsAndUpdateLinkInBothPalettes() throws Exception {
        assertThat(updates.requests.get())
                .as("Startup must not contact the release service")
                .isEqualTo(0);
        for (int palette : List.of(1, 2)) {
            applyUpdateTestPalette(palette);
            openUpdateMenuEntry("about");
            waitForAbout("New version available: 1.6.1");
            assertThat(fx(() -> ((Label) node("#about-version")).getText()))
                    .isEqualTo("Version " + dev.voxelbrew.util.Version.version());
            fx(() -> {
                for (String id :
                        List.of("about-check", "about-updates", "about-license", "about-notices", "about-close")) {
                    var control = (Control) node("#" + id);
                    assertThat(control.getTooltip()).as(id).isNotNull();
                    assertThat(control.getAccessibleHelp().isBlank()).as(id).isFalse();
                }
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "about-" + palette + ".png"));
                return null;
            });
            click("about-license");
            assertThat(fx(() -> ((TextArea) node("#about-legal-text"))
                            .getText()
                            .contains("GNU AFFERO GENERAL PUBLIC LICENSE")))
                    .isTrue();
            assertThat(fx(() -> ((TextArea) node("#about-legal-text")).isEditable()))
                    .isFalse();
            click("about-legal-close");
            click("about-notices");
            assertThat(fx(() -> ((TextArea) node("#about-legal-text")).getText().contains("Open CASCADE")))
                    .isTrue();
            click("about-legal-close");
            click("about-updates");
            waitForUpdate("Update available: 1.6.1");
            assertThat(fx(() -> node("#update-download").isDisabled())).isFalse();
            assertThat(updates.requests.get()).isEqualTo(palette);
            assertThat(updates.assetRequests.get()).isZero();
            click("update-cancel");
            ready();
        }
    }

    @Test
    void aboutUpdateCheckFailureRetryAndCancellation() throws Exception {
        updates.slow = true;
        openUpdateMenuEntry("about");
        waitForAbout("Checking for updates");
        // Synchronize with the server: initial HTTP-client startup can exceed five seconds on CI.
        assertThat(updates.requestReceived.await(30, TimeUnit.SECONDS))
                .as("Cancel a lookup already waiting for a response")
                .isTrue();
        assertThat(fx(() -> node("#about-check").isDisabled())).isTrue();
        click("about-close");
        assertThat(updates.lookupCancelled.await(10, TimeUnit.SECONDS)).isTrue();
        ready();
        updates.failureStatus = 503;
        updates.slow = false;
        openUpdateMenuEntry("about");
        waitForAbout("Could not check for updates");
        assertThat(fx(() -> node("#about-check").isDisabled())).isFalse();
        updates.failureStatus = 0;
        updates.current = true;
        click("about-check");
        waitForAbout("No eligible updates found.");
        updates.current = false;
        updates.development = true;
        click("about-check");
        waitForAbout("Development runs are not replaced");
        assertThat(fx(() -> ((Label) node("#about-status")).getText().startsWith("New version available: 1.6.1")))
                .isTrue();
        click("about-close");
        ready();
        updates.development = false;
        updates.majorOnly = true;
        openUpdateMenuEntry("about");
        waitForAbout("No eligible updates found.");
        click("about-updates");
        click("update-check");
        waitForUpdate("Update available: 2.0.3");
        click("update-cancel");
    }

    @Test
    void updaterContinuesPendingAboutCheckUntilItCompletes() throws Exception {
        updates.slow = true;
        openUpdateMenuEntry("about");
        assertThat(updates.requestReceived.await(30, TimeUnit.SECONDS)).isTrue();
        click("about-updates");
        assertThat(fx(() -> ((Label) node("#update-status")).getText())).contains("Checking GitHub releases");
        assertThat(fx(() -> node("#update-check").isDisabled())).isTrue();
        assertThat(fx(() -> stage.getScene().lookup("#update-download").isVisible()))
                .isFalse();
        updates.slow = false;
        waitForUpdate("Update available: 1.6.1");
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isZero();
        click("update-download");
        waitForUpdate("Verified and ready");
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isEqualTo(2);
        click("update-cancel");
    }

    @Test
    void closingUpdaterCancelsPendingAboutCheck() throws Exception {
        updates.slow = true;
        openUpdateMenuEntry("about");
        assertThat(updates.requestReceived.await(30, TimeUnit.SECONDS)).isTrue();
        click("about-updates");
        waitForUpdate("Checking GitHub releases");
        click("update-cancel");
        assertThat(updates.lookupCancelled.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isZero();
    }

    @Test
    void updaterShowsFailedAboutCheckAndAllowsRetry() throws Exception {
        updates.failureStatus = 503;
        openUpdateMenuEntry("about");
        waitForAbout("Could not check for updates");
        click("about-updates");
        assertThat(fx(() -> ((Label) node("#update-status")).getText())).contains("Update failed", "HTTP 503");
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isZero();
        updates.failureStatus = 0;
        click("update-check");
        waitForUpdate("Update available: 1.6.1");
        assertThat(updates.requests.get()).isEqualTo(2);
        assertThat(updates.assetRequests.get()).isZero();
        click("update-cancel");
    }

    private void waitForAbout(String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!fx(() -> ((Label) node("#about-status")).getText().contains(message)) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(fx(() -> ((Label) node("#about-status")).getText().contains(message)))
                .as(message)
                .isTrue();
    }

    @Test
    void polishStartupUpdatePromptUsesWorkbenchPaletteAndActions() throws Exception {
        var translations = startupTranslations(configuration, CONFIG_FILE_NAME);
        var version = ReleaseVersion.release("1.1.0");
        for (int palette : List.of(1, 2)) {
            applyUpdateTestPalette(palette);
            var prompt = new FutureTask<>(
                    () -> UpdateDialog.showAvailable(stage, translations, ReleaseVersion.release("1.0.0"), version));
            Platform.runLater(prompt);
            fx(() -> {
                var overlay = stage.getScene().lookup(".dialog-overlay");
                assertThat(overlay).isNotNull();
                assertThat(overlay.lookupAll(".label").stream().map(label -> ((Label) label).getText()))
                        .anyMatch(text -> text.startsWith("Dostępna aktualizacja:") && text.endsWith(" → 1.1.0"));
                assertThat(((Button) overlay.lookup("#update-prompt-download")).getText())
                        .isEqualTo("Pobierz");
                assertThat(((Button) overlay.lookup("#update-prompt-cancel")).getText())
                        .isEqualTo("Anuluj");
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "update-startup-" + palette + ".png"));
                return null;
            });
            boolean download = palette == 2;
            click(download ? "update-prompt-download" : "update-prompt-cancel");
            assertThat(prompt.get(20, TimeUnit.SECONDS)).isEqualTo(download);
            assertThat(fx(() -> stage.getScene().lookup(".dialog-overlay"))).isNull();
        }
    }

    @Test
    void polishStartupPromptOpensUpdaterWithDetectedRelease() throws Exception {
        var translations = startupTranslations(configuration, CONFIG_FILE_NAME);
        fx(() -> {
            var application =
                    new dev.voxelbrew.util.di.ApplicationModule(configuration, updates::service, translations);
            WorkbenchApplication.checkForUpdates(stage, workbench, application);
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (fx(() -> stage.getScene().lookup("#update-prompt-download")) == null && System.nanoTime() < deadline) {
            Thread.sleep(30);
        }
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isZero();
        click("update-prompt-download");
        assertThat(fx(() -> ((Label) node("#update-status")).getText())).isEqualTo("Dostępna aktualizacja: 1.6.1");
        assertThat(fx(() -> ((Button) node("#update-download")).getText())).isEqualTo("Pobierz");
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isZero();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "update-startup-result-pl.png"));
            return null;
        });
        click("update-download");
        waitForUpdate(translations.translate("update.ready"));
        assertThat(updates.requests.get()).isOne();
        assertThat(updates.assetRequests.get()).isEqualTo(2);
        click("update-cancel");
    }

    @Test
    void polishUpdateCheckShowsLocalizedCurrentRelease() throws Exception {
        updates.current = true;
        updates.development = true;
        openUpdateMenuEntry("updates");
        click("update-check");
        waitForUpdate("Nie znaleziono aktualizacji pasujących do ustawień.");
        waitForUpdate("Instalacja aktualizacji wymaga opublikowanego pakietu aplikacji.");
        fx(() -> {
            Screenshot.save(
                    node("#update-status").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "update-current-pl.png"));
            return null;
        });
        click("update-cancel");
    }

    @Test
    void polishUpdateChoicesShowLabelsInBothPalettesAndSaveTheNotificationLevel() throws Exception {
        for (int palette : List.of(1, 2)) {
            applyUpdateTestPalette(palette);
            openUpdateMenuEntry("updates");
            click("update-check");
            waitForUpdate("Dostępna aktualizacja:");
            assertUpdateLabels(
                    List.of("Tylko poprawki", "Nowe wersje poboczne i poprawki", "Wszystkie aktualizacje"),
                    List.of("Wydanie z poprawkami 1.4.8", "Wydanie poboczne 1.6.1", "Wydanie główne 2.0.3"));
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "update-choices-pl-" + palette + ".png"));
                return null;
            });
            choice("update-level", palette == 1 ? 0 : 2);
            click("update-cancel");
            openUpdateMenuEntry("about");
            waitForAbout("Dostępna nowa wersja: " + (palette == 1 ? "1.4.8" : "2.0.3"));
            click("about-close");
        }
    }

    @Test
    void startupUpdateUsesTheSavedLevelAndCarriesTheSuggestionWithoutAnotherLookup() throws Exception {
        openUpdateMenuEntry("updates");
        choice("update-level", 0);
        click("update-cancel");
        var restarted = new UserConfigServiceImpl(directory, CONFIG_FILE_NAME);
        var application = new dev.voxelbrew.util.di.ApplicationModule(
                restarted, updates::service, startupTranslations(restarted, CONFIG_FILE_NAME));
        for (var level : UpdateLevel.values()) {
            if (level != UpdateLevel.PATCH) level.save(restarted);
            String expected = switch (level) {
                case PATCH -> "1.4.8";
                case MINOR -> "1.6.1";
                case MAJOR -> "2.0.3";
            };
            int before = updates.requests.get();
            fx(() -> {
                WorkbenchApplication.checkForUpdates(stage, workbench, application);
                return null;
            });
            click("update-prompt-download");
            waitForUpdate("Update available: " + expected);
            assertThat(updates.requests.get()).isEqualTo(before + 1);
            assertThat(fx(() -> ((ComboBox<?>) node("#update-level")).getValue()))
                    .isEqualTo(level);
            click("update-cancel");
        }
        assertThat(updates.downloaded).isEmpty();
    }

    private void assertUpdateLabels(List<String> levels, List<String> versions) throws Exception {
        assertThat(fx(() -> updateLabels((ComboBox<?>) node("#update-level")))).containsExactlyElementsOf(levels);
        assertThat(fx(() -> updateLabels((ComboBox<?>) node("#update-version"))))
                .containsExactlyElementsOf(versions);
    }

    private void applyUpdateTestPalette(int palette) throws Exception {
        fx(() -> {
            command(workbench, palette == 1 ? "appearance-light" : "appearance-dark")
                    .fire();
            return null;
        });
    }

    private void openUpdateMenuEntry(String id) {
        Platform.runLater(() -> command(workbench, id).fire());
    }

    private <T> List<String> updateLabels(ComboBox<T> combo) {
        return combo.getItems().stream().map(combo.getConverter()::toString).toList();
    }

    @Test
    void manualUpdateCheckCancelsAndProtectsUnsavedDocument() throws Exception {
        for (int palette : List.of(1, 2)) {
            applyUpdateTestPalette(palette);
            updates.slow = true;
            openUpdateMenuEntry("updates");
            click("update-check");
            int request = updates.requests.get();
            click("update-cancel");
            updates.slow = false;
            openUpdateMenuEntry("updates");
            assertThat(fx(() -> stage.getScene()
                            .lookup("#update-version")
                            .getParent()
                            .isVisible()))
                    .isFalse();
            assertThat(fx(() -> stage.getScene().lookup("#update-download").isVisible()))
                    .isFalse();
            click("update-force");
            click("update-check");
            waitForUpdate("Update available");
            assertUpdateLabels(
                    List.of("Patches only", "Minor and patch updates", "All updates"),
                    List.of("Patch release 1.4.8", "Minor release 1.6.1", "Major release 2.0.3"));
            assertThat(fx(() -> node("#update-download").getParent()))
                    .isSameAs(fx(() -> node("#update-cancel").getParent()));
            assertThat(updates.requests.get() > request).isTrue();
            assertThat(updates.requested).isNull();
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(System.getProperty("voxelbrew.ui.artifacts"), "updates-" + palette + ".png"));
                return null;
            });
            click("update-cancel");
        }
        fx(() -> {
            workbench
                    .controller()
                    .add(new Feature.Sketch(
                            "update-sketch",
                            "profile",
                            new Feature.Plane("xy", 0),
                            new Feature.Rectangle(0, 0, 20, 10)));
            return null;
        });
        ready();
        var before = document();
        openUpdateMenuEntry("updates");
        click("update-check");
        waitForUpdate("Update available");
        choice("update-version", 0);
        waitForUpdate("Update available: 1.4.8");
        click("update-download");
        waitForUpdate("Verified and ready");
        assertThat(updates.downloaded).containsExactly(ReleaseVersion.release("1.4.8"));
        assertThat(UpdateLevel.load(configuration)).isEqualTo(UpdateLevel.MINOR);
        fx(() -> {
            var restart = (Button) node("#update-install");
            assertThat(restart.getText()).isEqualTo("Install and restart");
            Screenshot.save(
                    restart.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "update-restart.png"));
            return null;
        });
        click("update-install");
        click("unsaved-cancel");
        assertThat(document()).isEqualTo(before);
        assertThat(fx(() -> stage.isShowing())).isTrue();
        assertThat(fx(() -> node("#update-install").isDisabled())).isFalse();
        click("update-cancel");
        ready();
        assertThat(document()).isEqualTo(before);
        // Cancel removes staging after background work has stopped.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean exists;
        do {
            try (var files = Files.walk(directory.resolve("update fixture"))) {
                exists = files.anyMatch(path -> path.getFileName().toString().startsWith(".VoxelBrew-update-"));
            }
            if (exists) Thread.sleep(50);
        } while (exists && System.nanoTime() < deadline);
        assertThat(exists).isFalse();
    }

    @Test
    void nativeAndJsonImportsOpenUnsavedEditableDesignsAndCancelWithoutChanges() throws Exception {
        Path original = PreparedDocuments.copy("plate-5mm.vxb", directory);
        var expected = DocumentReader.load(original);
        Path json = directory.resolve("editable plate.json");
        Files.writeString(json, dev.voxelbrew.engine.persistence.DocumentCodec.encodeJson(expected));
        ready();
        for (var source : List.of(original, json)) {
            var before = document();
            click("import");
            chooseImporter(source.equals(json) ? "json" : "vxb");
            click("import-confirm");
            key(KeyCode.ESCAPE);
            ready();
            assertThat(document()).isEqualTo(before);
            assertThat(fx(() -> workbench.controller().dirty())).isFalse();
            click("import");
            chooseImporter(source.equals(json) ? "json" : "vxb");
            click("import-confirm");
            text("import-path", source.toString());
            click("import-confirm");
            ready();
            assertThat(document().features()).isEqualTo(expected.features());
            assertThat(fx(() -> workbench.controller().dirty())).isTrue();
            assertThat(fx(() -> workbench.controller().path())).isNull();
            assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.01));
            save(directory.resolve(source.equals(json) ? "json-copy.vxb" : "native-copy.vxb"));
        }
        assertThat(DocumentReader.load(original).features()).isEqualTo(expected.features());
        assertThat(Files.readString(json))
                .isEqualTo(dev.voxelbrew.engine.persistence.DocumentCodec.encodeJson(expected));
    }

    @Test
    void externalImportDialogUsesOptionsAndProtectsSourceInBothPalettes() throws Exception {
        Path source = directory.resolve("external plate.vbplate");
        Files.writeString(source, "60,40,4");
        ready();
        choice("appearance", 1);
        shortcut(KeyCode.I, false);
        chooseImporter("plate");
        click("import-confirm");
        text("import-path", source.toString());
        text("import-scale", "invalid");
        click("import-confirm");
        assertThat(fx(() -> node("#import-scale")
                        .getParent()
                        .lookup(".import-dialog-inline-error")
                        .isVisible()))
                .isTrue();
        text("import-scale", "2");
        assertThat(fx(() -> node("#import-scale")
                        .getParent()
                        .lookup(".import-dialog-inline-error")
                        .isVisible()))
                .isFalse();
        assertButtonDescriptions();
        click("import-confirm");
        ready();
        assertThat(document().id()).isEqualTo("imported-plate");
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
        assertThat(fx(() -> workbench.controller().path())).isNull();
        assertThat(fx(() -> workbench.controller().build().bodies().getFirst().volume()))
                .isCloseTo(76800, org.assertj.core.data.Offset.offset(.01));
        Path saved = directory.resolve("imported design.vxb");
        save(saved);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        var before = document();
        choice("appearance", 2);
        click("import");
        click("import-confirm");
        assertButtonDescriptions();
        text("import-path", source.toString());
        click("import-confirm"); // First provider deliberately fails.
        ready();
        assertThat(document()).isEqualTo(before);
        assertThat(fx(() -> workbench.controller().error().contains("Deliberate importer failure")))
                .isTrue();
        assertThat(Files.readString(source)).isEqualTo("60,40,4");
        assertThat(DocumentReader.load(saved)).isEqualTo(before);
    }

    @SuppressWarnings("unchecked")
    private void chooseImporter(String id) throws Exception {
        int index = fx(() -> {
            var choices = (ComboBox<dev.voxelbrew.api.importer.ImporterDescriptor>) node("#import-format");
            return java.util.stream.IntStream.range(0, choices.getItems().size())
                    .filter(i -> choices.getItems().get(i).id().equals(id))
                    .findFirst()
                    .orElseThrow();
        });
        choice("import-format", index);
    }

    private void waitForUpdate(String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (fx(() -> ((Label) node("#update-status")).getText().contains(message))) return;
            Thread.sleep(30);
        }
        fail(fx(() -> ((Label) node("#update-status")).getText()));
    }

    private double volume() throws Exception {
        return fx(() -> workbench.controller().build().bodies().stream()
                .mapToDouble(DocumentController.Body::volume)
                .sum());
    }

    private void modelClick(double x, double y, double z) throws Exception {
        fx(() -> {
            var point = workbench.viewport().modelToScreen(new Point3D(x, y, z));
            assertThat(point).isNotNull();
            robot.mouseMove(point);
            return null;
        });
        Thread.sleep(80);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(60);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(180);
    }

    private void openPrepared(String name) throws Exception {
        Path copy = PreparedDocuments.copy(name, directory);
        open(copy);
        click("history-0");
        standardView(1);
        click("menu-fit");
    }

    private void rectangle(double offset) throws Exception {
        rectangleDraft(60, 40, 0);
        click("constraint-finish");
        ready();
        assertThat(offset).isZero();
        assertThat(fx(() -> workbench.lookup("#dimension-offsetZ"))).isNull();
        standardView(1);
        click("menu-fit");
    }

    private void rectangleDraft(double width, double height, double offset) throws Exception {
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(offset).isEqualTo(0);
        assertThat(fx(() -> stage.getScene().lookup("#constraint-plane"))).isNull();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(width, height);
        assertThat(sketchGeometry().entities().size()).isEqualTo(4);
    }

    private void circle() throws Exception {
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(10, 10);
        sketchNumericPoint(12, 10);
        click("constraint-finish");
        ready();
    }

    private void openLegacyRectangle() throws Exception {
        // Existing primitive sketches remain editable and convertible to constraints.
        // New profiles are always created through the sketch editor in the other workflows.
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch(
                "legacy", "legacy.profile", new Feature.Plane("origin-xy", 0), new Feature.Rectangle(0, 0, 60, 40)));
        Path file = directory.resolve("existing rectangle.vxb");
        DocumentWriter.save(session.document(), file, false);
        open(file);
        click("history-0");
    }

    private void save(Path path) throws Exception {
        click("save-as");
        text("file-path", path.toString());
        click("file-confirm");
        ready();
        assertThat(Files.exists(path)).isTrue();
    }

    private void sketchReady() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> ((SketchEditor) node("#sketch-editor")).controller().busy()) && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().busy()))
                .isFalse();
        Thread.sleep(100);
    }

    private void fireOriginSnapControl(String id) throws Exception {
        fx(() -> {
            ((ButtonBase) node("#" + id)).fire();
            return null;
        });
    }

    private void dispatchSketchClick(double x, double y) throws Exception {
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var screen = editor.modelToScreen(new SketchGeometry.Vec(x, y));
            var local = canvas.screenToLocal(screen);
            canvas.fireEvent(new MouseEvent(
                    canvas,
                    canvas,
                    MouseEvent.MOUSE_CLICKED,
                    local.getX(),
                    local.getY(),
                    screen.getX(),
                    screen.getY(),
                    MouseButton.PRIMARY,
                    1,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    true,
                    new PickResult(canvas, new Point3D(local.getX(), local.getY(), 0), 0)));
            return null;
        });
    }

    private void sketchClick(double x, double y, boolean shift) throws Exception {
        fx(() -> {
            var point = ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(x, y));
            assertThat(point).isNotNull();
            robot.mouseMove(Math.round(point.getX()), Math.round(point.getY()));
            if (shift) robot.keyPress(KeyCode.SHIFT);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(60);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            if (shift) robot.keyRelease(KeyCode.SHIFT);
            return null;
        });
        Thread.sleep(150);
    }

    private void sketchDimension(int type, String value) throws Exception {
        choice("sketch-dimension-type", type);
        text("sketch-dimension-value", value);
        click("sketch-apply-dimension");
        sketchReady();
    }

    private void sketchType(SketchTools.Tool tool) throws Exception {
        click("sketch-create-type");
        fx(() -> {
            ((ListView<?>) node("#sketch-type-results")).getSelectionModel().select(tool.ordinal());
            return null;
        });
        click("sketch-type-confirm");
    }

    private void open(Path file) throws Exception {
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
    }

    private void assertExtrusionBodyVisible(String id) throws Exception {
        fx(() -> {
            var root = ((SubScene) node("#viewport-scene")).getRoot();
            var mesh = root.lookupAll("MeshView").stream()
                    .filter(n -> ("body-" + id).equals(n.getId()))
                    .map(javafx.scene.shape.MeshView.class::cast)
                    .findFirst();
            assertThat(mesh).as("Visible mesh for body %s", id).isPresent();
            assertThat(treeVisible(mesh.get())).isTrue();
            assertThat(((javafx.scene.paint.PhongMaterial) mesh.get().getMaterial()).getDiffuseColor())
                    .isEqualTo(javafx.scene.paint.Color.web("#efb865"));
            return null;
        });
    }

    private void checkTextAngleBounds(String fieldId) throws Exception {
        fx(() -> {
            var angle = (FormulaField) node("#" + fieldId);
            String initial = angle.getText();
            for (String endpoint : List.of("-180", "180")) {
                angle.setText(endpoint);
                assertThat(angle.value()).isEqualTo(Double.parseDouble(endpoint));
            }
            for (String outside : List.of("-181", "181")) {
                angle.setText(outside);
                assertThatThrownBy(angle::value).isInstanceOf(IllegalArgumentException.class);
            }
            angle.setText(initial);
            return null;
        });
    }

    private void sketchNumericPoint(double x, double y) throws Exception {
        text("sketch-point-x", Double.toString(x));
        text("sketch-point-y", Double.toString(y));
        click("sketch-add-point");
        sketchReady();
    }

    private SketchGeometry sketchGeometry() throws Exception {
        return fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition());
    }

    private void parameter(String name, String expression) throws Exception {
        text("parameter-name", name);
        text("parameter-expression", expression);
        click("parameter-save");
        assertThat(fx(() -> ((Label) node("#parameters-error")).getText())).isEqualTo("");
    }

    private void parameterTab(int index) throws Exception {
        var position = fx(() -> {
            var tabs = (TabPane) node("#parameters-tabs");
            var headers = tabs.lookupAll(".tab").stream()
                    .filter(Node::isVisible)
                    .sorted(java.util.Comparator.comparingDouble(
                            n -> n.localToScreen(n.getBoundsInLocal()).getMinX()))
                    .toList();
            return headers.get(index).localToScreen(headers.get(index).getBoundsInLocal());
        });
        fx(() -> {
            robot.mouseMove(position.getCenterX(), position.getCenterY());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(200);
        assertThat(fx(() ->
                        ((TabPane) node("#parameters-tabs")).getSelectionModel().getSelectedIndex()))
                .isEqualTo(index);
    }

    private void tableRow(String id, int index) throws Exception {
        click(id);
        key(KeyCode.HOME);
        for (int i = 0; i < index; i++) key(KeyCode.DOWN);
        assertThat(fx(() -> ((TableView<?>) node("#" + id)).getSelectionModel().getSelectedIndex()))
                .isEqualTo(index);
    }

    @Test
    void parameterCompletionFiltersAtCaretAndInsertsWithoutCommittingAcrossEditors() throws Exception {
        choice("appearance", 1);
        click("parameters");
        parameter("fooWidth", "60");
        parameter("fooHeight", "40");
        parameter("bar", "10");
        click("parameters-apply");
        ready();
        var original = document();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        text("sketch-point-x", "=$");
        var allNames = completionNames();
        assertThat(allNames.stream().filter(name -> !name.startsWith("vb.")).toList())
                .isEqualTo(List.of("bar", "fooHeight", "fooWidth"));
        assertThat(allNames.contains("vb.project.version")).isTrue();
        key(KeyCode.F);
        key(KeyCode.O);
        key(KeyCode.O);
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$foo");
        assertThat(completionNames()).isEqualTo(List.of("fooHeight", "fooWidth"));
        completionScreenshot("parameter-completion-light.png");
        key(KeyCode.DOWN);
        key(KeyCode.ENTER);
        assertNoCompletion();
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$fooWidth");
        assertThat(document())
                .as("Accepting a suggestion creates no feature or history entry")
                .isEqualTo(original);
        shortcut(KeyCode.Z, false);
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$foo");
        assertNoCompletion(); // Text undo selects the replaced reference; resume at its end.
        key(KeyCode.RIGHT);
        assertThat(completionNames()).isEqualTo(List.of("fooHeight", "fooWidth"));
        shortcut(KeyCode.Y, false);
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$fooWidth");
        completionNames();
        key(KeyCode.ESCAPE);
        assertNoCompletion();
        assertThat(fx(() -> node("#sketch-point-x"))).isNotNull();
        text("sketch-point-x", "=$fooH");
        assertThat(completionNames()).isEqualTo(List.of("fooHeight"));
        key(KeyCode.TAB);
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$fooHeight");
        assertThat(fx(() -> node("#sketch-point-x").isFocused())).isTrue();
        assertThat(document()).isEqualTo(original);
        text("sketch-point-x", "=$vb.project.ver");
        assertThat(completionNames()).isEqualTo(List.of("vb.project.version"));
        key(KeyCode.ENTER);
        assertNoCompletion();
        assertThat(fx(() -> ((FormulaField) node("#sketch-point-x")).getText())).isEqualTo("=$vb.project.version");
        assertThat(fx(() -> ((FormulaField) node("#sketch-point-x")).value())).isEqualTo(0);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(60, 40);
        click("constraint-finish");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        var part = document();

        click("menu-fit");
        key(KeyCode.E);
        text("extrude-distance", "=$fooWidth/2+1");
        key(KeyCode.HOME);
        for (int i = 0; i < 5; i++) key(KeyCode.RIGHT);
        assertThat(completionNames()).isEqualTo(List.of("fooHeight", "fooWidth"));
        click("formula-suggestion-fooHeight");
        assertNoCompletion();
        assertThat(fx(() -> ((TextField) node("#extrude-distance")).getText())).isEqualTo("=$fooHeight/2+1");
        assertThat(document())
                .as("Mouse completion also preserves uncommitted editing")
                .isEqualTo(part);
        text("extrude-distance", "=$missing");
        assertThat(completionNames()).isEqualTo(List.of());
        key(KeyCode.ESCAPE);
        assertNoCompletion();
        assertThat(fx(() -> ((TextField) node("#extrude-distance")).getText())).isEqualTo("=$missing");
        key(KeyCode.ESCAPE);
        click("history-0");

        choice("appearance", 2);
        click("parameters");
        click("parameter-new");
        text("parameter-comment", "=\"Width: \" + $fooW");
        assertThat(completionNames()).isEqualTo(List.of("fooWidth"));
        completionScreenshot("parameter-completion-dark.png");
        key(KeyCode.ENTER);
        assertNoCompletion();
        assertThat(fx(() -> ((TextField) node("#parameter-comment")).getText())).isEqualTo("=\"Width: \" + $fooWidth");
        assertThat(fx(() -> ((FormulaField) node("#parameter-comment")).evaluatedText()))
                .isEqualTo("Width: 60");
        assertThat(fx(() -> node("#parameters-apply")))
                .as("Completing text does not apply or close a dialog")
                .isNotNull();
        text("parameter-comment", "=\"Version: \" + $vb.project.ver");
        assertThat(completionNames()).isEqualTo(List.of("vb.project.version"));
        key(KeyCode.ENTER);
        assertNoCompletion();
        assertThat(fx(() -> ((FormulaField) node("#parameter-comment")).evaluatedText()))
                .isEqualTo("Version: 0");
        text("parameter-comment", "=\"literal $foo\"");
        assertNoCompletion();
        parameter("fooLength", "5");
        text("parameter-comment", "=$foo");
        assertThat(completionNames()).isEqualTo(List.of("fooHeight", "fooLength", "fooWidth"));
        key(KeyCode.ESCAPE);
        assertNoCompletion();
        assertThat(fx(() -> node("#parameters-cancel")))
                .as("Escape does not cancel the parameter draft")
                .isNotNull();
        click("parameters-cancel");
        assertThat(document()).isEqualTo(part);

        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        text("sketch-point-x", "=$foo");
        assertThat(completionNames()).isEqualTo(List.of("fooHeight", "fooWidth"));
        key(KeyCode.ESCAPE);
        assertNoCompletion();
        assertThat(fx(() -> ((TextField) node("#sketch-point-x")).getText())).isEqualTo("=$foo");
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        text("sketch-point-x", "=$fooW");
        completionNames();
        click("constraint-cancel");
        assertNoCompletion();
        assertThat(document())
                .as("Closing a sketch hides completion and discards the draft")
                .isEqualTo(part);
    }

    private List<String> completionNames() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!fx(this::completionShowing) && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(fx(this::completionShowing))
                .as("Parameter suggestions are visible")
                .isTrue();
        return fx(() -> ((ListView<?>) node("#formula-suggestions"))
                .getItems().stream().map(Object::toString).toList());
    }

    private boolean completionShowing() {
        return Window.getWindows().stream()
                .anyMatch(window -> window instanceof PopupWindow
                        && window.isShowing()
                        && window.getScene().lookup("#formula-suggestions") != null);
    }

    private void assertNoCompletion() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (fx(this::completionShowing) && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(fx(this::completionShowing))
                .as("Suggestions must close without another key or click")
                .isFalse();
    }

    private void completionScreenshot(String name) throws Exception {
        fx(() -> {
            Screenshot.save(
                    node("#formula-suggestions").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), name));
            return null;
        });
    }

    @Test
    void numericFormulaFieldsSupportMiddleButtonDragging() throws Exception {
        fx(() -> {
            var field = FormulaField.number(
                    "1.25",
                    ParameterSet::empty,
                    ParameterUnit.CM,
                    dev.voxelbrew.util.services.Services.load(TranslationService.class));
            java.util.function.BiConsumer<javafx.event.EventType<MouseEvent>, Double> middle =
                    (type, x) -> field.fireEvent(new MouseEvent(
                            type,
                            x,
                            0,
                            x,
                            0,
                            MouseButton.MIDDLE,
                            1,
                            false,
                            false,
                            false,
                            false,
                            false,
                            type != MouseEvent.MOUSE_RELEASED,
                            false,
                            false,
                            false,
                            false,
                            null));
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 120.0);
            assertThat(field.getText()).isEqualTo("3.25");
            assertThat(field.value()).isCloseTo(32.5, org.assertj.core.data.Offset.offset(1e-9));
            middle.accept(MouseEvent.MOUSE_DRAGGED, 80.0);
            assertThat(field.getText()).isEqualTo("-0.75");
            field.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
            assertThat(field.getText()).isEqualTo("1.25");
            middle.accept(MouseEvent.MOUSE_DRAGGED, 140.0);
            assertThat(field.getText()).isEqualTo("1.25");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 110.0);
            middle.accept(MouseEvent.MOUSE_RELEASED, 110.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 150.0);
            assertThat(field.getText()).isEqualTo("2.25");
            for (double invalidStep : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
                assertThatThrownBy(() -> field.dragStep(invalidStep)).isInstanceOf(IllegalArgumentException.class);
            }
            field.dragStep(0.01).bounds(0.05, true, 0.3, true);
            field.setText("0.2");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 101.0);
            assertThat(field.getText()).isEqualTo("0.21");
            field.dragStep(1);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 102.0);
            assertThat(field.getText())
                    .as("Step is fixed for the active gesture")
                    .isEqualTo("0.22");
            middle.accept(MouseEvent.MOUSE_RELEASED, 102.0);
            field.bounds(1, true, 20, true);
            field.setText("2");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 101.0);
            assertThat(field.getText()).isEqualTo("3");
            middle.accept(MouseEvent.MOUSE_DRAGGED, 99.0);
            assertThat(field.getText()).isEqualTo("1");
            middle.accept(MouseEvent.MOUSE_RELEASED, 99.0);
            field.bounds(0, false, 5, false);
            field.setText("2");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 1000.0);
            assertThat(field.getText()).isEqualTo("4");
            middle.accept(MouseEvent.MOUSE_DRAGGED, -1000.0);
            assertThat(field.getText()).isEqualTo("1");
            middle.accept(MouseEvent.MOUSE_RELEASED, -1000.0);
            field.dragStep(0.1);
            for (boolean inclusive : new boolean[] {true, false}) {
                field.bounds(1, inclusive, 2, inclusive);
                field.setText("1.25");
                middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
                middle.accept(MouseEvent.MOUSE_DRAGGED, 1000.0);
                assertThat(field.getText()).isEqualTo(inclusive ? "2" : "1.95");
                assertThat(field.value()).isCloseTo(inclusive ? 20 : 19.5, org.assertj.core.data.Offset.offset(1e-9));
                middle.accept(MouseEvent.MOUSE_DRAGGED, -1000.0);
                assertThat(field.getText()).isEqualTo(inclusive ? "1" : "1.05");
                assertThat(field.value()).isCloseTo(inclusive ? 10 : 10.5, org.assertj.core.data.Offset.offset(1e-9));
                middle.accept(MouseEvent.MOUSE_DRAGGED, 101.0);
                assertThat(field.getText()).isEqualTo("1.35");
                field.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
                assertThat(field.getText()).isEqualTo("1.25");
            }
            field.bounds(0.05, true, 0.3, true);
            field.setText("0.2");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 200.0);
            assertThat(field.getText()).isEqualTo("0.3");
            middle.accept(MouseEvent.MOUSE_DRAGGED, 0.0);
            assertThat(field.getText()).isEqualTo("0.05");
            middle.accept(MouseEvent.MOUSE_RELEASED, 0.0);
            field.bounds(0, false, Double.POSITIVE_INFINITY, false);
            field.setText("0.5");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, -1000.0);
            assertThat(field.getText()).isEqualTo("0.1");
            middle.accept(MouseEvent.MOUSE_RELEASED, -1000.0);
            field.bounds(Double.NEGATIVE_INFINITY, false, 1, false);
            field.setText("0.5");
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 1000.0);
            assertThat(field.getText()).isEqualTo("0.9");
            middle.accept(MouseEvent.MOUSE_RELEASED, 1000.0);
            field.bounds(Double.NEGATIVE_INFINITY, false, Double.POSITIVE_INFINITY, false);
            for (String unchanged : List.of("=5", "  =5", "$width", "", "NaN", "1e999", "2 mm")) {
                field.setText(unchanged);
                middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
                middle.accept(MouseEvent.MOUSE_DRAGGED, 120.0);
                middle.accept(MouseEvent.MOUSE_RELEASED, 120.0);
                assertThat(field.getText()).isEqualTo(unchanged);
            }
            field.setText("5");
            field.setEditable(false);
            middle.accept(MouseEvent.MOUSE_PRESSED, 100.0);
            middle.accept(MouseEvent.MOUSE_DRAGGED, 120.0);
            assertThat(field.getText()).isEqualTo("5");
            return null;
        });
    }

    @Test
    void formulaFieldsPreserveNumbersTextParametersHistoryAndFiles() throws Exception {
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        choice("appearance", 1);
        click("parameters");
        parameter("width", "=59,5 + ,5");
        click("parameters-apply");
        ready();
        var before = document();
        rectangleDraft(30, 40, 0);
        sketchReference(sketchGeometry().entities().getFirst().id());
        text("sketch-dimension-value", "=$width/2");
        fx(() -> {
            var field = (FormulaField) node("#sketch-dimension-value");
            assertThat(field.value()).isEqualTo(30);
            assertThat(field.getPseudoClassStates().contains(javafx.css.PseudoClass.getPseudoClass("formula")))
                    .isTrue();
            assertThat(field.expressionType()).isEqualTo(FormulaField.ExpressionType.NUMBER);
            assertThat(((Label) field.lookup(".formula-mark")).getText()).isEqualTo("ƒx");
            assertThat(field.getTooltip().getText().contains("30")).isTrue();
            var centimeters = FormulaField.number(
                    "=$width/2",
                    () -> workbench.controller().snapshot().document().parameters(),
                    ParameterUnit.CM,
                    dev.voxelbrew.util.services.Services.load(TranslationService.class));
            assertThat(centimeters.value()).isEqualTo(30);
            assertThat(centimeters.declaredValue()).isEqualTo(3);
            Screenshot.save(stage.getScene(), artifacts.resolve("formulas-light.png"));
            return null;
        });
        sketchDimension(0, "=$width/2");
        click("sketch-clear-selection");
        sketchReference(sketchGeometry().entities().get(1).id());
        text("sketch-dimension-value", "=1/0");
        click("sketch-apply-dimension");
        assertThat(document()).isEqualTo(before);
        assertThat(fx(() -> node("#sketch-dimension-value")
                        .getPseudoClassStates()
                        .contains(javafx.css.PseudoClass.getPseudoClass("formula-invalid"))))
                .isTrue();
        sketchDimension(0, "=20,5 + 19,5");
        click("constraint-finish");
        ready();
        assertThat(document().parameters().bindings().size()).isEqualTo(2);
        click("extrude");
        text("extrude-distance", "=1,5 + 1/6");
        click("commit-extrusion");
        ready();
        assertThat(volume()).isCloseTo(2000, org.assertj.core.data.Offset.offset(.01));
        click("undo");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        click("redo");
        ready();
        choice("appearance", 2);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.TEXT);
        text("sketch-text-content", "=\"Width: \" + 5");
        text("sketch-text-height", "=$width/12");
        fx(() -> {
            assertThat(((FormulaField) node("#sketch-text-content")).evaluatedText())
                    .isEqualTo("Width: 5");
            var stringField = (FormulaField) node("#sketch-text-content");
            assertThat(stringField.expressionType()).isEqualTo(FormulaField.ExpressionType.STRING);
            assertThat(stringField.getStyleClass().contains("string-expression"))
                    .isTrue();
            assertThat(((Label) stringField.lookup(".formula-mark")).getText()).isEqualTo("ƒs");
            Screenshot.save(stage.getScene(), artifacts.resolve("formulas-dark.png"));
            return null;
        });
        sketchNumericPoint(0, 50);
        var textEntity = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.TEXT)
                .findFirst()
                .orElseThrow();
        assertThat(textEntity.text().content()).isEqualTo("Width: 5");
        assertThat(textEntity.value(2)).isCloseTo(5, org.assertj.core.data.Offset.offset(.00001));
        assertThat(fx(() -> ((TextField) node("#sketch-edit-text-content")).getText()))
                .isEqualTo("=\"Width: \" + 5");
        text("sketch-edit-text-content", "=\"Width: \" + $missing");
        assertThat(fx(() -> ((TextField) node("#sketch-edit-text-content"))
                        .getBorder()
                        .getStrokes()
                        .getFirst()
                        .getTopStroke()))
                .isEqualTo(javafx.scene.paint.Color.web("#d65c46"));
        key(KeyCode.ENTER);
        assertThat(sketchGeometry().entity(textEntity.id()).text().content()).isEqualTo("Width: 5");
        text("sketch-edit-text-content", "=\"Width: \" + $width");
        key(KeyCode.ENTER); // Accept the parameter suggestion first; the next Enter applies.
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entity(textEntity.id()).text().content()).isEqualTo("Width: 60");
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entity(textEntity.id()).text().content()).isEqualTo("Width: 5");
        click("sketch-redo");
        sketchReady();
        click("constraint-finish");
        ready();
        click("parameters");
        click("parameter-row-edit-width");
        text("parameter-row-expression", "=80");
        click("parameter-row-save-width");
        click("parameters-apply");
        ready();
        assertThat(volume()).isCloseTo(8000.0 / 3, org.assertj.core.data.Offset.offset(.01));
        assertThat( // Four rectangle edges and one text entity are rendered as sketch curves.
                        fx(() -> ((SubScene) workbench.viewport().getChildren().getFirst())
                                .getRoot()
                                .lookupAll(".sketch-curves")
                                .size()))
                .isEqualTo(5);
        var file = directory.resolve("formula fields.vxb");
        save(file);
        var saved = document();
        open(file);
        assertThat(document()).isEqualTo(saved);
        assertThat(DocumentReader.load(file).parameters().bindings().stream()
                        .anyMatch(b -> b.expression().equals("=\"Width: \" + $width")))
                .isTrue();
        click("history-2");
        click("edit-sketch-constraints");
        sketchReady();
        assertThat(sketchGeometry().entity(textEntity.id()).text().content()).isEqualTo("Width: 80");
        assertThat(sketchGeometry().entity(textEntity.id()).value(2))
                .isCloseTo(80.0 / 12, org.assertj.core.data.Offset.offset(.00001));
        sketchReference(textEntity.id());
        click("sketch-edit-text");
        text("sketch-edit-text-content", "=\"Cancelled\"");
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
        ready();
        assertThat(document()).isEqualTo(saved);
        Files.copy(file, artifacts.resolve("formula-fields.vxb"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(artifacts.resolve("formula-cli-inspection.txt"), cli("designer", "inspect", file.toString()));
    }

    @Test
    void namedSketchParametersAnd3dConfigurationsDriveOneDesign() throws Exception {
        choice("appearance", 2);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-parameters");
        choice("parameter-unit", 1); // centimeters, converted to model millimeters by JSR 385
        parameter("width", "6");
        choice("parameter-unit", 0);
        parameter("thickness", "5");
        click("parameters-apply");
        sketchReady();
        click("sketch-tool-rectangle");
        sketchClick(0, 0, false);
        sketchClick(60, 40, false);
        sketchReady();
        String bottom = sketchGeometry().entities().getFirst().id();
        sketchReference(bottom);
        choice("sketch-dimension-type", 0);
        text("sketch-dimension-value", "width");
        click("sketch-apply-dimension");
        sketchReady();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .parameters()
                        .bindings()
                        .getFirst()
                        .expression()))
                .isEqualTo("width");
        click("sketch-clear-selection");
        sketchReference(sketchGeometry().entities().get(1).id());
        text("sketch-dimension-value", "40");
        click("sketch-apply-dimension");
        sketchReady();
        click("constraint-finish");
        ready();
        click("extrude");
        text("extrude-distance", "thickness");
        click("commit-extrusion");
        ready();
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.01));
        String body =
                fx(() -> workbench.controller().build().bodies().getFirst().id());
        var featureIds = fx(() -> workbench.controller().snapshot().document().features().stream()
                .map(Feature::id)
                .toList());
        click("parameters");
        parameterTab(1);
        text("configuration-name", "Large");
        click("configuration-add");
        tableRow("configuration-table", 1);
        choice("configuration-parameter", 0);
        text("configuration-expression", "8");
        click("configuration-set");
        choice("configuration-parameter", 1);
        text("configuration-expression", "8");
        click("configuration-set");
        click("configuration-activate");
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("parameter-configurations-dark.png"));
            return null;
        });
        click("parameters-apply");
        ready();
        assertThat(volume()).isCloseTo(25600, org.assertj.core.data.Offset.offset(.02));
        assertThat(fx(() -> workbench.controller().build().bodies().getFirst().id()))
                .isEqualTo(body);
        click("undo");
        ready();
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.02));
        click("redo");
        ready();
        assertThat(volume()).isCloseTo(25600, org.assertj.core.data.Offset.offset(.02));
        assertThat(fx(() -> workbench.controller().snapshot().document().features().stream()
                        .map(Feature::id)
                        .toList()))
                .isEqualTo(featureIds);
        Path file = directory.resolve("parameter versions.vxb");
        save(file);
        open(file);
        ready();
        assertThat(fx(() -> workbench
                        .controller()
                        .snapshot()
                        .document()
                        .parameters()
                        .activeName()))
                .isEqualTo("Large");
        choice("active-configuration", 0);
        ready();
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.02));
        choice("active-configuration", 1);
        ready();
        assertThat(volume()).isCloseTo(25600, org.assertj.core.data.Offset.offset(.02));
        click("save");
        ready();
        String inspection = cli("designer", "inspect", file.toString());
        var measured = java.util.regex.Pattern.compile("volume=([0-9.eE+\\-]+)").matcher(inspection);
        assertThat(measured.find()).as(inspection).isTrue();
        assertThat(Double.parseDouble(measured.group(1))).isCloseTo(25600, org.assertj.core.data.Offset.offset(.02));
        Files.copy(file, artifacts.resolve("gui-parameter-variants.vxb"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(artifacts.resolve("parameter-cli-inspection.txt"), inspection);
    }

    @Test
    void designerPairsEachDimensionWithItsApplyButton() throws Exception {
        ready();
        openLegacyRectangle();
        fx(() -> {
            for (var dimension : List.of("x", "y", "width", "height")) {
                var input = node("#dimension-" + dimension);
                var apply = node("#apply-" + dimension);
                var fieldBounds = input.localToScene(input.getLayoutBounds());
                var buttonBounds = apply.localToScene(apply.getLayoutBounds());
                assertThat(fieldBounds.getMaxX()).isLessThan(buttonBounds.getMinX());
                assertThat(fieldBounds.getCenterY()).isCloseTo(buttonBounds.getCenterY(), within(1.0));
            }
            return null;
        });
        text("dimension-width", "75");
        click("apply-width");
        ready();
        var sketch = (Feature.Sketch) document().features().getFirst();
        assertThat(((Feature.Rectangle) sketch.profile()).width()).isEqualTo(75);
    }

    @Test
    void parameterRepairRenameAndSketchCancellationUseRealControls() throws Exception {
        choice("appearance", 1);
        openLegacyRectangle();
        click("parameters");
        fx(() -> {
            var add = (Button) node("#parameter-save");
            var apply = (Button) node("#parameters-apply");
            assertThat(apply.getBackground()).isEqualTo(add.getBackground());
            assertThat(apply.getTextFill()).isEqualTo(add.getTextFill());
            var clear = (Button) node("#parameter-new");
            assertThat(add.getPadding()).isEqualTo(clear.getPadding());
            assertThat(add.getHeight()).isCloseTo(clear.getHeight(), within(1.0));
            var table = (TableView<?>) node("#parameter-table");
            assertThat(table.getColumns())
                    .extracting(TableColumn::getText)
                    .containsExactly("Name", "Expression", "Value", "Unit", "Comment", "");
            double rightEdge = table.localToScene(table.getLayoutBounds()).getMaxX();
            for (var id : List.of("parameter-unit", "parameter-comment")) {
                var field = node("#" + id);
                assertThat(field.localToScene(field.getLayoutBounds()).getMaxX())
                        .isCloseTo(rightEdge, within(1.0));
                assertThat(field.getLayoutBounds().getWidth())
                        .isCloseTo(node("#parameter-name").getLayoutBounds().getWidth(), within(1.0));
            }
            return null;
        });
        click("parameter-name");
        fx(() -> {
            ((TextField) node("#parameter-name")).setText("średnica");
            return null;
        });
        click("parameter-expression");
        assertThat(fx(() -> ((Label) node("#parameters-error")).getText())).isNotBlank();
        var invalid = javafx.css.PseudoClass.getPseudoClass("invalid");
        fx(() -> {
            assertThat(node("#parameter-name").getPseudoClassStates()).contains(invalid);
            Screenshot.save(
                    node("#parameter-name").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "parameter-name-error.png"));
            return null;
        });
        parameter("width", "60");
        assertThat(fx(() -> node("#parameter-name").getPseudoClassStates().contains(invalid)))
                .isFalse();
        text("parameter-name", "width");
        click("parameter-expression");
        assertThat(fx(() -> node("#parameter-name").getPseudoClassStates().contains(invalid)))
                .isTrue();
        click("parameter-new");
        assertThat(fx(() -> ((TextField) node("#parameter-name")).getText())).isEmpty();
        assertThat(fx(() -> ((TextField) node("#parameter-expression")).getText()))
                .isEmpty();
        click("parameters-apply");
        ready();
        text("dimension-width", "width");
        click("apply-width");
        ready();
        var before = fx(() -> workbench.controller().snapshot());
        click("parameters");
        fx(() -> {
            var edit = (Button) node("#parameter-row-edit-width");
            var actions = (TableCell<?, ?>) edit.getParent().getParent();
            assertThat(actions.getWidth()).isLessThanOrEqualTo(60);
            for (var control : edit.getParent().getChildrenUnmodifiable()) {
                var button = (Button) control;
                assertThat(button.getText()).hasSize(1);
                assertThat(button.getAccessibleText())
                        .isNotBlank()
                        .isEqualTo(button.getTooltip().getText());
            }
            Screenshot.save(
                    node("#parameter-table").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "parameter-row-actions.png"));
            return null;
        });
        click("parameter-row-edit-width");
        text("parameter-row-name", "vb.width");
        click("parameter-row-expression");
        assertThat(fx(() -> node("#parameter-row-name").getPseudoClassStates().contains(invalid)))
                .isTrue();
        text("parameter-row-name", "width");
        assertThat(fx(() -> node("#parameter-row-name").getPseudoClassStates().contains(invalid)))
                .isFalse();
        text("parameter-row-expression", "missing");
        click("parameter-row-save-width");
        assertThat(fx(() -> ((Label) node("#parameters-error")).getText().contains("Unknown parameter")))
                .isTrue();
        text("parameter-row-expression", "60");
        choice("parameter-row-unit", 5); // reject an angle parameter bound to a length
        click("parameter-row-save-width");
        assertThat(fx(() -> ((Label) node("#parameters-error"))
                        .getText()
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains("incompatible")))
                .isTrue();
        click("parameters-cancel");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(before);
        click("parameters");
        var parameterNameCenter = fx(() -> {
            var cell = node("#parameter-table").lookupAll(".table-cell").stream()
                    .filter(n -> n instanceof TableCell<?, ?> c && "width".equals(c.getText()))
                    .findFirst()
                    .orElseThrow();
            var bounds = cell.localToScreen(cell.getBoundsInLocal());
            return new Point2D(bounds.getCenterX(), bounds.getCenterY());
        });
        fx(() -> {
            robot.mouseMove(parameterNameCenter);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        // Give GTK time to deliver the first native click before sending the second.
        Thread.sleep(90);
        fx(() -> {
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        text("parameter-row-name", "plateWidth");
        fx(() -> {
            Screenshot.save(
                    node("#parameter-table").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "parameters-light.png"));
            return null;
        });
        key(KeyCode.ENTER);
        click("parameters-apply");
        ready();
        assertThat(fx(() -> ((TextField) node("#dimension-width")).getText())).isEqualTo("plateWidth");
        before = fx(() -> workbench.controller().snapshot());
        click("edit-sketch-constraints");
        sketchReady();
        click("sketch-parameters");
        parameter("temporary", "12");
        click("parameters-apply");
        sketchReady();
        click("constraint-cancel");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(before);
        click("edit-sketch-constraints");
        sketchReady();
        click("constraint-finish");
        ready();
        assertThat(fx(() -> workbench
                        .controller()
                        .snapshot()
                        .document()
                        .parameters()
                        .bindings()
                        .getFirst()
                        .target()
                        .field()))
                .isEqualTo("constraint:width");
        click("extrude");
        click("commit-extrusion");
        ready();
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.01));
        click("parameters");
        parameterTab(1);
        text("configuration-name", "Invalid");
        click("configuration-add");
        tableRow("configuration-table", 1);
        text("configuration-expression", "0");
        click("configuration-set");
        click("configuration-activate");
        click("parameters-apply");
        ready();
        assertThat(fx(() -> workbench.controller().build().valid())).isFalse();
        assertThat(fx(() -> workbench.controller().build().bodies().isEmpty())).isTrue();
        assertDesignRejectsMeshExport("Rebuild failed");
        choice("active-configuration", 0);
        ready();
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.01));
        assertThat(fx(() -> workbench.controller().canExport())).isTrue();
    }

    @Test
    void ellipseSlotsAndConicsUseRealSketchTools() throws Exception {
        choice("appearance", 1);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.ELLIPSE);
        sketchClick(15, 10, false);
        sketchClick(25, 10, false);
        sketchClick(15, 15, false);
        sketchReady();
        String ellipse = sketchGeometry().entities().getFirst().id();
        sketchReference(ellipse);
        sketchDimension(7, "10");
        sketchDimension(8, "5");
        sketchType(SketchTools.Tool.SLOT_CENTER_TO_CENTER);
        sketchNumericPoint(5, 30);
        sketchNumericPoint(25, 30);
        sketchNumericPoint(15, 32);
        sketchType(SketchTools.Tool.CONIC);
        text("sketch-tool-rho", Double.toString(Math.sqrt(.5) / (1 + Math.sqrt(.5))));
        sketchNumericPoint(45, 10);
        sketchNumericPoint(35, 20);
        sketchNumericPoint(45, 20);
        click("sketch-tool-line");
        sketchClick(35, 20, false);
        sketchClick(45, 10, false);
        sketchReady();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().canFinish()))
                .as(fx(() -> ((Label) node("#sketch-error")).getText()))
                .isTrue();
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-types-ellipse-slot-conic.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        click("extrude");
        ready();
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(3);
        assertThat(volume())
                .isCloseTo(
                        (50 * Math.PI + 80 + 4 * Math.PI + 25 * Math.PI - 50) * 5,
                        org.assertj.core.data.Offset.offset(.02));
        var file = directory.resolve("ellipse slot conic.vxb");
        save(file);
        open(file);
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(3);
    }

    @Test
    void fitControlSplinesAndTextUseRealSketchTools() throws Exception {
        choice("appearance", 2);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.FIT_SPLINE);
        click("sketch-closed-curve");
        sketchNumericPoint(0, 0);
        sketchNumericPoint(15, 0);
        sketchNumericPoint(15, 15);
        sketchNumericPoint(0, 15);
        click("sketch-complete-curve");
        sketchReady();
        sketchType(SketchTools.Tool.CONTROL_SPLINE);
        choice("sketch-spline-degree", 1);
        sketchNumericPoint(0, 35);
        sketchNumericPoint(0, 45);
        sketchNumericPoint(10, 55);
        sketchNumericPoint(20, 55);
        sketchNumericPoint(30, 45);
        sketchNumericPoint(30, 35);
        click("sketch-complete-curve");
        sketchReady();
        click("sketch-fit");
        var before = sketchGeometry();
        sketchDrag(0, 35, 2, 37, false);
        var control = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.CONTROL_SPLINE)
                .findFirst()
                .orElseThrow();
        assertThat(control.value(0)).isCloseTo(2, org.assertj.core.data.Offset.offset(.3));
        assertThat(control.value(1)).isCloseTo(37, org.assertj.core.data.Offset.offset(.3));
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(before);
        sketchType(SketchTools.Tool.TEXT);
        text("sketch-text-content", "OB");
        checkTextAngleBounds("sketch-text-angle");
        text("sketch-text-height", "8");
        sketchNumericPoint(40, 10);
        assertThat(fx(() -> ((TextField) node("#sketch-edit-text-content")).getText()))
                .isEqualTo("OB");
        key(KeyCode.ESCAPE);
        String textId = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.TEXT)
                .findFirst()
                .orElseThrow()
                .id();
        assertThat(sketchGeometry().entity(textId).value(3)).isCloseTo(Math.PI / 2, within(1e-9));
        click("sketch-tool-select");
        click("sketch-fit");
        sketchClick(40, 10, false);
        double ringRadius = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var anchor = editor.modelToScreen(new SketchGeometry.Vec(40, 10));
            var unit = editor.modelToScreen(new SketchGeometry.Vec(40, 11));
            return 34 / anchor.distance(unit);
        });
        var beforeRotation = sketchGeometry();
        sketchDrag(40, 10 + ringRadius, 40 - ringRadius, 10, false);
        var rotated = sketchGeometry().entity(textId);
        assertThat(Math.abs(rotated.value(3))).isCloseTo(Math.PI, within(1e-9));
        assertThat(rotated.point(SketchGeometry.Part.POINT)).isEqualTo(new SketchGeometry.Vec(40, 10));
        text("sketch-rotation-angle", "-44");
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entity(textId).value(3)).isCloseTo(Math.toRadians(-44), within(1e-9));
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entity(textId)).isEqualTo(rotated);
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(beforeRotation);
        var outlinePoint = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var geometry = editor.controller().definition();
            var outline = geometry.curves(geometry.entity(textId)).getLast();
            return editor.modelToScreen(outline.at(.5));
        });
        doubleClick(outlinePoint);
        text("sketch-edit-text-content", "OC");
        checkTextAngleBounds("sketch-edit-text-angle");
        text("sketch-edit-text-angle", "181");
        key(KeyCode.ENTER);
        text("sketch-edit-text-angle", "-30");
        choice("sketch-edit-text-style", 3);
        choice("sketch-edit-text-horizontal", 1);
        choice("sketch-edit-text-vertical", 2);
        text("sketch-edit-text-height", "7");
        fx(() -> {
            Screenshot.save(
                    node("#sketch-edit-text-height").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-text-formatting.png"));
            return null;
        });
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entity(textId).text().content()).isEqualTo("OC");
        assertThat(sketchGeometry().entity(textId).value(3)).isCloseTo(Math.toRadians(-30), within(1e-9));
        assertThat(sketchGeometry().entity(textId).text().style()).isEqualTo(3);
        assertThat(sketchGeometry().entity(textId).value(2)).isEqualTo(7);
        assertThat(sketchGeometry().entity(textId).text().horizontal().name()).isEqualTo("CENTER");
        assertThat(sketchGeometry().entity(textId).text().vertical().name()).isEqualTo("MIDDLE");
        click("sketch-fit");
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-types-splines-text-dark.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        click("extrude");
        ready();
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(4);
        var file = directory.resolve("splines and editable text.vxb");
        save(file);
        var saved = document();
        click("undo");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().isEmpty())).isTrue();
        click("redo");
        ready();
        assertThat(document()).isEqualTo(saved);
        open(file);
        ready();
        assertThat(document()).isEqualTo(saved);
        Files.writeString(
                artifacts.resolve("sketch-types-cli-inspection.txt"),
                cli("designer", "inspect", file.toString(), "--point", "5,5,2"));
    }

    @Test
    void tangentCirclesAndAssociativeTextPathsUseRealControls() throws Exception {
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-construction");
        click("sketch-tool-line");
        sketchClick(0, 0, false);
        sketchClick(50, 0, false);
        sketchReady();
        click("sketch-tool-line");
        sketchClick(0, 0, false);
        sketchClick(0, 50, false);
        sketchReady();
        var lines = sketchGeometry().entities();
        click("sketch-construction");
        sketchReference(lines.get(0).id());
        sketchReference(lines.get(1).id());
        sketchType(SketchTools.Tool.CIRCLE_TWO_TANGENT);
        sketchClick(8, 8, false);
        sketchReady();
        var circle = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.CIRCLE)
                .findFirst()
                .orElseThrow();
        assertThat(circle.point(SketchGeometry.Part.CENTER).distance(new SketchGeometry.Vec(5, 5)))
                .isCloseTo(0, org.assertj.core.data.Offset.offset(.05));
        click("sketch-construction");
        click("sketch-tool-arc");
        sketchClick(30, 20, false);
        sketchClick(50, 20, false);
        sketchClick(30, 40, false);
        sketchReady();
        click("sketch-construction");
        String arc = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.ARC)
                .findFirst()
                .orElseThrow()
                .id();
        sketchType(SketchTools.Tool.TEXT_ON_PATH);
        text("sketch-text-content", "CAD");
        checkTextAngleBounds("sketch-text-angle");
        text("sketch-text-height", "4");
        sketchClick(50, 20, false);
        sketchReady();
        assertThat(fx(() -> ((ComboBox<?>) node("#sketch-edit-text-path")).getValue()))
                .isEqualTo(arc);
        key(KeyCode.ESCAPE);
        var text = sketchGeometry().entities().stream()
                .filter(e -> e.kind() == SketchGeometry.Kind.TEXT)
                .findFirst()
                .orElseThrow();
        assertThat(text.text().pathId()).isEqualTo(arc);
        var before = sketchGeometry().curves(text).getFirst().at(0);
        sketchDrag(30, 20, 35, 20, false);
        assertThat(before.distance(sketchGeometry().curves(text).getFirst().at(0)) > 4)
                .isTrue();
        var geometry = sketchGeometry();
        var anchor = SketchText.anchor(geometry, geometry.entity(text.id()));
        var guide = geometry.entity(arc);
        var slideTo = guide.at(.25);
        var pointer = slideTo.plus(guide.derivative(.25).unit().normal().times(3));
        sketchDrag(anchor.x(), anchor.y(), pointer.x(), pointer.y(), false);
        sketchReady();
        var moved = sketchGeometry();
        assertThat(moved.entity(text.id()).value(1)).isCloseTo(0, within(.01));
        assertThat(SketchText.anchor(moved, moved.entity(text.id())).distance(slideTo))
                .isLessThan(.6);
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-types-tangent-and-path-text.png"));
            return null;
        });
        sketchReference(text.id());
        click("sketch-edit-text");
        choice("sketch-edit-text-path", 0);
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entity(text.id()).text().pathId()).isEqualTo("");
        sketchReference(text.id());
        click("sketch-edit-text");
        text("sketch-edit-text-content", "CAM");
        click("sketch-pick-text-path");
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> ((ComboBox<?>) node("#sketch-edit-text-path")).getValue()))
                .isEqualTo("");
        click("sketch-pick-text-path");
        var pick = moved.entity(arc).at(.55);
        sketchClick(pick.x(), pick.y(), false);
        assertThat(fx(() -> ((TextField) node("#sketch-edit-text-content")).getText()))
                .isEqualTo("CAM");
        assertThat(fx(() -> ((ComboBox<?>) node("#sketch-edit-text-path")).getValue()))
                .isEqualTo(arc);
        key(KeyCode.ENTER);
        sketchReady();
        assertThat(sketchGeometry().entity(text.id()).text().pathId()).isEqualTo(arc);
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entity(text.id()).text().pathId()).isEmpty();
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entity(text.id()).text().pathId()).isEqualTo(arc);
        click("constraint-finish");
        ready();
        click("extrude");
        ready();
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(4);
        var saved = document();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        sketchType(SketchTools.Tool.CONIC);
        sketchClick(0, 0, false);
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
        assertThat(document()).isEqualTo(saved);
    }

    @Test
    void constrainedSketchDimensionsConflictsHistoryAndFilesUseRealControls() throws Exception {
        choice("appearance", 1);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-rectangle");
        sketchClick(0, 0, false);
        sketchClick(60, 40, false);
        sketchReady();
        sketchClick(0, 0, false);
        click("constraint-fix");
        sketchReady();
        sketchClick(30, 0, false);
        sketchDimension(0, "60");
        sketchClick(0, 20, false);
        sketchDimension(0, "40");
        assertThat(fx(() -> ((Label) node("#sketch-solve-status")).getText())).isEqualTo("Fully constrained");
        // A second measurement on the fixed edge is a live, read-only annotation.
        sketchClick(12, 0, false);
        assertThat(fx(() -> node("#sketch-dimension-value").isDisabled())).isTrue();
        click("sketch-apply-dimension");
        sketchReady();
        var reference = sketchGeometry().constraints().getLast();
        assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.referenceDimension(reference))
                .isTrue();
        assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.measuredValue(sketchGeometry(), reference))
                .isCloseTo(60, within(1e-6));
        assertThat(fx(() -> node("#sketch-dimension-value").isDisabled())).isTrue();
        assertThat(fx(() -> node("#sketch-apply-dimension").isDisabled())).isTrue();
        assertThat(fx(() -> node("#constraint-finish").isDisabled())).isFalse();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-reference-dimension.png"));
            return null;
        });
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().constraints()).doesNotContain(reference);
        click("sketch-redo");
        sketchReady();
        assertThat(sketchGeometry().constraints()).contains(reference);
        sketchType(SketchTools.Tool.CIRCLE_CENTER);
        sketchNumericPoint(10, 10);
        sketchNumericPoint(12, 10);
        sketchReady();
        var circleId = sketchGeometry().entities().stream()
                .filter(entity -> entity.kind() == SketchGeometry.Kind.CIRCLE)
                .findFirst()
                .orElseThrow()
                .id();
        sketchReference(circleId);
        sketchDimension(5, "4");
        // Dimension annotations can overlap the origin; choose the point references explicitly.
        click("sketch-clear-selection");
        sketchReference(circleId + ".center");
        sketchReference("origin.point");
        sketchDimension(2, "10");
        sketchDimension(3, "10");
        assertThat(fx(() -> ((Label) node("#sketch-solve-status")).getText())).isEqualTo("Fully constrained");
        assertThat(document().features().size())
                .as("Sketch editing stays transient until Finish")
                .isEqualTo(0);
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-constraints-light.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        assertThat(((Feature.Sketch) document().features().getFirst()).profile())
                .isInstanceOf(Feature.Constrained.class);
        click("extrude");
        ready();
        text("extrude-distance", "8");
        key(KeyCode.ENTER);
        ready();
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(0.01));
        Path file = directory.resolve("GUI constrained plate.vxb");
        save(file);
        var saved = DocumentReader.load(file);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(document()).isEqualTo(saved);
        String inspection = cli("designer", "inspect", file.toString(), "--point", "10,10,4");
        assertThat(inspection.contains("contains=false")).isTrue();
        assertThat(cli("designer", "inspect", file.toString(), "--point", "30,20,4")
                        .contains("contains=true"))
                .isTrue();
        choice("appearance", 2);
        click("history-0");
        click("edit-sketch-constraints");
        sketchReady();
        int widthIndex = fx(() -> {
            var values = ((SketchEditor) node("#sketch-editor"))
                    .controller()
                    .definition()
                    .constraints();
            for (int i = 0; i < values.size(); i++) {
                if (values.get(i).type() == SketchGeometry.Type.LENGTH
                        && values.get(i).refs().getFirst().entityId().endsWith("bottom")) {
                    return i;
                }
            }
            throw new AssertionError("Missing width dimension");
        });
        click("sketch-constraints");
        key(KeyCode.HOME);
        for (int i = 0; i < widthIndex; i++) key(KeyCode.DOWN);
        text("sketch-dimension-value", "80");
        click("sketch-apply-dimension");
        sketchReady();
        assertThat(fx(() -> ((Label) node("#sketch-solve-status")).getText())).isEqualTo("Fully constrained");
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-constraints-dark.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        assertThat(volume()).isCloseTo((80 * 40 - 4 * Math.PI) * 8, org.assertj.core.data.Offset.offset(0.01));
        assertThat(document().features().getFirst().id())
                .isEqualTo(saved.features().getFirst().id());
        click("undo");
        ready();
        assertThat(document()).isEqualTo(saved);
        click("redo");
        ready();
        assertThat(volume()).isCloseTo((80 * 40 - 4 * Math.PI) * 8, org.assertj.core.data.Offset.offset(0.01));
        var beforeCancel = fx(() -> workbench.controller().snapshot());
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-line");
        sketchClick(10, 10, false);
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .definition()
                        .entities()
                        .isEmpty()))
                .isTrue();
        click("constraint-cancel");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(beforeCancel);
        Files.copy(file, artifacts.resolve("gui-constrained-plate.vxb"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(artifacts.resolve("constrained-cli-inspection.txt"), inspection);
    }

    private void sketchReference(String ref) throws Exception {
        int index = fx(() -> {
            var items = ((ComboBox<?>) node("#sketch-reference")).getItems();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).toString().equals(ref)) {
                    return i;
                }
            }
            throw new AssertionError("Missing sketch reference " + ref);
        });
        choice("sketch-reference", index);
        click("sketch-select-ref");
    }

    @Test
    void inwardFaceExtrusionCutsItsSupportUnlessManuallyOverridden() throws Exception {
        openPrepared("plate-5mm.vxb");
        double original = volume();
        var body = fx(() -> workbench.controller().build().bodies().getFirst());
        var face = body.planarFaces().stream()
                .filter(f -> f.nz() > .99)
                .findFirst()
                .orElseThrow();
        var plane = FaceSupport.attach(body.output(), body.planarFaces(), face.faceIndex());
        fx(() -> {
            workbench.controller().add(new Feature.Sketch("pocket", "profile", plane, new Feature.Circle(10, 10, 4)));
            return null;
        });
        ready();
        click("history-2");
        click("extrude");
        text("extrude-distance", "-2");
        ready();
        assertThat(volume()).isCloseTo(original - 8 * Math.PI, within(.001));
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "inward-face-extrusion.png"));
            return null;
        });
        click("extrude-cut-inward");
        choice("extrude-operation", BodyExtrusion.Operation.NEW_BODY.ordinal());
        ready();
        assertThat(volume()).isCloseTo(original + 8 * Math.PI, within(.001));
        click("extrude-cut-inward");
        text("extrude-distance", "2");
        ready();
        assertThat(volume()).isCloseTo(original + 8 * Math.PI, within(.001));
        text("extrude-distance", "-2");
        ready();
        click("commit-extrusion");
        ready();
        var cut = BodyExtrusion.from(document().features().getLast());
        assertThat(cut.operation()).isEqualTo(BodyExtrusion.Operation.CUT);
        assertThat(cut.target()).isEqualTo(body.output());
        assertThat(volume()).isCloseTo(original - 8 * Math.PI, within(.001));
    }

    @Test
    void sweepPreviewsCommitsAndEditsItsDistance() throws Exception {
        var circle = Sketches.entity("curve", SketchGeometry.Kind.CIRCLE, false, 0, 0, 2);
        var section = new Feature.Sketch(
                "section",
                "profile",
                Feature.Plane.origin("XY"),
                new Feature.Constrained(new SketchGeometry(List.of(circle), List.of(), List.of("curve"))));
        var line = Sketches.entity("spine", SketchGeometry.Kind.LINE, false, 0, 0, 0, 24);
        var path = new Feature.Sketch(
                "path",
                "path-profile",
                new Feature.Plane("path-plane", 0, Transform.rotation(90, 0, 0), null),
                new Feature.Constrained(new SketchGeometry(List.of(line), List.of(), List.of())));
        Path input = directory.resolve("sweep.vxb");
        DocumentWriter.save(new CadDocument("sweep-test", List.of(section, path), 2), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((MenuButton) node("#operations-menu")).show();
            return null;
        });
        fx(() -> {
            var hint = (javafx.scene.text.Text) node("#sweep").lookup(".shortcut-key");
            assertThat(hint).isNotNull();
            assertThat(hint.getText()).isEqualTo("p");
            assertThat(hint.isUnderline()).isTrue();
            ((MenuButton) node("#operations-menu")).hide();
            workbench.viewport().requestFocus();
            workbench
                    .viewport()
                    .fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.P, false, false, false, false));
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            return null;
        });
        fx(() -> {
            ((ComboBox<?>) sweepField("#sweep-section")).getSelectionModel().selectFirst();
            var pathField = (ComboBox<?>) sweepField("#sweep-path");
            pathField
                    .getSelectionModel()
                    .select(pathField.getItems().indexOf(new BodySweep.SketchCurve("path", "spine")));
            sweepDistance().setText("50");
            return null;
        });
        ready();
        assertThat(document().features()).hasSize(2);
        assertThat(fx(() -> workbench.viewport().handleScreenPosition())).isNotNull();
        fx(() -> {
            sweepDistance().setText("50.0");
            assertThat(node("#sweep-apply").isDisabled()).isFalse();
            assertSweepFormulaBounds();
            sweepDistance().setText("= 25 * 2");
            return null;
        });
        ready();
        fx(() -> {
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sweep.png"));
            return null;
        });
        applySweep();
        ready();
        assertThat(BodySweep.from(document().features().getLast()).settings().distance())
                .isEqualTo(.5);
        var selectedProfile = (BodySweep.Profile)
                BodySweep.from(document().features().getLast()).section();
        assertThat(selectedProfile.ref().profileId()).startsWith("profile/region/");
        var distanceTarget =
                new ParameterSet.Target(document().features().getLast().id(), "distance");
        assertThat(document().parameters().binding(distanceTarget)).isEqualTo("= 25 * 2");
        assertThat(volume()).isCloseTo(48 * Math.PI, within(.001));
        Path saved = directory.resolve("saved sweep.vxb");
        DocumentWriter.save(document(), saved, false);
        fx(() -> workbench.controller().openOriginal(saved)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            ((Button) node("#history-2")).fire();
            ((Button) node("#edit-sweep")).fire();
            return null;
        });
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (fx(() -> stage.getScene().lookup("#sweep-tabs")) == null && System.nanoTime() < deadline) {
            Thread.sleep(40);
        }
        fx(() -> {
            assertThat(sweepDistance().getText()).isEqualTo("= 25 * 2");
            sweepDistance().setText("25%");
            return null;
        });
        ready();
        applySweep();
        ready();
        assertThat(document().features()).hasSize(3);
        assertThat(document().parameters().binding(distanceTarget)).isEmpty();
        assertThat(volume()).isCloseTo(24 * Math.PI, within(.001));
    }

    private FormulaField sweepDistance() {
        return (FormulaField) sweepField("#sweep-distance");
    }

    private void assertSweepFormulaBounds() {
        var distance = sweepDistance();
        var rail = (FormulaField) sweepField("#sweep-railDistance");
        var taper = (FormulaField) sweepField("#sweep-taper");
        var twist = (FormulaField) sweepField("#sweep-twist");
        assertThat(distance.bounds()).isEqualTo(new NumericFieldBounds(0, false, 100, true));
        assertThat(rail.bounds()).isEqualTo(distance.bounds());
        assertThat(taper.bounds()).isEqualTo(new NumericFieldBounds(-90, false, 90, false));
        assertThat(twist.bounds()).isEqualTo(new NumericFieldBounds(-3600, true, 3600, true));
        taper.setText("90 deg");
        assertThatThrownBy(taper::value).isInstanceOf(IllegalArgumentException.class);
        assertThat(node("#sweep-apply").isDisabled()).isTrue();
        taper.setExpression("0");
        twist.setText("= pi / 2 rad");
        assertThat(twist.value()).isCloseTo(90, within(1e-8));
        twist.setExpression("0");
    }

    private Node sweepField(String selector) {
        var tabs = (TabPane) node("#sweep-tabs");
        var input = tabs.getTabs().getFirst().getContent().lookup(selector);
        assertThat(input).as(selector).isNotNull();
        return input;
    }

    private void startSweep() throws Exception {
        fx(() -> {
            var menu = (MenuButton) node("#operations-menu");
            var command = menu.getItems().stream()
                    .filter(item -> "sweep".equals(item.getId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(command.isDisable()).isFalse();
            command.fire();
            return null;
        });
    }

    private void applySweep() throws Exception {
        fx(() -> {
            var apply = (Button) node("#sweep-apply");
            assertThat(apply.isDisabled()).isFalse();
            apply.fire();
            return null;
        });
    }

    @Test
    void sweepShowsEachAnalysisAndCommitsANewComponent() throws Exception {
        var section = new Feature.Sketch("section", "circle", Feature.Plane.origin("XY"), new Feature.Circle(0, 0, 4));
        var curve = Sketches.entity("spine", SketchGeometry.Kind.LINE, false, 0, 0, 0, 24);
        var path = new Feature.Sketch(
                "path",
                "path-profile",
                new Feature.Plane("path-plane", 0, Transform.rotation(90, 0, 0), null),
                new Feature.Constrained(new SketchGeometry(List.of(curve), List.of(), List.of())));
        Path input = directory.resolve("sweep-analysis.vxb");
        DocumentWriter.save(new CadDocument("sweep-analysis-test", List.of(section, path), 2), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        startSweep();
        fx(() -> {
            ((ComboBox<?>) sweepField("#sweep-section")).getSelectionModel().selectFirst();
            ((ComboBox<?>) sweepField("#sweep-path")).getSelectionModel().selectFirst();
            ((ComboBox<?>) sweepField("#sweep-operation"))
                    .getSelectionModel()
                    .select(BodySweep.Operation.NEW_COMPONENT.ordinal());
            ((TabPane) node("#sweep-tabs")).getSelectionModel().select(1);
            return null;
        });
        for (var mode : List.of(SweepAnalysis.ZEBRA, SweepAnalysis.CURVATURE, SweepAnalysis.ISOCURVES)) {
            fx(() -> {
                var tabs = (TabPane) node("#sweep-tabs");
                var analysis = (ComboBox<?>) tabs.getTabs().get(1).getContent().lookup("#sweep-analysis");
                analysis.getSelectionModel().select(mode.ordinal());
                return null;
            });
            ready();
            assertThat(fx(() -> workbench.controller().build().sweepAnalysis())).hasSize(1);
            assertThat(document().features()).hasSize(2);
            if (mode == SweepAnalysis.ZEBRA) assertZebraChangesWithView();
            fx(() -> {
                Screenshot.save(
                        stage.getScene(),
                        Path.of(
                                System.getProperty("voxelbrew.ui.artifacts"),
                                "sweep-" + mode.name().toLowerCase(Locale.ROOT) + ".png"));
                return null;
            });
        }
        applySweep();
        ready();
        var definition = BodySweep.from(document().features().getLast());
        assertThat(definition.operation()).isEqualTo(BodySweep.Operation.NEW_COMPONENT);
        String id = document().features().getLast().id();
        assertThat(fx(() -> workbench.controller().build().bodyComponents())).containsEntry(id + ".body", id);
        assertThat(fx(() -> workbench.controller().build().sweepAnalysis())).isEmpty();
    }

    private void assertZebraChangesWithView() throws Exception {
        fx(() -> {
            var scene = (SubScene) node("#viewport-scene");
            var group = (Group) scene.getRoot().lookup("#sweep-analysis-result");
            assertThat(group).isNotNull();
            var view = (javafx.scene.shape.MeshView) group.getChildren().getFirst();
            var mesh = (javafx.scene.shape.TriangleMesh) view.getMesh();
            var before = mesh.getTexCoords().toArray(null);
            var bands = new HashSet<Integer>();
            for (int i = 0; i < before.length; i += 2) bands.add((int) (before[i] * 32));
            assertThat(bands).hasSizeGreaterThan(2);
            workbench.viewport().standardView("Right");
            workbench.viewport().layout();
            assertThat(mesh.getTexCoords().toArray(null)).isNotEqualTo(before);
            return null;
        });
    }

    @Test
    void sweepEditingPicksTheBodyBeforeALaterFillet() throws Exception {
        var plane = Feature.Plane.origin("XY");
        var rectangle = new Feature.Sketch("base", "profile", plane, new Feature.Rectangle(12, 0, 10, 10));
        var box = new Feature.Extrude("box", new Feature.ProfileRef("base", "profile"), 10);
        var source = new Feature.BodyRef("box", "body");
        var section = new Feature.Sketch("section", "circle", plane, new Feature.Circle(0, 0, 4));
        var line = Sketches.entity("spine", SketchGeometry.Kind.LINE, false, 0, 0, 0, 10);
        var path = new Feature.Sketch(
                "path",
                "path-profile",
                new Feature.Plane("path-plane", 0, Transform.rotation(90, 0, 0), null),
                new Feature.Constrained(new SketchGeometry(List.of(line), List.of(), List.of())));
        var sweep = new BodySweep(
                        new BodySweep.Profile(new Feature.ProfileRef("section", "circle")),
                        new BodySweep.SketchCurve("path", "spine"),
                        null,
                        new BodySweep.Settings(1, false, false, BodySweep.Orientation.PERPENDICULAR, 0, 0),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("sweep");
        var fillet = new Feature.EdgeFinish("fillet", source, Feature.EdgeFinish.Kind.FILLET, 1, List.of(1));
        var file = directory.resolve("sweep-before-fillet.vxb");
        DocumentWriter.save(
                new CadDocument("sweep-before-fillet", List.of(rectangle, box, section, path, sweep, fillet), 6),
                file,
                false);
        fx(() -> workbench.controller().openOriginal(file)).get(20, TimeUnit.SECONDS);
        ready();
        var finished = new Feature.BodyRef("fillet", "body");
        assertThat(fx(() -> workbench.viewport().displayedBodyOutput("box.body")))
                .isEqualTo(finished);
        fx(() -> {
            ((Button) node("#history-4")).fire();
            ((Button) node("#edit-sweep")).fire();
            return null;
        });
        awaitPrinterControl("#sweep-tabs");
        ready();
        fx(() -> {
            var tabs = (TabPane) node("#sweep-tabs");
            ((Button) tabs.getTabs().getFirst().getContent().lookup("#sweep-path-pick")).fire();
            assertThat(workbench.viewport().displayedBodyOutput("box.body")).isEqualTo(source);
            return null;
        });
        ready();
        assertThat(fx(() -> workbench.viewport().displayedBodyOutput("box.body")))
                .isEqualTo(source);
        fx(() -> {
            ((Button) node("#cancel-tool")).fire();
            return null;
        });
        ready();
        assertThat(fx(() -> workbench.viewport().displayedBodyOutput("box.body")))
                .isEqualTo(finished);
    }

    @Test
    void loftPreviewsOrderedSketchSectionsAndCommitsOnlyOnApply() throws Exception {
        var loft = fx(() -> ((MenuButton) node("#operations-menu"))
                .getItems().stream()
                        .filter(item -> "loft".equals(item.getId()))
                        .findFirst()
                        .orElseThrow());
        assertThat(fx(loft::isDisable)).isTrue();
        key(KeyCode.T);
        assertThat(fx(() -> workbench.lookup("#loft-section"))).isNull();
        var features = List.<Feature>of(
                new Feature.Sketch(
                        "bottom", "profile", Feature.Plane.origin("XY"), new Feature.Rectangle(-10, -10, 20, 20)),
                new Feature.Sketch("top", "profile", new Feature.Plane("top-plane", 15), new Feature.Circle(0, 0, 12)));
        Path input = directory.resolve("loft.vxb");
        fx(() -> {
            workbench.controller().add(features.getFirst());
            return null;
        });
        ready();
        assertThat(fx(loft::isDisable)).isTrue();
        DocumentWriter.save(new CadDocument("loft-test", features, features.size()), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        assertThat(fx(loft::isDisable)).isFalse();
        click("operations-menu");
        assertLoftShortcutCaption("Loft", "t");
        key(KeyCode.ESCAPE);
        key(KeyCode.T);
        assertThat(fx(() -> node("#loft-apply").isDisabled())).isTrue();
        click("cancel-tool");
        click("loft");
        fx(() -> {
            assertThat(node("#loft-apply").isDisabled()).isTrue();
            assertThat(workbench.lookup("#loft-preview")).isNull();
            var inputChoice = (ComboBox<?>) node("#loft-section");
            var add = (Button) node("#loft-add-section");
            inputChoice.getSelectionModel().selectFirst();
            add.fire();
            inputChoice.getSelectionModel().selectFirst();
            add.fire();
            assertThat(node("#loft-apply").isDisabled()).isFalse();
            assertThat(workbench.controller().hasPreview()).isTrue();
            return null;
        });
        ready();
        fx(() -> {
            assertThat(workbench.controller().build().bodies()).hasSize(1);
            ((Button) node("#loft-remove-section")).fire();
            assertThat(node("#loft-apply").isDisabled()).isTrue();
            assertThat(workbench.controller().hasPreview()).isFalse();
            return null;
        });
        ready();
        fx(() -> {
            assertThat(workbench.controller().build().bodies()).isEmpty();
            ((ComboBox<?>) node("#loft-section")).getSelectionModel().selectFirst();
            ((Button) node("#loft-add-section")).fire();
            return null;
        });
        ready();
        var firstPreview = fx(() -> workbench.controller().build());
        fx(() -> {
            ((Button) node("#loft-move-up")).fire();
            assertThat(((ListView<?>) node("#loft-sections")).getItems().getFirst())
                    .isEqualTo(new BodyLoft.SketchSection(new Feature.ProfileRef("top", "profile")));
            return null;
        });
        ready();
        fx(() -> {
            assertThat(workbench.controller().snapshot().document().features()).hasSize(2);
            assertThat(workbench.controller().build()).isNotSameAs(firstPreview);
            assertThat(workbench.controller().build().bodies()).hasSize(1);
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "loft.png"));
            ((Button) node("#loft-apply")).fire();
            return null;
        });
        ready();
        fx(() -> {
            var saved = workbench.controller().snapshot().document().features();
            assertThat(saved).hasSize(3);
            assertThat(BodyLoft.matches(saved.getLast())).isTrue();
            assertThat(workbench.controller().build().bodies()).hasSize(1);
            return null;
        });
    }

    @Test
    void polishLoftMenuUsesParenthesesWhenTheShortcutIsAbsentFromItsName() throws Exception {
        ready();
        click("operations-menu");
        assertLoftShortcutCaption("Wyciągnięcie złożone (T)", "T");
    }

    private void assertLoftShortcutCaption(String expected, String letter) throws Exception {
        fx(() -> {
            var item = node("#loft");
            var caption = (HBox) item.lookup(".shortcut-caption");
            assertThat(caption).isNotNull();
            var fragments = caption.getChildren().stream()
                    .map(javafx.scene.text.Text.class::cast)
                    .toList();
            assertThat(fragments)
                    .extracting(javafx.scene.text.Text::getText)
                    .satisfies(parts -> assertThat(String.join("", parts)).isEqualTo(expected));
            assertThat(fragments)
                    .filteredOn(javafx.scene.text.Text::isUnderline)
                    .extracting(javafx.scene.text.Text::getText)
                    .containsExactly(letter);
            return null;
        });
    }

    @Test
    void joinBodiesCombinesViewportAndListSelection() throws Exception {
        var features = new java.util.ArrayList<Feature>();
        for (int i = 0; i < 3; i++) {
            String sketch = "join-sketch-" + i;
            features.add(new Feature.Sketch(
                    sketch, "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(i * 8, 0, 10, 10)));
            features.add(new Feature.Extrude("join-source-" + i, new Feature.ProfileRef(sketch, "rectangle"), 10));
        }
        Path input = directory.resolve("join bodies.vxb");
        DocumentWriter.save(new CadDocument("join-test", features, features.size()), input, false);
        fx(() -> workbench.controller().openOriginal(input)).get(20, TimeUnit.SECONDS);
        ready();
        fx(() -> {
            workbench.viewport().standardView("Top");
            return null;
        });
        click("join-bodies-command");
        assertThat(fx(() -> node("#join-apply").isDisabled())).isTrue();
        var viewportSelected = new CountDownLatch(1);
        fx(() -> {
            var list = (javafx.scene.layout.VBox) node("#join-bodies");
            var first = (CheckBox) list.getChildren().getFirst();
            first.selectedProperty().addListener((observable, previous, selected) -> {
                if (selected) viewportSelected.countDown();
            });
            var point = workbench.viewport().modelToScreen(new Point3D(4, 5, 10));
            assertThat(point).isNotNull();
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        assertThat(viewportSelected.await(5, TimeUnit.SECONDS)).isTrue();
        fx(() -> {
            var list = (javafx.scene.layout.VBox) node("#join-bodies");
            assertThat(node("#join-apply").isDisabled()).isTrue();
            ((CheckBox) list.getChildren().get(1)).fire();
            ((CheckBox) list.getChildren().get(2)).fire();
            assertThat(node("#join-apply").isDisabled()).isFalse();
            return null;
        });
        click("join-keep-originals");
        fx(() -> {
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "join-bodies.png"));
            return null;
        });
        click("join-apply");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies())).hasSize(4);
        var join =
                dev.voxelbrew.engine.model.BodyJoin.from(document().features().getLast());
        assertThat(join.bodies()).hasSize(3);
        assertThat(join.keepOriginals()).isTrue();
    }

    @Test
    void extrudeCanJoinAndThenEditTheSameFeatureIntoABlindCut() throws Exception {
        var prepared = PreparedDocuments.copy("plate-5mm.vxb", directory);
        fx(() -> workbench.controller().open(prepared)).get(20, TimeUnit.SECONDS);
        ready();
        double original = volume();
        fx(() -> {
            workbench
                    .controller()
                    .add(new Feature.Sketch(
                            "mark", "mark-profile", new Feature.Plane("mark-top", 5), new Feature.Circle(10, 10, 4)));
            return null;
        });
        ready();
        click("history-2");
        click("extrude");
        fx(() -> {
            var operations = (ComboBox<?>) node("#extrude-operation");
            var root = operations.getScene().getRoot();
            root.applyCss();
            root.layout();
            assertThat(operations.getButtonCell().getGraphic()).isNotNull();
            operations.show();
            return null;
        });
        fx(() -> {
            var operations = (ComboBox<?>) node("#extrude-operation");
            var skin = (javafx.scene.control.skin.ComboBoxListViewSkin<?>) operations.getSkin();
            var popup = skin.getPopupContent().getScene().getRoot();
            popup.applyCss();
            popup.layout();
            var rows = skin.getPopupContent().lookupAll(".list-cell").stream()
                    .map(row -> (javafx.scene.control.ListCell<?>) row)
                    .filter(cell -> !cell.isEmpty())
                    .toList();
            assertThat(rows).hasSize(3).allSatisfy(cell -> {
                assertThat(cell.getText()).isNotBlank();
                assertThat(cell.getGraphic()).isNotNull();
            });
            Screenshot.save(
                    skin.getPopupContent().getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "extrusion-operation-icons.png"));
            operations.hide();
            return null;
        });
        choice("extrude-operation", 1);
        text("extrude-distance", "2");
        ready();
        click("commit-extrusion");
        ready();
        assertThat(volume()).isCloseTo(original + 8 * Math.PI, within(.001));
        click("history-3");
        click("operation-references");
        choice("extrude-operation", 2);
        assertThat(fx(() -> ((FormulaField) workbench.lookup("#repair-output")).expressionType()))
                .isEqualTo(FormulaField.ExpressionType.STRING);
        fx(() -> {
            ((FormulaField) node("#repair-output")).setText("=\"bo\"+\"dy\"");
            return null;
        });
        click("repair");
        ready();
        text("dimension-distance", "-2");
        click("apply-distance");
        ready();
        assertThat(volume()).isCloseTo(original - 8 * Math.PI, within(.001));
    }

    @Test
    void sketchFilletRoundsTheSelectedRectangleCorner() throws Exception {
        ready();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        fx(() -> {
            for (String operation : List.of("fillet", "rectangular", "mirror", "circular")) {
                var button = (Button) node("#sketch-operation-" + operation);
                assertThat(button.getGraphic()).isNotNull();
                assertThat(button.getText()).isNullOrEmpty();
                assertThat(button.getAccessibleText()).isNotBlank();
                assertThat(button.getTooltip().getText()).startsWith(button.getAccessibleText());
            }
            return null;
        });
        click("sketch-tool-rectangle");
        sketchClick(0, 0, false);
        sketchClick(40, 30, false);
        sketchReady();
        click("sketch-tool-select");
        sketchClick(20, 30, false);
        sketchClick(40, 15, true);
        click("sketch-operation-fillet");
        text("sketch-fillet-radius", "6");
        click("sketch-fillet");
        sketchReady();
        assertThat(sketchGeometry().entities())
                .filteredOn(e -> e.kind() == SketchGeometry.Kind.ARC)
                .singleElement()
                .satisfies(arc -> assertThat(arc.value(2)).isCloseTo(6, within(1e-6)));
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-fillet.png"));
            return null;
        });
        click("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry().entities()).hasSize(4);
    }

    @Test
    void sketchDirectionalSelectionAndControlClicksUseRealGestures() throws Exception {
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var center = canvas.localToScreen(canvas.getWidth() / 2, canvas.getHeight() / 2);
            assertThat(editor.modelToScreen(new SketchGeometry.Vec(0, 0)).distance(center))
                    .isLessThan(0.01);
            editor.controller()
                    .edit(new SketchGeometry(
                            List.of(
                                    Sketches.entity("inside", SketchGeometry.Kind.LINE, false, 20, 15, 30, 25),
                                    Sketches.entity("crossing", SketchGeometry.Kind.LINE, false, 5, 20, 50, 20)),
                            List.of(),
                            List.of("inside", "crossing")));
            return null;
        });
        sketchReady();
        click("sketch-tool-select");
        var emptySelection = fx(() -> ((Label) node("#sketch-selection")).getText());
        var origin = new SketchGeometry.Vec(20, 15);
        var target = fx(() -> ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(25, 20)));
        var beforePan = sketchGeometry();
        sketchDrag(20, 15, 25, 20, false, MouseButton.SECONDARY);
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .modelToScreen(origin)
                        .distance(target)))
                .isLessThan(2.0);
        assertThat(sketchGeometry()).isEqualTo(beforePan);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo(emptySelection);
        // Drag from screen-left to screen-right for containment and reverse for crossing.
        sketchDrag(18, 10, 26, 28, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo(emptySelection);
        sketchDrag(26, 28, 18, 10, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo("inside\ncrossing");
        sketchDrag(16, 10, 34, 30, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo("inside");
        sketchDrag(34, 30, 16, 10, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo("inside\ncrossing");
        fx(() -> {
            robot.keyPress(KeyCode.CONTROL);
            return null;
        });
        try {
            sketchClick(23, 18, false);
        } finally {
            fx(() -> {
                robot.keyRelease(KeyCode.CONTROL);
                return null;
            });
        }
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo("crossing");
        click("sketch-tool-line");
        sketchClick(-12, 15, false);
        sketchDrag(16, 10, 34, 30, false);
        assertThat(fx(() -> ((Label) node("#sketch-selection")).getText())).isEqualTo("inside");
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .definition()
                        .entities()
                        .size()))
                .isEqualTo(2);
        click("constraint-cancel");
    }

    private void sketchDrag(double x, double y, double toX, double toY, boolean cancel) throws Exception {
        sketchDrag(x, y, toX, toY, cancel, MouseButton.PRIMARY);
    }

    private void sketchDrag(double x, double y, double toX, double toY, boolean cancel, MouseButton button)
            throws Exception {
        var positions = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            return new javafx.geometry.Point2D[] {
                editor.modelToScreen(new SketchGeometry.Vec(x, y)),
                editor.modelToScreen(new SketchGeometry.Vec(toX, toY))
            };
        });
        fx(() -> {
            robot.mouseMove(Math.round(positions[0].getX()), Math.round(positions[0].getY()));
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mousePress(button);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mouseMove(Math.round(positions[1].getX()), Math.round(positions[1].getY()));
            return null;
        });
        Thread.sleep(180);
        if (cancel) key(KeyCode.ESCAPE);
        var released = new CountDownLatch(1);
        javafx.event.EventHandler<MouseEvent> releaseObserved = event -> {
            if (event.getButton() == button) released.countDown();
        };
        var canvas = fx(() -> node("#sketch-canvas"));
        try {
            fx(() -> {
                canvas.addEventFilter(MouseEvent.MOUSE_RELEASED, releaseObserved);
                robot.mouseRelease(button);
                return null;
            });
            assertThat(released.await(10, TimeUnit.SECONDS))
                    .as("Native sketch mouse release was not delivered")
                    .isTrue();
        } finally {
            // This FX dispatch also waits until the release handler has submitted its solve.
            fx(() -> {
                canvas.removeEventFilter(MouseEvent.MOUSE_RELEASED, releaseObserved);
                return null;
            });
        }
        sketchReady();
    }

    @Test
    void sketchDragsLineAndRectangleEdgesAndResizesCircleRim() throws Exception {
        ready();
        fireSketchButton("constrained-sketch");
        fireSketchButton("choose-plane-xy");
        sketchReady();
        var geometry = Sketches.rectangle("box", 5, 28, 20, 16, false)
                .add(Sketches.entity("edge", SketchGeometry.Kind.LINE, false, 5, 10, 25, 10))
                .add(Sketches.entity("circle", SketchGeometry.Kind.CIRCLE, false, 45, 28, 8));
        var width = SketchConstraints.positionLabel(
                SketchConstraints.create(
                        geometry,
                        "edge-length",
                        SketchGeometry.Type.LENGTH,
                        List.of(geometry.entity("edge").ref()),
                        20),
                new SketchGeometry.Vec(15, 3));
        var dimensioned = geometry.add(width);
        fx(() -> {
            ((SketchEditor) node("#sketch-editor")).controller().edit(dimensioned);
            return null;
        });
        sketchReady();
        fireSketchButton("sketch-fit");
        dispatchSketchDrag(15, 10, 21, 15, false);
        assertThat(sketchGeometry().entity("edge").at(0).distance(new SketchGeometry.Vec(11, 15)))
                .isLessThan(0.6);
        assertThat(sketchGeometry().entity("edge").at(1).distance(new SketchGeometry.Vec(31, 15)))
                .isLessThan(0.6);
        var movedWidth = sketchGeometry().constraints().stream()
                .filter(c -> c.id().equals(width.id()))
                .findFirst()
                .orElseThrow();
        assertThat(SketchConstraints.labelPosition(movedWidth).orElseThrow().distance(new SketchGeometry.Vec(21, 8)))
                .isLessThan(0.6);
        dispatchSketchDrag(15, 44, 21, 49, false);
        assertThat(sketchGeometry().entity("box-bottom").at(0).distance(new SketchGeometry.Vec(11, 33)))
                .isLessThan(0.6);
        var beforeCircleDrag = sketchGeometry();
        dispatchSketchDrag(53, 28, 58, 28, true);
        assertThat(sketchGeometry()).isEqualTo(beforeCircleDrag);
        dispatchSketchDrag(53, 28, 58, 28, false);
        var circle = sketchGeometry().entity("circle");
        assertThat(circle.point(SketchGeometry.Part.CENTER)).isEqualTo(new SketchGeometry.Vec(45, 28));
        assertThat(circle.value(2)).isCloseTo(13, within(0.6));
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "sketch-curve-drag.png"));
            return null;
        });
        fireSketchButton("sketch-undo");
        sketchReady();
        assertThat(sketchGeometry()).isEqualTo(beforeCircleDrag);
        fireSketchButton("constraint-cancel");
    }

    private void fireSketchButton(String id) throws Exception {
        fx(() -> {
            ((ButtonBase) node("#" + id)).fire();
            return null;
        });
    }

    private void dispatchSketchDrag(double x, double y, double toX, double toY, boolean cancel) throws Exception {
        fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var canvas = (javafx.scene.canvas.Canvas) node("#sketch-canvas");
            var start = editor.modelToScreen(new SketchGeometry.Vec(x, y));
            var end = editor.modelToScreen(new SketchGeometry.Vec(toX, toY));
            dispatchSketchMouse(canvas, start, MouseEvent.MOUSE_PRESSED);
            dispatchSketchMouse(canvas, end, MouseEvent.MOUSE_DRAGGED);
            if (cancel) {
                canvas.fireEvent(
                        new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
            }
            dispatchSketchMouse(canvas, end, MouseEvent.MOUSE_RELEASED);
            return null;
        });
        sketchReady();
    }

    private void dispatchSketchMouse(
            javafx.scene.canvas.Canvas canvas, Point2D screen, javafx.event.EventType<MouseEvent> type) {
        var local = canvas.screenToLocal(screen);
        canvas.fireEvent(new MouseEvent(
                canvas,
                canvas,
                type,
                local.getX(),
                local.getY(),
                screen.getX(),
                screen.getY(),
                MouseButton.PRIMARY,
                1,
                false,
                false,
                false,
                false,
                type != MouseEvent.MOUSE_RELEASED,
                false,
                false,
                false,
                false,
                false,
                new PickResult(canvas, new Point3D(local.getX(), local.getY(), 0), 0)));
    }

    @Test
    void sketchPointDragsCurvatureAndRegularPolygonsUseRealControls() throws Exception {
        choice("appearance", 1);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-line");
        sketchClick(10, 10, false);
        sketchClick(30, 10, false);
        sketchReady();
        var before =
                fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition());
        sketchDrag(30, 10, 35, 15, true);
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition()))
                .isEqualTo(before);
        sketchDrag(30, 10, 35, 15, false);
        var moved =
                fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition());
        var screenError = fx(() -> {
            var editor = (SketchEditor) node("#sketch-editor");
            var end = editor.modelToScreen(moved.entities().getFirst().at(1));
            return end.distance(editor.modelToScreen(new SketchGeometry.Vec(35, 15)));
        });
        assertThat(screenError)
                .as("Dragged endpoint distance from the pointer in pixels")
                .isLessThan(1.5);
        assertThat(moved.entities().getFirst().at(1).y())
                .isCloseTo(moved.entities().getFirst().at(0).y(), org.assertj.core.data.Offset.offset(1e-6));
        click("sketch-undo");
        sketchReady();
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition()))
                .isEqualTo(before);
        click("sketch-redo");
        sketchReady();
        click("constraint-cancel");
        assertThat(document().features().isEmpty()).isTrue();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-arc");
        sketchClick(0, 0, false);
        sketchClick(10, 0, false);
        sketchClick(0, 10, false);
        sketchReady();
        click("sketch-fit");
        // Fitting the arc centers its positive quadrant. Pan to leave room for the spline on the other side.
        sketchDrag(0, 0, 5, 0, false, MouseButton.SECONDARY);
        click("sketch-tool-spline");
        sketchClick(0, 10, false);
        sketchClick(-3, 10, false);
        sketchClick(-8, 6, false);
        sketchClick(-10, 0, false);
        sketchReady();
        String arcId = fx(() -> ((SketchEditor) node("#sketch-editor"))
                .controller().definition().entities().stream()
                        .filter(e -> e.kind() == SketchGeometry.Kind.ARC)
                        .findFirst()
                        .orElseThrow()
                        .id());
        String splineId = fx(() -> ((SketchEditor) node("#sketch-editor"))
                .controller().definition().entities().stream()
                        .filter(e -> e.kind() == SketchGeometry.Kind.SPLINE)
                        .findFirst()
                        .orElseThrow()
                        .id());
        sketchReference(arcId);
        click("constraint-fix");
        sketchReady();
        click("sketch-clear-selection");
        sketchReference(arcId + ".end");
        sketchReference(splineId + ".start");
        click("constraint-curvature");
        sketchReady();
        var geometry =
                fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition());
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor")).controller().canFinish()))
                .as(fx(() -> ((Label) node("#sketch-error")).getText()))
                .isTrue();
        assertThat(geometry.constraints().stream().anyMatch(c -> c.type() == SketchGeometry.Type.CURVATURE))
                .isTrue();
        assertThat(geometry.entity(arcId)
                        .at(1)
                        .distance(geometry.entity(splineId).at(0)))
                .isCloseTo(0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(geometry.entity(splineId).curvature(0))
                .isCloseTo(geometry.entity(arcId).curvature(1), org.assertj.core.data.Offset.offset(1e-8));
        click("sketch-tool-line");
        sketchClick(-10, 0, false);
        sketchClick(10, 0, false);
        sketchReady();
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-spline-curvature.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        click("extrude");
        ready();
        key(KeyCode.ENTER);
        ready();
        assertThat(volume() > 100).isTrue();
        choice("appearance", 2);
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        click("sketch-tool-polygon");
        sketchClick(30, 20, false);
        sketchClick(45, 20, false);
        sketchReady();
        geometry = fx(() -> ((SketchEditor) node("#sketch-editor")).controller().definition());
        assertThat(geometry.entities().size()).isEqualTo(6);
        assertThat(geometry.constraints().getFirst().type()).isEqualTo(SketchGeometry.Type.POLYGON);
        assertThat(fx(() -> ((SketchEditor) node("#sketch-editor"))
                        .controller()
                        .result()
                        .degreesOfFreedom()))
                .isEqualTo(4);
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("sketch-regular-polygon.png"));
            return null;
        });
        click("constraint-finish");
        ready();
        assertThat(document().features().size()).isEqualTo(3);
        click("undo");
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        click("redo");
        ready();
        assertThat(document().features().size()).isEqualTo(3);
    }

    private void cubeClick(String region, ViewOrientation expected) throws Exception {
        fx(() -> {
            var polygon = (Polygon) node("#view-cube-" + region);
            double x = 0, y = 0;
            var points = polygon.getPoints();
            for (int i = 0; i < points.size(); i += 2) {
                x += points.get(i);
                y += points.get(i + 1);
            }
            robot.mouseMove(polygon.localToScreen(x * 2 / points.size(), y * 2 / points.size()));
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(60);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(180);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .as(region)
                .isEqualTo(expected);
    }

    @Test
    void gridDragRotatesWithoutTakingOverPickingSketchesOrDocumentHistory() throws Exception {
        ready();
        var empty = fx(() -> workbench.controller().snapshot());
        var background = fx(() -> {
            var viewport = workbench.viewport();
            return viewport.localToScreen(viewport.getWidth() * 0.25, viewport.getHeight() * 0.7);
        });
        primaryDrag(background, 40, 24);
        assertOrbit(
                ViewOrientation.HOME.dragged(40, 24), "An empty document's grid can be grabbed and rotated right/down");
        assertThat(fx(() -> node("#viewport-scene").getCursor()))
                .as("Releasing a grid drag restores the cursor")
                .isEqualTo(Cursor.DEFAULT);
        primaryDrag(background, -40, -24);
        assertOrbit(ViewOrientation.HOME, "Reverse drag returns to the original view");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(empty);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();

        openPrepared("rectangle-0.vxb");
        var top = fx(() -> workbench.viewport().orientationProperty().get());
        double fittedWidth = fx(() -> workbench
                .viewport()
                .modelToScreen(new Point3D(0, 0, 0))
                .distance(workbench.viewport().modelToScreen(new Point3D(60, 0, 0))));
        // At Fit the sketch stroke is subpixel on the Linux test display. Zoom in
        // before picking its curve so Robot rounding cannot hit the adjacent grid.
        fx(() -> {
            robot.mouseMove(workbench.viewport().modelToScreen(new Point3D(30, 20, 0)));
            robot.mouseWheel(-8);
            return null;
        });
        Thread.sleep(200);
        assertThat(fx(() -> workbench
                                .viewport()
                                .modelToScreen(new Point3D(0, 0, 0))
                                .distance(workbench.viewport().modelToScreen(new Point3D(60, 0, 0))))
                        > fittedWidth)
                .as("Zoom enlarges the curve before native picking")
                .isTrue();
        primaryDrag(fx(() -> workbench.viewport().modelToScreen(new Point3D(30, 0, .04))), 80, 24);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .as("A drag that starts on a sketch does not become a grid orbit")
                .isEqualTo(top);
        primaryDrag(
                fx(() -> workbench
                        .viewport()
                        .modelToScreen(new Point3D(30, 0, .04))
                        .add(0, 2)),
                40,
                12);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .as("A small screen-space picking tolerance protects thin curves after viewport resizing")
                .isEqualTo(top);
        click("menu-fit");
        click("extrude");
        ready();
        key(KeyCode.ENTER);
        ready();
        save(directory.resolve("grid navigation.vxb"));
        click("export-notification-close");
        click("view-cube-home");
        modelClick(30, 20, 5);
        var selection = fx(() -> ((Label) workbench.lookup(".selection-title")).getText());
        assertThat(selection.startsWith("Face"))
                .as("Single-click still picks a face")
                .isTrue();
        var saved = fx(() -> workbench.controller().snapshot());
        var facePoint = new Point3D(30, 20, 5);
        var facePress = fx(() -> workbench.viewport().modelToScreen(facePoint));
        primaryDrag(facePress, 40, 24);
        assertOrbit(ViewOrientation.HOME.dragged(40, 24), "Dragging from a body rotates the view");
        assertThat(fx(() -> workbench.viewport().modelToScreen(facePoint).distance(facePress)))
                .as("The pressed face point stays fixed during the orbit")
                .isLessThan(2);
        click("view-cube-home");
        primaryDrag(fx(() -> workbench.viewport().modelToScreen(new Point3D(-15, 10, 0))), 40, 24);
        assertOrbit(ViewOrientation.HOME.dragged(40, 24), "Grid rotation also works with a model present");
        assertThat(fx(() -> ((Label) workbench.lookup(".selection-title")).getText()))
                .as("Releasing a grid drag does not change selection")
                .isEqualTo(selection);
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(saved);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        fx(() -> {
            Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "grid-orbit.png"));
            return null;
        });

        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        var drawingView = fx(() -> workbench.viewport().orientationProperty().get());
        click("sketch-tool-rectangle");
        var drawingPoint =
                fx(() -> ((SketchEditor) node("#sketch-editor")).modelToScreen(new SketchGeometry.Vec(0, 0)));
        primaryDrag(drawingPoint, 40, 24);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .as("Drawing in the sketch editor cannot orbit the underlying model")
                .isEqualTo(drawingView);
        key(KeyCode.ESCAPE);
        click("constraint-cancel");
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(saved);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
    }

    @Test
    void viewCubeSnapsOrbitsAndFitsWithoutChangingTheDocument() throws Exception {
        openPrepared("plate-5mm.vxb");
        save(directory.resolve("navigation.vxb"));
        click("export-notification-close");
        var snapshot = fx(() -> workbench.controller().snapshot());
        click("view-cube-home");
        var point = new Point3D(60, 40, 5);
        var homeProjection = fx(() -> workbench.viewport().modelToScreen(point));
        cubeClick("right", ViewOrientation.named("Right"));
        cubeClick("front-right", ViewOrientation.lookingFrom(1, -1, 0));
        cubeClick("front", ViewOrientation.named("Front"));
        cubeClick("front-right", ViewOrientation.lookingFrom(1, -1, 0));
        cubeClick("right", ViewOrientation.named("Right"));
        cubeClick("back-right", ViewOrientation.lookingFrom(1, 1, 0));
        cubeClick("back", ViewOrientation.named("Back"));
        cubeClick("back-left", ViewOrientation.lookingFrom(-1, 1, 0));
        cubeClick("left", ViewOrientation.named("Left"));
        cubeClick("top-left", ViewOrientation.lookingFrom(-1, 0, 1));
        cubeClick("top", ViewOrientation.named("Top"));
        cubeClick("top-front", ViewOrientation.lookingFrom(0, -1, 1));
        cubeClick("front", ViewOrientation.named("Front"));
        cubeClick("bottom-front", ViewOrientation.lookingFrom(0, -1, -1));
        cubeClick("bottom", ViewOrientation.named("Bottom"));
        cubeClick("bottom-front", ViewOrientation.lookingFrom(0, -1, -1));
        cubeClick("front", ViewOrientation.named("Front"));
        cubeClick("top-front-right", ViewOrientation.lookingFrom(1, -1, 1));
        var beforeOrbit = fx(() -> List.copyOf(((Polygon) node("#view-cube-top")).getPoints()));
        var beforePan = fx(() -> workbench.viewport().modelToScreen(point));
        navigate(false);
        assertThat(fx(() -> List.copyOf(((Polygon) node("#view-cube-top")).getPoints())))
                .as("Middle drag does not rotate the cube")
                .isEqualTo(beforeOrbit);
        assertThat(beforePan.distance(fx(() -> workbench.viewport().modelToScreen(point))) > 2)
                .isTrue();
        var orientation = fx(() -> workbench.viewport().orientationProperty().get());
        navigate(true);
        fx(() -> {
            robot.mouseWheel(4);
            return null;
        });
        Thread.sleep(200);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get()))
                .as("Pan and zoom do not rotate the cube")
                .isEqualTo(orientation);
        assertThat(homeProjection.distance(fx(() -> workbench.viewport().modelToScreen(point))) > 2)
                .isTrue();
        click("view-cube-home");
        assertThat(homeProjection.distance(fx(() -> workbench.viewport().modelToScreen(point))))
                .isCloseTo(0, org.assertj.core.data.Offset.offset(0.01));
        var beforeDrag = fx(() -> workbench.viewport().modelToScreen(point));
        fx(() -> {
            var face = node("#view-cube-back");
            var bounds = face.localToScreen(face.getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mouseMove(robot.getMouseX() + 30, robot.getMouseY() + 20);
            return null;
        });
        Thread.sleep(150);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(180);
        assertThat(beforeDrag.distance(fx(() -> workbench.viewport().modelToScreen(point))) > 2)
                .as("Dragging cube orbits the main view")
                .isTrue();
        assertOrbit(
                ViewOrientation.HOME.dragged(30, 20),
                "Right/down drag follows the pointer and must not also snap on release");
        click("view-cube-menu");
        assertThat(fx(() -> ((MenuButton) node("#view-cube-menu")).isShowing())).isTrue();
        key(KeyCode.DOWN);
        key(KeyCode.DOWN);
        key(KeyCode.ENTER);
        assertThat(fx(() -> workbench.viewport().orientationProperty().get())).isEqualTo(ViewOrientation.named("Top"));
        // The sketch editor owns input while the design viewport is disabled.
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(workbench::isDisabled)).isTrue();
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
        click("constraint-cancel");
        click("view-cube-home");
        modelClick(30, 20, 5);
        assertThat(fx(() ->
                        ((Label) workbench.lookup(".selection-title")).getText().startsWith("Face")))
                .as("Model picking still works around the overlay")
                .isTrue();
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        for (int palette = 1; palette <= 2; palette++) {
            choice("appearance", palette);
            String name = palette == 1 ? "view-cube-light.png" : "view-cube-dark.png";
            fx(() -> {
                Screenshot.save(stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), name));
                return null;
            });
        }
    }

    @Test
    void fullReferenceWorkflowWithIndependentCliAndExternalExporter() throws Exception {
        rectangle(0);
        click("extrude");
        ready();
        text("extrude-distance", "5");
        key(KeyCode.ENTER);
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        circle();
        click("cut");
        click("cut-confirm");
        ready();
        assertThat(volume()).isCloseTo(11937.168146928205, org.assertj.core.data.Offset.offset(0.01));
        Path file = directory.resolve("GUI reference.vxb");
        save(file);
        var before = DocumentReader.load(file);
        Path cliFile = directory.resolve("CLI reference.vxb");
        Files.copy(file, cliFile);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(document()).isEqualTo(before);
        click("history-1");
        text("dimension-distance", "8");
        key(KeyCode.ENTER);
        ready();
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(0.01));
        click("history-cursor");
        key(KeyCode.HOME);
        key(KeyCode.RIGHT);
        key(KeyCode.RIGHT);
        key(KeyCode.RIGHT);
        ready();
        assertThat(document().cursor()).isEqualTo(3);
        assertThat(volume()).isCloseTo(19200, org.assertj.core.data.Offset.offset(0.01));
        key(KeyCode.RIGHT);
        ready();
        assertThat(document().cursor()).isEqualTo(4);
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(0.01));
        click("undo");
        ready();
        assertThat(volume()).isCloseTo(11937.168146928205, org.assertj.core.data.Offset.offset(0.01));
        click("redo");
        ready();
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(0.01));
        click("save");
        ready();
        assertThat(document().features().stream().map(Feature::id).toList())
                .isEqualTo(before.features().stream().map(Feature::id).toList());
        click("workspace-print");
        click("print-add");
        ready();
        click("workspace-design");
        Path exported = directory.resolve("GUI reference.3mf");
        click("export");
        chooseExporter("3mf");
        assertThat(fx(() -> ((ComboBox<?>) node("#export-space")).getValue())).isEqualTo("BUILD_PLATE");
        text("export-path", exported.toString());
        click("export-confirm");
        ready();
        assertThat(Files.size(exported) > 500).isTrue();
        Path external = directory.resolve("external report.txt");
        click("export");
        chooseExporter("document-probe");
        text("file-path", external.toString());
        click("file-confirm");
        ready();
        assertThat(Files.readString(external).startsWith("document=")).isTrue();
        cli(
                "designer",
                "feature",
                "set",
                cliFile.toString(),
                "--feature",
                before.features().get(1).id(),
                "--field",
                "distance",
                "--value",
                "8");
        assertThat(DocumentReader.load(file)).isEqualTo(DocumentReader.load(cliFile));
        String inspection = cli("designer", "inspect", file.toString(), "--point", "10,10,4");
        assertThat(inspection.contains("volume=19099.469035085127")).isTrue();
        assertThat(inspection.contains("contains=false")).isTrue();
        assertThat(inspection.contains(
                        "bounds=0.000000000,0.000000000,0.000000000,60.000000000,40.000000000,8.000000000"))
                .isTrue();
        assertThat(cli("designer", "inspect", file.toString(), "--point", "30,20,4")
                        .contains("contains=true"))
                .isTrue();
        standardView(0);
        modelClick(30, 20, 8);
        assertThat(fx(() ->
                        ((Label) workbench.lookup(".selection-title")).getText().startsWith("Face")))
                .isTrue();
        var selectedTree = fx(() -> ((TreeView<?>) node("#model-tree"))
                .getSelectionModel()
                .getSelectedItem()
                .getValue()
                .toString());
        assertThat(selectedTree).isEqualTo("Body 1");
        var navigationDocument = document();
        var point = new Point3D(60, 40, 8);
        var beforeOrientation =
                fx(() -> workbench.viewport().orientationProperty().get());
        var beforePan = fx(() -> workbench.viewport().modelToScreen(point));
        navigate(false);
        var afterMiddlePan = fx(() -> workbench.viewport().modelToScreen(point));
        assertThat(fx(() -> workbench.viewport().orientationProperty().get())).isEqualTo(beforeOrientation);
        assertThat(beforePan.distance(afterMiddlePan) > 2)
                .as("Middle drag pans the view")
                .isTrue();
        navigate(true);
        var afterPan = fx(() -> workbench.viewport().modelToScreen(point));
        assertThat(afterMiddlePan.distance(afterPan) > 2)
                .as("Right drag pans the view")
                .isTrue();
        fx(() -> {
            robot.mouseWheel(4);
            return null;
        });
        Thread.sleep(250);
        assertThat(afterPan.distance(fx(() -> workbench.viewport().modelToScreen(point))) > 2)
                .as("Zoom changes projection")
                .isTrue();
        assertThat(document()).isEqualTo(navigationDocument);
        standardView(1);
        standardView(0);
        click("menu-fit");
        Path artifacts = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        Files.createDirectories(artifacts);
        choice("appearance", 1);
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("workbench-light.png"));
            return null;
        });
        choice("appearance", 2);
        fx(() -> {
            Screenshot.save(stage.getScene(), artifacts.resolve("workbench-dark.png"));
            return null;
        });
        assertThat(Arrays.equals(
                        Files.readAllBytes(artifacts.resolve("workbench-light.png")),
                        Files.readAllBytes(artifacts.resolve("workbench-dark.png"))))
                .isFalse();
        Files.copy(file, artifacts.resolve("gui-reference-8mm.vxb"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(exported, artifacts.resolve("gui-reference.3mf"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(external, artifacts.resolve("external-provider.txt"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(artifacts.resolve("cli-inspection.txt"), inspection);
    }

    @Test
    void customSpacerCreationEditingAndMissingPluginRecoveryUseRealControls() throws Exception {
        click("custom-feature");
        choice("custom-type", 1); // Sorted descriptors: failed fixture, then the spacer.
        text("custom-innerDiameter", "30");
        click("custom-add");
        assertThat(document().features().isEmpty()).isTrue();
        assertThat(fx(() -> ((Label) node("#custom-error")).getText().contains("innerDiameter")))
                .isTrue();
        assertThat(fx(() -> node("#custom-innerDiameter").getStyleClass().contains("invalid")))
                .isTrue();
        click("custom-cancel");
        assertThat(fx(() -> workbench.controller().snapshot().canUndo())).isFalse();
        click("custom-feature");
        choice("custom-type", 1);
        text("custom-height", "5");
        click("custom-add");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        assertThat(volume()).isCloseTo(Math.PI * 96 * 5, org.assertj.core.data.Offset.offset(0.01));
        assertThat(fx(() -> ((Button) node("#history-0")).getText().contains("spacer")))
                .isTrue();
        text("dimension-height", "8");
        key(KeyCode.ENTER);
        ready();
        assertThat(volume()).isCloseTo(Math.PI * 96 * 8, org.assertj.core.data.Offset.offset(0.01));
        click("undo");
        ready();
        assertThat(volume()).isCloseTo(Math.PI * 96 * 5, org.assertj.core.data.Offset.offset(0.01));
        click("redo");
        ready();
        Path file = directory.resolve("GUI spacer.vxb");
        save(file);
        var before = DocumentReader.load(file);
        Path plugins = directory.resolve("plugins with spaces"), jar = plugins.resolve("provider.jar");
        fx(() -> {
            workbench.close();
            return null;
        });
        workbench.whenClosed().toCompletableFuture().get(20, TimeUnit.SECONDS);
        Files.delete(jar);
        fx(() -> {
            workbench = Workbench.create(stage, plugins);
            stage.setScene(workbench.createScene(964, 648));
            stage.toFront();
            stage.requestFocus();
            return null;
        });
        Thread.sleep(1200);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(fx(() -> workbench.controller().build().valid())).isFalse();
        assertThat(volume()).isCloseTo(0, org.assertj.core.data.Offset.offset(0.0));
        assertDesignRejectsMeshExport("Rebuild failed");
        click("save");
        ready();
        assertThat(DocumentReader.load(file)).isEqualTo(before);
        Files.copy(Path.of(System.getProperty("voxelbrew.test.plugin")), jar);
        click("history-0");
        click("custom-rebuild");
        ready();
        assertThat(fx(() -> workbench.controller().canExport())).isTrue();
        assertThat(volume()).isCloseTo(Math.PI * 96 * 8, org.assertj.core.data.Offset.offset(0.01));
        assertThat(document()).isEqualTo(before);
        click("workspace-print");
        click("print-add");
        ready();
        click("workspace-design");
        Path exported = directory.resolve("GUI spacer.3mf");
        click("export");
        chooseExporter("3mf");
        assertThat(fx(() -> ((ComboBox<?>) node("#export-space")).getValue())).isEqualTo("BUILD_PLATE");
        text("export-path", exported.toString());
        click("export-confirm");
        ready();
        assertThat(Files.size(exported) > 500).isTrue();
        assertThat(cli("designer", "inspect", file.toString(), "--point", "0,0,4", "--plugin-dir", plugins.toString())
                        .contains("contains=false"))
                .isTrue();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "custom-spacer.png"));
            return null;
        });
    }

    private void assertOrbit(ViewOrientation expected, String message) throws Exception {
        var actual = fx(() -> workbench.viewport().orientationProperty().get());
        // Robot rounds the drag endpoints to native pixels, including on scaled displays.
        var tolerance = org.assertj.core.data.Offset.offset(1.0);
        assertThat(actual.tilt()).as(message).isCloseTo(expected.tilt(), tolerance);
        assertThat(actual.orbit()).as(message).isCloseTo(expected.orbit(), tolerance);
    }

    private void primaryDrag(Point2D start, double dx, double dy) throws Exception {
        fx(() -> {
            robot.mouseMove(start);
            return null;
        });
        Thread.sleep(120);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        try {
            Thread.sleep(100);
            fx(() -> {
                robot.mouseMove(start.add(dx, dy));
                return null;
            });
            Thread.sleep(150);
        } finally {
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
        }
        Thread.sleep(180);
    }

    private void navigate(boolean pan) throws Exception {
        fx(() -> {
            var bounds = workbench.viewport().localToScreen(workbench.viewport().getBoundsInLocal());
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            robot.mousePress(pan ? MouseButton.SECONDARY : MouseButton.MIDDLE);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            robot.mouseMove(robot.getMouseX() + 60, robot.getMouseY() + 35);
            return null;
        });
        Thread.sleep(150);
        fx(() -> {
            robot.mouseRelease(pan ? MouseButton.SECONDARY : MouseButton.MIDDLE);
            return null;
        });
        Thread.sleep(150);
    }

    @Test
    void signedExtrusionDragAndEscapeHaveExactUndoSemantics() throws Exception {
        openPrepared("rectangle-12.vxb");
        click("extrude");
        ready();
        text("extrude-distance", "-3");
        key(KeyCode.ENTER);
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        try (var evaluation = Evaluator.evaluate(document())) {
            var bounds = evaluation.bodies().getFirst().solid().bounds();
            assertThat(bounds.minZ()).isCloseTo(9, org.assertj.core.data.Offset.offset(0.001));
            assertThat(bounds.maxZ()).isCloseTo(12, org.assertj.core.data.Offset.offset(0.001));
        }
        click("undo");
        ready();
        click("history-0");
        click("extrude");
        ready();
        var before = document();
        fx(() -> {
            var point = workbench.viewport().handleScreenPosition();
            assertThat(point).isNotNull();
            robot.mouseMove(point);
            robot.mousePress(MouseButton.PRIMARY);
            robot.mouseMove(point.getX(), point.getY() - 60);
            return null;
        });
        Thread.sleep(200);
        key(KeyCode.ESCAPE);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        ready();
        assertThat(document()).isEqualTo(before);
        assertThat(fx(() -> workbench.controller().hasPreview())).isFalse();
        click("history-0");
        click("extrude");
        ready();
        fx(() -> {
            var point = workbench.viewport().handleScreenPosition();
            robot.mouseMove(point);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(100);
        fx(() -> {
            var point = workbench.viewport().handleScreenPosition();
            robot.mouseMove(point.getX(), point.getY() - 70);
            return null;
        });
        Thread.sleep(200);
        fx(() -> {
            robot.mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        assertThat(((Feature.Extrude) document().features().getLast()).distance() > 5)
                .isTrue();
        click("undo");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        click("redo");
        ready();
        assertThat(document().features().size()).isEqualTo(2);
    }

    @Test
    void invalidDimensionsAndBrokenInputRepairStayEditable() throws Exception {
        openLegacyRectangle();
        var original = document();
        text("dimension-width", "NaN");
        key(KeyCode.ENTER);
        assertThat(document()).isEqualTo(original);
        assertThat(fx(() -> ((Label) node("#tool-error")).getText().contains("finite")))
                .isTrue();
        var sketch = (Feature.Sketch) original.features().getFirst();
        var broken = new CadDocument(
                "broken", List.of(sketch, new Feature.Extrude("bad", new Feature.ProfileRef("missing", "none"), 8)), 2);
        Path file = directory.resolve("broken.vxb");
        DocumentWriter.save(broken, file, false);
        // Open through the actual file action after saving the current document to avoid an
        // unrelated prompt.
        save(directory.resolve("scratch.vxb"));
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(fx(() -> workbench.controller().build().valid())).isFalse();
        assertThat(fx(() -> workbench.controller().build().bodies().isEmpty())).isTrue();
        click("history-1");
        assertThat(fx(() -> ((javafx.scene.layout.VBox) node("#feature-diagnostics"))
                        .getChildren()
                        .isEmpty()))
                .isFalse();
        choice("repair-sketch", 0);
        click("repair");
        ready();
        assertThat(volume()).isCloseTo(19200, org.assertj.core.data.Offset.offset(0.01));
        assertThat(document().features().getLast().id()).isEqualTo("bad");
        assertThat(fx(() -> ((javafx.scene.layout.VBox) node("#feature-diagnostics"))
                        .getChildren()
                        .isEmpty()))
                .isTrue();
    }

    @Test
    void searchableSketchTypesSupportKeyboardSelectionAndCancellation() throws Exception {
        ready();
        key(KeyCode.K);
        click("choose-plane-xy");
        sketchReady();
        key(KeyCode.M);
        assertThat(fx(() -> ((TextField) node("#sketch-type-search")).getText()))
                .isEqualTo("");
        text("sketch-type-search", "CiRcLe");
        assertThat(fx(() ->
                        ((ListView<?>) node("#sketch-type-results")).getItems().size()))
                .isEqualTo(5);
        text("sketch-type-search", "no such tool");
        assertThat(fx(() -> node("#sketch-type-confirm").isDisabled())).isTrue();
        key(KeyCode.ESCAPE);
        assertThat(sketchGeometry().entities().isEmpty()).isTrue();
        click("sketch-create-type");
        text("sketch-type-search", "2-point rectangle");
        key(KeyCode.ENTER);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(60, 40);
        assertThat(sketchGeometry().entities().size()).isEqualTo(4);
        click("constraint-cancel");
        ready();
    }

    @Test
    void operationsMenuBuildsAndEditsSolidPatterns() throws Exception {
        openPrepared("plate-5mm.vxb");
        int count = fx(() -> workbench.controller().build().bodies().size());
        click("body-rectangular");
        assertThat(fx(() -> workbench.lookup("#pattern-rows"))).isInstanceOf(FormulaField.class);
        text("pattern-rows", "=1+1");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-pattern-inspector.png"));
            return null;
        });
        click("pattern-apply");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(count + 3);
        click("body-circular");
        click("pattern-apply");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(count + 6);
        click("body-mirror");
        text("pattern-step", "5+5");
        click("pattern-apply");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(count + 7);
        fx(() -> {
            var source = workbench.controller().build().bodies().getFirst();
            workbench.controller().renameBody(source.id(), "Boazeria");
            return null;
        });
        ready();
        assertThat(fx(() -> {
                    var tree = (TreeView<?>) node("#model-tree");
                    return java.util.stream.IntStream.range(0, tree.getExpandedItemCount())
                            .mapToObj(i -> tree.getTreeItem(i).getValue().toString())
                            .filter(name -> name.startsWith("Boazeria"))
                            .toList();
                }))
                .containsExactly(
                        "Boazeria",
                        "Boazeria 2",
                        "Boazeria 3",
                        "Boazeria 4",
                        "Boazeria 5",
                        "Boazeria 6",
                        "Boazeria 7",
                        "Boazeria 8");
        fx(() -> {
            Screenshot.save(
                    stage.getScene(), Path.of(System.getProperty("voxelbrew.ui.artifacts"), "pattern-body-names.png"));
            return null;
        });
        click("history-" + (document().features().size() - 1));
        assertThat(fx(() -> ((InspectorDetails) node(".inspector-details")).getRowCount()))
                .isEqualTo(3);
        click("edit-body-pattern");
        assertThat(fx(() -> ((FormulaField) workbench.lookup("#pattern-step")).getText()))
                .isEqualTo("5+5");
        text("pattern-step", "15");
        click("pattern-apply");
        ready();
        assertThat(BodyPattern.from(document().features().getLast()).firstStep())
                .isEqualTo(15);
        assertThat(document()
                        .parameters()
                        .binding(new ParameterSet.Target(
                                document().features().getLast().id(), "step")))
                .isEmpty();
        click("operations-menu");
        fx(() -> {
            Screenshot.save(
                    node("#body-circular").getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "body-pattern-menu.png"));
            return null;
        });
        key(KeyCode.ESCAPE);
    }

    @Test
    void escapeClearsDesignerBodySelection() throws Exception {
        openPrepared("plate-5mm.vxb");
        var snapshot = fx(() -> workbench.controller().snapshot());
        var body = fx(() -> findBodyView(
                workbench.viewport(),
                "body-" + workbench.controller().build().bodies().getFirst().id()));
        var normal = fx(() -> ((javafx.scene.paint.PhongMaterial) body.getMaterial()).getDiffuseColor());
        bodyTreeClick("Body 1", MouseButton.PRIMARY, 1);
        assertThat(fx(() -> ((javafx.scene.paint.PhongMaterial) body.getMaterial()).getDiffuseColor()))
                .isNotEqualTo(normal);
        key(KeyCode.ESCAPE);
        assertThat(fx(() ->
                        ((TreeView<?>) node("#model-tree")).getSelectionModel().getSelectedIndex()))
                .isEqualTo(-1);
        assertThat(fx(() -> ((javafx.scene.paint.PhongMaterial) body.getMaterial()).getDiffuseColor()))
                .isEqualTo(normal);
        assertThat(fx(() -> workbench.lookup("#body-material-name"))).isNull();
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(snapshot);
    }

    @Test
    void keyboardModelingNavigationAndSketchDraftsRespectFocusAndModalBoundaries() throws Exception {
        ready();
        click("operations-menu");
        fx(() -> {
            var menu = (MenuButton) node("#operations-menu");
            assertThat(revolveMenuItem().isDisable())
                    .as("Revolve requires a profile or planar face")
                    .isTrue();
            for (var id : List.of("extrude", "split-body")) {
                var item = menu.getItems().stream()
                        .filter(value -> id.equals(value.getId()))
                        .findFirst()
                        .orElseThrow();
                assertThat(item.getAccelerator())
                        .as("Visible operation shortcut: " + id)
                        .isEqualTo(KeyboardShortcuts.primary(id));
                assertThat(node("#" + id)).isNotNull();
            }
            return null;
        });
        key(KeyCode.ESCAPE);
        key(KeyCode.R);
        assertThat(fx(() -> workbench.lookup("#revolve-profile"))).isNull();
        click("menu-fit");
        key(KeyCode.E);
        assertThat(fx(() -> workbench.lookup("#extrude-distance")))
                .as("Disabled extrusion stays unavailable")
                .isNull();
        shortcut(KeyCode.E, false);
        assertThat(fx(workbench::isDisabled))
                .as("An empty design can still use document exporters")
                .isTrue();
        assertThat(fx(() -> node("#export-format"))).isNotNull();
        key(KeyCode.ESCAPE);
        assertThat(fx(workbench::isDisabled))
                .as("Cancelling export restores the workbench")
                .isFalse();
        assertThat(fx(() -> workbench.lookup("#rectangle"))).isNull();
        assertThat(fx(() -> workbench.lookup("#circle"))).isNull();
        var empty = fx(() -> workbench.controller().snapshot());
        key(KeyCode.B);
        key(KeyCode.C);
        assertThat(fx(() -> workbench.controller().snapshot())).isEqualTo(empty);
        assertThat(fx(workbench::isDisabled))
                .as("B/C on an empty document keep the workbench enabled")
                .isFalse();
        key(KeyCode.K);
        click("choose-plane-xy");
        sketchReady();
        assertShortcutCaption("sketch-tool-rectangle", "Rectangle", "R");
        assertShortcutCaption("sketch-tool-circle", "Circle", "C");
        assertShortcutCaption("sketch-tool-select", "Select (V)", "V");
        assertShortcutCaption("sketch-tool-polygon", "Polygon", "g");
        saveShortcutLabels("en-light");
        sketchType(SketchTools.Tool.RECTANGLE_TWO_POINT);
        sketchNumericPoint(0, 0);
        sketchNumericPoint(60, 40);
        click("constraint-finish");
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        var rectangle = document();
        click("menu-fit");
        key(KeyCode.E);
        text("extrude-distance", "=30+30");
        shortcut(KeyCode.Z, false);
        assertThat(document()).as("Typing undo must not remove a CAD feature").isEqualTo(rectangle);
        assertThat(fx(() -> ((TextField) node("#extrude-distance")).getText())).isNotEqualTo("=30+30");
        shortcut(KeyCode.Y, false);
        assertThat(fx(() -> ((TextField) node("#extrude-distance")).getText())).isEqualTo("=30+30");
        text("extrude-distance", "circle");
        assertThat(fx(() -> workbench.lookup("#sketch-diameter")))
                .as("Letters stay in the field")
                .isNull();
        text("extrude-distance", "0");
        key(KeyCode.ESCAPE);
        click("menu-fit");
        key(KeyCode.E);
        assertThat(fx(() -> node("#extrude-distance"))).isNotNull();
        key(KeyCode.ESCAPE);
        assertThat(document())
                .as("Cancelled extrusion creates no history entry")
                .isEqualTo(rectangle);
        click("menu-fit");
        key(KeyCode.E);
        text("extrude-distance", "-5");
        key(KeyCode.ENTER);
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        assertThat(volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(.01));
        click("menu-fit");
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document().features().size()).isEqualTo(1);
        shortcut(KeyCode.Z, true);
        ready();
        assertThat(document().features().size()).isEqualTo(2);
        var part = document();
        for (var entry : Map.of(
                        KeyCode.DIGIT0,
                        "Isometric",
                        KeyCode.DIGIT1,
                        "Top",
                        KeyCode.DIGIT2,
                        "Front",
                        KeyCode.DIGIT3,
                        "Right",
                        KeyCode.DIGIT4,
                        "Back",
                        KeyCode.DIGIT5,
                        "Left",
                        KeyCode.DIGIT6,
                        "Bottom")
                .entrySet()) {
            key(entry.getKey());
            assertThat(fx(() -> workbench.viewport().orientationProperty().get().name()))
                    .isEqualTo(entry.getValue());
        }
        key(KeyCode.F);
        assertThat(document()).as("Navigation must not edit the document").isEqualTo(part);
        save(directory.resolve("keyboard-workspace.vxb"));
        shortcut(KeyCode.DIGIT2, false);
        assertThat(fx(() -> ((TabPane) node("#workspaces"))
                        .getSelectionModel()
                        .getSelectedItem()
                        .getId()))
                .isEqualTo("workspace-print");
        key(KeyCode.K);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-editor")))
                .as("Design tools are inactive in Print")
                .isNull();
        shortcut(KeyCode.DIGIT1, false);
        shortcut(KeyCode.P, true);
        assertThat(fx(() -> node("#parameters-cancel"))).isNotNull();
        shortcut(KeyCode.N, false);
        assertThat(document()).isEqualTo(part);
        click("parameters-cancel");
        shortcut(KeyCode.E, false);
        assertThat(fx(() -> node("#export-format"))).isNotNull();
        key(KeyCode.ESCAPE);
        click("menu-fit");
        key(KeyCode.K);
        click("choose-plane-xy");
        sketchReady();
        assertThat(fx(() -> stage.getScene().lookup("#constraint-plane"))).isNull();
        key(KeyCode.R);
        sketchClick(0, 0, false);
        sketchClick(20, 10, false);
        sketchReady();
        assertThat(sketchGeometry().entities().size()).isEqualTo(4);
        shortcut(KeyCode.Z, false);
        sketchReady();
        assertThat(sketchGeometry().entities().isEmpty()).isTrue();
        shortcut(KeyCode.Y, false);
        sketchReady();
        assertThat(sketchGeometry().entities().size()).isEqualTo(4);
        assertThat(document()).as("Sketch undo/redo stays in the draft").isEqualTo(part);
        int constraints = sketchGeometry().constraints().size();
        assertThat(constraints > 0).isTrue();
        click("sketch-constraints");
        key(KeyCode.HOME);
        key(KeyCode.DELETE);
        sketchReady();
        assertThat(sketchGeometry().constraints().size())
                .as("Delete works on the focused constraint list")
                .isEqualTo(constraints - 1);
        shortcut(KeyCode.Z, false);
        sketchReady();
        assertThat(sketchGeometry().constraints().size()).isEqualTo(constraints);
        openShortcutHelp();
        assertThat(fx(() -> node("#keyboard-shortcuts-list"))).isNotNull();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "keyboard-shortcuts-light.png"));
            return null;
        });
        shortcut(KeyCode.ENTER, false);
        assertThat(document()).as("Help overlay blocks finish-sketch").isEqualTo(part);
        closeShortcutHelp();
        shortcut(KeyCode.ENTER, false);
        ready();
        assertThat(document().features().size())
                .as("Finish sketch commits exactly one operation")
                .isEqualTo(3);
        click("menu-fit");
        shortcut(KeyCode.Z, false);
        ready();
        assertThat(document()).isEqualTo(part);
        click("history-cursor");
        key(KeyCode.HOME);
        ready();
        assertThat(document().cursor()).isEqualTo(0);
        key(KeyCode.K);
        assertThat(fx(() -> stage.getScene().lookup("#sketch-editor")))
                .as("Rollback blocks new features")
                .isNull();
        shortcut(KeyCode.E, false);
        assertThat(fx(() -> node("#export-format")))
                .as("Rollback still allows document exporters")
                .isNotNull();
        key(KeyCode.ESCAPE);
        assertDesignRejectsMeshExport("Return timeline cursor to the end");
        fx(() -> {
            node("#history-cursor").requestFocus();
            return null;
        });
        key(KeyCode.END);
        ready();
        assertThat(document()).isEqualTo(part);
        choice("appearance", 2);
        openShortcutHelp();
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "keyboard-shortcuts-dark.png"));
            return null;
        });
        closeShortcutHelp();
        click("constrained-sketch");
        click("choose-plane-xy");
        sketchReady();
        assertShortcutCaption("sketch-tool-rectangle", "Rectangle", "R");
        assertShortcutCaption("sketch-tool-select", "Select (V)", "V");
        saveShortcutLabels("en-dark");
        click("constraint-cancel");
    }

    private void assertShortcutCaption(String id, String expected, String letter) throws Exception {
        fx(() -> {
            var button = (ButtonBase) node("#" + id);
            button.getScene().getRoot().applyCss();
            button.getScene().getRoot().layout();
            var caption = (javafx.scene.layout.HBox) button.lookup(".shortcut-caption");
            assertThat(caption).as(id).isNotNull();
            var fragments = caption.getChildren().stream()
                    .map(javafx.scene.text.Text.class::cast)
                    .toList();
            assertThat(fragments.stream()
                            .map(javafx.scene.text.Text::getText)
                            .collect(java.util.stream.Collectors.joining()))
                    .as(id)
                    .isEqualTo(expected);
            var marked = fragments.stream()
                    .filter(javafx.scene.text.Text::isUnderline)
                    .toList();
            assertThat(marked.size()).as(id).isEqualTo(1);
            assertThat(marked.getFirst().getText()).as(id).isEqualTo(letter);
            assertThat(marked.getFirst().getFill()).as(id).isEqualTo(button.getTextFill());
            assertThat(marked.getFirst().getFont()).as(id).isEqualTo(button.getFont());
            assertThat(button.isMnemonicParsing())
                    .as("Do not register unrelated Alt mnemonics")
                    .isFalse();
            var bounds = button.localToScene(button.getLayoutBounds());
            var textBounds = caption.localToScene(caption.getLayoutBounds());
            assertThat(textBounds.getMinX() >= bounds.getMinX() - 1 && textBounds.getMaxX() <= bounds.getMaxX() + 1)
                    .as("Full caption fits: " + id)
                    .isTrue();
            assertThat(textBounds.getMinY() >= bounds.getMinY() - 1 && textBounds.getMaxY() <= bounds.getMaxY() + 1)
                    .as("Caption height fits: " + id)
                    .isTrue();
            return null;
        });
    }

    private MenuItem revolveMenuItem() {
        return ((MenuButton) node("#operations-menu"))
                .getItems().stream()
                        .filter(item -> "revolve".equals(item.getId()))
                        .findFirst()
                        .orElseThrow();
    }

    private void saveShortcutLabels(String languageAndPalette) throws Exception {
        fx(() -> {
            Screenshot.save(
                    stage.getScene(),
                    Path.of(
                            System.getProperty("voxelbrew.ui.artifacts"),
                            "shortcut-labels-" + languageAndPalette + ".png"));
            return null;
        });
    }

    @Test
    void fileShortcutsAndUnsavedSaveDiscardCancelProtectDocuments() throws Exception {
        openLegacyRectangle();
        text("dimension-width", "13");
        key(KeyCode.ENTER);
        ready();
        var original = document();
        assertThat(fx(() -> stage.getTitle().startsWith("●"))).isTrue();
        click("new");
        click("unsaved-cancel");
        assertThat(document()).isEqualTo(original);
        Path file = directory.resolve("Save As ~ design.vxb");
        shortcut(KeyCode.S, true);
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        text("dimension-width", "1");
        key(KeyCode.ENTER);
        ready();
        assertThat(fx(() -> workbench.controller().dirty())).isTrue();
        shortcut(KeyCode.N, false);
        click("unsaved-save");
        ready();
        assertThat(document().features().isEmpty()).isTrue();
        assertThat(((Feature.Rectangle) ((Feature.Sketch)
                                        DocumentReader.load(file).features().getFirst())
                                .profile())
                        .width())
                .isEqualTo(1);
        shortcut(KeyCode.O, false);
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        click("history-0");
        text("dimension-width", "2");
        key(KeyCode.ENTER);
        ready();
        click("new");
        click("unsaved-discard");
        ready();
        assertThat(document().features().isEmpty()).isTrue();
        assertThat(((Feature.Rectangle) ((Feature.Sketch)
                                        DocumentReader.load(file).features().getFirst())
                                .profile())
                        .width())
                .isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void printingSplitPlacementPetgAndActualPreviewMatchCli() throws Exception {
        ready();
        click("workspace-design");
        key(KeyCode.F1);
        Thread.sleep(500);
        assertThat(fx(() -> ((Label) node("#context-help-content")).getText().contains("Create a sketch")))
                .isTrue();
        key(KeyCode.ESCAPE);
        assertThat(fx(() -> ((TabPane) node("#workspaces"))
                        .getTabs().stream()
                                .filter(tab -> tab.getId().equals("workspace-print"))
                                .findFirst()
                                .orElseThrow()
                                .isDisable()))
                .isTrue();
        assertThat(fx(() -> ((TabPane) node("#workspaces"))
                        .getSelectionModel()
                        .getSelectedItem()
                        .getId()
                        .equals("workspace-design")))
                .isTrue();
        openPrepared("rectangle-0.vxb");
        click("extrude");
        ready();
        text("extrude-distance", "8");
        key(KeyCode.ENTER);
        ready();
        circle();
        click("cut");
        click("cut-confirm");
        ready();
        click("split-body");
        text("split-offset", "30");
        click("split-confirm");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(2);
        assertThat(volume()).isCloseTo(19099.469035085127, org.assertj.core.data.Offset.offset(.01));
        click("undo");
        ready();
        assertThat(fx(() -> workbench.controller().build().bodies().size())).isEqualTo(1);
        choice("appearance", 2);
        click("workspace-print");
        ready();
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
        assertThat(fx(() -> node("#print-instance").isDisabled())).isTrue();
        assertThat(fx(() -> workbench.lookup("#print-support-instance").isDisabled()))
                .isTrue();
        assertThat(fx(() -> workbench.lookup("#print-support-id").isDisabled())).isTrue();
        assertThat(fx(() -> {
                    var choice = (ComboBox<String>) node("#print-body");
                    return choice.getConverter().toString(choice.getValue());
                }))
                .isEqualTo("Body 1");
        key(KeyCode.F1);
        assertThat(fx(() -> ((Label) node("#context-help-content")).getText().contains("Add a CAD body")))
                .isTrue();
        key(KeyCode.ESCAPE);
        click("print-view-3d");
        assertThat(fx(() -> ((RadioButton) node("#print-view-3d")).isSelected()))
                .isTrue();
        var plateCaption = centerOf("print-plate-size");
        fx(() -> {
            robot.mouseMove(plateCaption);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(80);
        fx(() -> {
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(250);
        text("print-bed-width", "250");
        text("print-bed-depth", "220");
        key(KeyCode.ENTER);
        ready();
        assertThat(PrintProfile.resolve(document().printSetup())
                        .printer()
                        .bed()
                        .get(2)
                        .x())
                .isEqualTo(250);
        assertThat(PrintProfile.resolve(document().printSetup())
                        .printer()
                        .bed()
                        .get(2)
                        .y())
                .isEqualTo(220);
        click("print-view-2d");
        click("print-add");
        ready();
        click("print-view-3d");
        fx(() -> {
            assertThat(((ComboBox<?>) node("#print-body")).getButtonCell().getText())
                    .isEqualTo("Body 1");
            Screenshot.save(
                    stage.getScene(),
                    Path.of(System.getProperty("voxelbrew.ui.artifacts"), "printing-3d-placement.png"));
            return null;
        });
        click("print-view-2d");
        text("print-x", "80");
        text("print-y", "30");
        text("print-rotate-z", "90");
        click("print-place");
        ready();
        click("print-add");
        ready();
        assertThat(document().printSetup().instances().size()).isEqualTo(2);
        click("print-remove");
        ready();
        assertThat(document().printSetup().instances().size()).isEqualTo(1);
        click("print-tab-process");
        choice("print-material", 1);
        click("print-tab-job");
        ready();
        assertThat(document().printSetup().materialId()).isEqualTo("PETG");
        Path file = directory.resolve("GUI print setup.vxb");
        save(file);
        click("open");
        text("file-path", file.toString());
        click("file-confirm");
        ready();
        assertThat(document()).isEqualTo(DocumentReader.load(file));
        click("workspace-print");
        click("print-tab-job");
        assertThat(PrintProfile.resolve(document().printSetup())
                        .printer()
                        .bed()
                        .get(2)
                        .x())
                .isEqualTo(250);
        Path job = directory.resolve("GUI printer job.gcode");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (fx(() -> node("#print-slice").isDisabled()) && System.nanoTime() < deadline) Thread.sleep(25);
        click("print-slice");
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().running())
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .as(fx(() -> ((Label) node("#print-status")).getText()))
                .isEqualTo(PrintController.State.SUCCEEDED);
        try (var registry = java.util.ServiceLoader.load(dev.voxelbrew.api.exporter.ExporterProviderRegistry.class)
                .findFirst()
                .orElseThrow()
                .withDirectory(directory)) {
            fx(() -> workbench
                            .controller()
                            .exportDocument(
                                    registry.require("gcode"),
                                    dev.voxelbrew.util.testing.FileExportWindows.destination(job, false)))
                    .get(20, TimeUnit.SECONDS);
        }
        var actual = GcodeReader.read(job);
        assertThat(actual.modelLayers().size()).isEqualTo(40);
        assertThat(actual.report().get("material")).isEqualTo("PETG");
        click("print-layer");
        key(KeyCode.END);
        click("print-legend");
        Thread.sleep(500); // Let the TitledPane expansion finish before targeting its last row.
        click("print-role-travel");
        click("print-role-perimeter");
        Path evidence = Path.of(System.getProperty("voxelbrew.ui.artifacts"));
        fx(() -> {
            Screenshot.save(stage.getScene(), evidence.resolve("printing-dark.png"));
            return null;
        });
        click("workspace-design");
        choice("appearance", 1);
        click("workspace-print");
        fx(() -> {
            Screenshot.save(stage.getScene(), evidence.resolve("printing-light.png"));
            return null;
        });
        // Both frontends need the same named installation, even with separate test homes.
        var installationId = dev.voxelbrew.slicer.SlicerInstallation.selectedId(
                DocumentReader.load(file).printSetup());
        var guiInstallations = new dev.voxelbrew.slicer.SlicerInstallationStore(configuration);
        var cliInstallations = new dev.voxelbrew.slicer.SlicerInstallationStore(
                new UserConfigServiceImpl(directory.resolve("cli-settings"), "config.properties"));
        cliInstallations.save(guiInstallations.require(installationId));
        Path cliJob = directory.resolve("CLI printer job.gcode");
        assertThat(cli("slicer", "validate", file.toString()).contains("VALID")).isTrue();
        cli(
                "slicer",
                "job",
                "slice",
                file.toString(),
                "--output",
                cliJob.toString(),
                "--slicer",
                PrusaSlicerBackend.defaultExecutable().toString());
        assertThat(GcodeReader.read(cliJob).segments()).isEqualTo(actual.segments());
        Files.copy(file, evidence.resolve("GUI print setup.vxb"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(job, evidence.resolve("GUI printer job.gcode"), StandardCopyOption.REPLACE_EXISTING);
        click("print-tab-job");
        click("print-clean-slicing");
        click("print-tab-process");
        text("print-layer-height", "0.3");
        click("print-tab-job");
        ready();
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().state()))
                .isEqualTo(PrintController.State.IDLE);
        assertThat(fx(() -> ((PrintingPane) node("#printing-workspace")).jobs().result()))
                .isNull();
    }

    @Test
    void futureFileErrorsAreVisibleAndKeepTheCurrentDesign() throws Exception {
        // Version compatibility and byte preservation are covered headlessly in DocumentControllerTest.
        // Keep only the real file dialog -> status label -> current design wiring here.
        Path file = directory.resolve("current design.vxb");
        DocumentWriter.save(
                new CadDocument(
                        "current",
                        List.of(new Feature.Sketch(
                                "plate", "profile", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 60, 40))),
                        1),
                file,
                false);
        open(file);
        var before = document();
        var saved = Files.readAllBytes(file);
        var message = DocumentProto.Document.parseFrom(Arrays.copyOfRange(saved, 44, saved.length));
        var futureFile = directory.resolve("future design.vxb");
        Files.write(futureFile, versionedDocument(message, "65534.65534.65534"));
        click("open");
        text("file-path", futureFile.toString());
        click("file-confirm");
        ready();
        String error = fx(() -> ((Label) node("#status")).getText());
        assertThat(error.contains("VoxelBrew 65534.65534.65534")).as(error).isTrue();
        assertThat(error.contains("supported version " + Version.version()))
                .as(error)
                .isTrue();
        assertThat(error.contains("Update VoxelBrew")).as(error).isTrue();
        assertThat(document()).isEqualTo(before);
        assertThat(fx(() -> workbench.controller().path())).isEqualTo(file.toAbsolutePath());
        assertThat(fx(() -> workbench.controller().dirty())).isFalse();
    }

    private String cli(String... arguments) throws Exception {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Dvoxelbrew.native.path=" + System.getProperty("voxelbrew.native.path"));
        command.add("-Dvoxelbrew.home=" + directory.resolve("cli-settings"));
        command.add("-cp");
        command.add(Path.of(System.getProperty("voxelbrew.cli.distribution"), "lib") + java.io.File.separator + "*");
        command.add("dev.voxelbrew.cli.VoxelBrew");
        command.addAll(List.of(arguments));
        Path log = Files.createTempFile(directory, "cli-", ".txt");
        var process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        String output = Files.readString(log);
        assertThat(process.exitValue()).as(output).isEqualTo(0);
        return output;
    }
}
