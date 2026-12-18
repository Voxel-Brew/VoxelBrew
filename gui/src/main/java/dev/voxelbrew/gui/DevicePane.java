package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.printer.Printer;
import dev.voxelbrew.api.printer.PrinterStore;
import dev.voxelbrew.api.printer.driver.Driver;
import dev.voxelbrew.api.printer.driver.DriverRegistry;
import dev.voxelbrew.api.printer.driver.DriverStatus;
import dev.voxelbrew.printer.device.DeviceControls;
import dev.voxelbrew.printer.device.DeviceControls.*;
import dev.voxelbrew.printer.internal.JobRejectedException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javafx.animation.AnimationTimer;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.Window;
import javafx.util.Duration;
import javafx.util.StringConverter;

/** A project-independent workspace for one selected physical printer at a time. */
final class DevicePane extends BorderPane implements AutoCloseable {
    private final PrinterStore store;
    private final DriverRegistry drivers;
    private final TranslationService text;
    private final ExecutorService worker;
    private final Configure configure;
    private final ListView<Printer> printers = new ListView<>();
    private final Label status = new Label();
    private final Label printerName = new Label();
    private final Label message = new Label();
    private final Label motionStatus = new Label();
    private final Label lightStatus = new Label();
    private final Label cameraStatus = new Label();
    private final ComboBox<Step> step = new ComboBox<>();
    private final ComboBox<String> lights = new ComboBox<>();
    private final ComboBox<Camera> cameras = new ComboBox<>();
    private final List<Button> motionButtons = new ArrayList<>();
    private final ToggleButton lightToggle = new ToggleButton();
    private final Map<String, LightState> reportedLights = new HashMap<>();
    private final Map<String, LightState> acknowledgedLights = new HashMap<>();
    private final Button startVideo;
    private final Button stopVideo;
    private final ImageView video = new ImageView();
    private final Timeline polling;
    private final AnimationTimer frames;
    private final AtomicLong generation = new AtomicLong();
    private Driver driver;
    private DriverStatus observation;
    private Capabilities capabilities;
    private Playback playing;
    private boolean reading;
    private volatile boolean commanding;
    private boolean replacingList;
    private volatile boolean active;
    private volatile boolean closed;

    @FunctionalInterface
    interface Configure {
        void show(Window owner, List<Printer> savedPrinters, Runnable onChanged);
    }

    private static final class Playback {
        private final AtomicReference<FrameStream> stream = new AtomicReference<>();
        private final AtomicReference<byte[]> latest = new AtomicReference<>();
        private volatile boolean stopped;
        private Thread thread;

        static void closeStream(FrameStream stream) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // A disconnected stream is already unavailable.
            }
        }

        void stop() {
            stopped = true;
            latest.set(null);
            thread.interrupt();
            var opened = stream.getAndSet(null);
            if (opened != null) Thread.startVirtualThread(() -> closeStream(opened));
        }
    }

    private static <T> StringConverter<T> display(Function<T, String> display) {
        return new StringConverter<>() {
            @Override
            public String toString(T value) {
                return value == null ? "" : display.apply(value);
            }

            @Override
            public T fromString(String value) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static StackPane lightSwitch() {
        var thumb = new Region();
        thumb.getStyleClass().add("device-light-thumb");
        var track = new StackPane(thumb);
        track.getStyleClass().add("device-light-track");
        return track;
    }

    private static VBox card(javafx.scene.Node... nodes) {
        var card = new VBox(12, nodes);
        card.getStyleClass().add("device-card");
        return card;
    }

    private static Label axisMarker(String axis) {
        var label = new Label(axis);
        label.getStyleClass().add("device-axis-label");
        return label;
    }

    DevicePane(
            PrinterStore store,
            DriverRegistry drivers,
            TranslationService text,
            ExecutorService worker,
            Configure configure) {
        this.store = store;
        this.drivers = drivers;
        this.text = text;
        this.worker = worker;
        this.configure = configure;
        setId("device-workspace");
        getStyleClass().add("device-workspace");

        printers.setId("device-list");
        printers.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(Printer printer, boolean empty) {
                super.updateItem(printer, empty);
                setText(empty || printer == null ? null : printer.name());
            }
        });
        printers.getSelectionModel().selectedItemProperty().addListener((o, previous, selected) -> {
            if (!replacingList && active) selectPrinter();
        });
        var manage = new Button(text.translate("device.configure"));
        manage.setId("device-manage");
        manage.getStyleClass().add("device-primary");
        UiHelp.describe(manage, text.translate("help.printers-configure-devices"));
        manage.setOnAction(
                event -> this.configure.show(getScene().getWindow(), List.copyOf(printers.getItems()), this::reload));
        var refresh = button("refresh", this::reload);
        manage.setMaxWidth(Double.MAX_VALUE);
        refresh.setMaxWidth(Double.MAX_VALUE);
        var list = card(section("list"), printers, new VBox(8, manage, refresh));
        list.getStyleClass().add("device-sidebar");
        VBox.setVgrow(printers, Priority.ALWAYS);
        list.setMinWidth(165);
        list.setPrefWidth(212);
        setLeft(list);
        BorderPane.setMargin(list, new Insets(0, 16, 0, 0));

        step.getItems().setAll(Step.values());
        step.setValue(Step.ONE);
        step.setConverter(display(Step::millimeters));
        step.setId("device-jog-step");
        var stepLabel = new Label(t("step"));
        stepLabel.setLabelFor(step);
        var home = button("home", () -> execute(new Home()));
        motionButtons.add(home);
        var jogs = jogControls();

        lights.setConverter(display(this::lightName));
        lights.setId("device-light-target");
        lights.setAccessibleText(t("light"));
        lightToggle.setId("device-light-toggle");
        lightToggle.getStyleClass().add("device-light-toggle");
        lightToggle.setAccessibleText(t("light"));
        lightToggle.setGraphic(lightSwitch());
        lightToggle.setOnAction(event -> execute(new Light(lights.getValue(), lightToggle.isSelected())));
        lights.valueProperty().addListener((o, previous, value) -> updateControls());

        cameras.setConverter(
                display(camera -> "Chamber camera".equals(camera.name()) ? t("chamberCamera") : camera.name()));
        cameras.setId("device-camera-target");
        cameras.setAccessibleText(t("camera"));
        cameras.valueProperty().addListener((o, previous, value) -> stopCamera());
        startVideo = button("cameraStart", this::startCamera);
        stopVideo = button("cameraStop", this::stopCamera);
        video.setId("device-camera-image");
        video.setPreserveRatio(true);
        var cameraImage = new StackPane(video, cameraStatus);
        cameraImage.getStyleClass().add("device-viewfinder");
        cameraImage.setMinWidth(0);
        cameraImage.setPrefWidth(320);
        cameraImage.prefHeightProperty().bind(cameraImage.widthProperty().multiply(0.5625));
        cameraImage.setMinHeight(160);
        cameraStatus.visibleProperty().bind(video.imageProperty().isNull());
        video.fitWidthProperty().bind(cameraImage.widthProperty());
        video.fitHeightProperty().bind(cameraImage.heightProperty());

        status.setId("device-connection-status");
        status.getStyleClass().add("device-status");
        printerName.getStyleClass().add("device-name");
        printerName.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(printerName, Priority.ALWAYS);
        var heading = new HBox(12, printerName, status);
        heading.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        heading.getStyleClass().add("device-heading");

        message.setId("device-command-status");
        cameraStatus.setId("device-camera-status");
        cameraStatus.getStyleClass().add("device-camera-caption");
        for (var label : List.of(message, motionStatus, lightStatus, cameraStatus)) {
            label.setWrapText(true);
            label.managedProperty().bind(label.textProperty().isNotEmpty());
            label.getStyleClass().add("device-note");
        }
        step.setMaxWidth(Double.MAX_VALUE);
        home.setMaxWidth(Double.MAX_VALUE);
        var stepRow = new HBox(8, stepLabel, step);
        stepRow.setAlignment(Pos.CENTER);
        HBox.setHgrow(step, Priority.ALWAYS);
        motionStatus.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        var motion = card(section("controls"), jogs, stepRow, home, motionStatus);
        motion.setAlignment(Pos.TOP_CENTER);
        lights.setMinWidth(0);
        lights.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(lights, Priority.ALWAYS);
        var lightRow = new HBox(8, lights, lightToggle);
        lightRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        var lamp = card(section("light"), lightRow, lightStatus);
        var controls = new VBox(12, motion, lamp, message);
        controls.setMinWidth(220);
        var cameraActions = new FlowPane(8, 8, cameras, startVideo, stopVideo);
        var cameraPanel = card(section("camera"), cameraImage, cameraActions);
        cameraPanel.setMinWidth(180);
        startVideo.getStyleClass().add("device-primary");
        stopVideo.managedProperty().bind(stopVideo.visibleProperty());
        startVideo.managedProperty().bind(startVideo.visibleProperty());
        var panels = new BorderPane(cameraPanel);
        panels.setLeft(controls);
        BorderPane.setMargin(cameraPanel, new Insets(0, 0, 0, 14));
        panels.widthProperty().addListener((o, before, width) -> {
            boolean compact = width.doubleValue() < 435;
            if (compact == (panels.getTop() == controls)) return;
            if (compact) {
                panels.setLeft(null);
                panels.setTop(controls);
                BorderPane.setMargin(cameraPanel, new Insets(14, 0, 0, 0));
            } else {
                panels.setTop(null);
                panels.setLeft(controls);
                BorderPane.setMargin(cameraPanel, new Insets(0, 0, 0, 14));
            }
        });
        var dashboard = new VBox(16, heading, panels);
        dashboard.visibleProperty().bind(printerName.textProperty().isNotEmpty());
        dashboard.managedProperty().bind(dashboard.visibleProperty());

        var emptyText = new Label();
        emptyText.textProperty().bind(status.textProperty());
        emptyText.getStyleClass().add("device-empty-label");
        emptyText.setWrapText(true);
        var empty = card(emptyText);
        empty.getStyleClass().add("device-empty");
        empty.setAlignment(javafx.geometry.Pos.CENTER);
        empty.visibleProperty().bind(dashboard.visibleProperty().not());
        empty.managedProperty().bind(empty.visibleProperty());
        var details = new StackPane(dashboard, empty);
        var scroll = new ScrollPane(details);
        scroll.getStyleClass().add("device-scroll");
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        setCenter(scroll);
        polling = new Timeline(new KeyFrame(Duration.seconds(4), event -> pollStatus()));
        polling.setCycleCount(Timeline.INDEFINITE);
        frames = new AnimationTimer() {
            @Override
            public void handle(long time) {
                showFrame();
            }
        };
        updateControls();
    }

    private HBox jogControls() {
        var xy = new GridPane();
        xy.setId("device-jog-xy");
        xy.getStyleClass().add("device-jog-pad");
        xy.add(jog(Axis.Y, true, "↑"), 1, 0);
        xy.add(jog(Axis.X, false, "←"), 0, 1);
        xy.add(axisMarker("X/Y"), 1, 1);
        xy.add(jog(Axis.X, true, "→"), 2, 1);
        xy.add(jog(Axis.Y, false, "↓"), 1, 2);

        var z = new VBox(4, jog(Axis.Z, true, "↑"), axisMarker("Z"), jog(Axis.Z, false, "↓"));
        z.setId("device-jog-z");
        z.setAlignment(Pos.CENTER);
        z.getStyleClass().add("device-jog-pad");
        var controls = new HBox(10, xy, z);
        controls.setAlignment(Pos.CENTER);
        return controls;
    }

    private Button jog(Axis axis, boolean positive, String arrow) {
        String direction = axis + (positive ? "+" : "−");
        var button = new Button(arrow);
        button.getStyleClass().add("device-jog");
        button.setId("device-jog-" + axis.name().toLowerCase(java.util.Locale.ROOT) + (positive ? "-plus" : "-minus"));
        String description = text.translate("device.live.jog", direction);
        button.setAccessibleText(description);
        UiHelp.describe(button, description);
        button.setOnAction(event -> execute(new Jog(axis, step.getValue(), positive)));
        motionButtons.add(button);
        return button;
    }

    List<QuickMenu.Action> searchActions() {
        return QuickMenu.controls(
                this, "device-manage", "device-refresh", "device-home", "device-cameraStart", "device-cameraStop");
    }

    private Button button(String id, Runnable action) {
        var button = new Button(t(id));
        button.setId("device-" + id);
        UiHelp.describe(button, button.getText());
        button.setOnAction(event -> action.run());
        return button;
    }

    private Label section(String key) {
        var label = new Label(t(key));
        label.getStyleClass().add("device-section");
        return label;
    }

    void setWorkspaceActive(boolean active) {
        if (closed || this.active == active) return;
        this.active = active;
        if (active) {
            reload();
            polling.play();
        } else {
            polling.stop();
            resetConnection();
        }
    }

    private void reload() {
        if (!active || closed) return;
        var selected = printers.getSelectionModel().getSelectedItem();
        resetConnection();
        status.setText(t("loading"));
        long revision = generation.get();
        worker.execute(() -> {
            try {
                var snapshot = store.load();
                Platform.runLater(() -> {
                    if (generation.get() != revision) return;
                    replacingList = true;
                    try {
                        printers.getItems().setAll(snapshot.devices());
                        if (selected != null) {
                            snapshot.devices().stream()
                                    .filter(p -> p.id().equals(selected.id()))
                                    .findFirst()
                                    .ifPresentOrElse(
                                            printers.getSelectionModel()::select,
                                            printers.getSelectionModel()::clearSelection);
                        }
                    } finally {
                        replacingList = false;
                    }
                    selectPrinter();
                    if (!snapshot.diagnostics().isEmpty()) message.setText(t("loadFailed"));
                });
            } catch (IOException | RuntimeException failure) {
                Platform.runLater(() -> {
                    if (generation.get() != revision) return;
                    replacingList = true;
                    try {
                        printers.getItems().clear();
                    } finally {
                        replacingList = false;
                    }
                    status.setText(t("loadFailed"));
                });
            }
        });
    }

    private void selectPrinter() {
        resetConnection();
        var printer = printers.getSelectionModel().getSelectedItem();
        if (printer == null) {
            status.setText(t(printers.getItems().isEmpty() ? "empty" : "choose"));
            return;
        }
        printerName.setText(printer.name());
        driver = drivers.find(printer.driverId()).orElse(null);
        if (driver == null) {
            status.setText(t("driverMissing"));
            return;
        }
        status.setText(t("connecting"));
        pollStatus();
    }

    private void resetConnection() {
        generation.incrementAndGet();
        driver = null;
        printerName.setText("");
        observation = null;
        capabilities = null;
        reading = false;
        commanding = false;
        reportedLights.clear();
        acknowledgedLights.clear();
        lights.getItems().clear();
        cameras.getItems().clear();
        lightStatus.setText("");
        message.setText("");
        stopCamera();
    }

    private void pollStatus() {
        Printer printer = printers.getSelectionModel().getSelectedItem();
        Driver selected = driver;
        if (!active || selected == null || printer == null || reading || commanding) return;
        boolean inspect = capabilities == null && selected instanceof DeviceControls;
        long revision = generation.get();
        reading = true;
        worker.execute(() -> {
            if (generation.get() != revision) return;
            try {
                Capabilities discovered = null;
                DriverStatus next;
                synchronized (PrinterPane.operationLock(printer)) {
                    if (generation.get() != revision) return;
                    if (selected instanceof DeviceControls controls) {
                        discovered = controls.inspect(printer, inspect);
                        next = discovered.status();
                    } else {
                        next = selected.readPrinterStatus(printer.driverConfiguration());
                    }
                }
                Capabilities ready = discovered;
                Platform.runLater(() -> acceptStatus(revision, next, ready, inspect));
            } catch (Exception failure) {
                Platform.runLater(() -> acceptStatus(revision, null, null, inspect));
            }
        });
    }

    private void acceptStatus(long revision, DriverStatus next, Capabilities discovered, boolean inspect) {
        if (generation.get() != revision) return;
        reading = false;
        observation = next;
        status.setText(next == null ? t("offline") : t("state." + next.state().name()));
        if (discovered != null) {
            acceptLights(discovered.lights());
            if (inspect) {
                capabilities = discovered;
                cameras.getItems().setAll(discovered.cameras());
                cameras.getSelectionModel().selectFirst();
            }
        }
        if (playing == null && (inspect || capabilities == null)) {
            cameraStatus.setText(
                    capabilities != null && !capabilities.cameras().isEmpty()
                            ? t("cameraStopped")
                            : t("cameraUnavailable"));
        }
        updateControls();
    }

    private void acceptLights(List<LightTarget> targets) {
        reportedLights.clear();
        for (var light : targets) {
            reportedLights.put(light.name(), light.state());
            if (light.state() != LightState.UNKNOWN) acknowledgedLights.remove(light.name());
        }
        acknowledgedLights.keySet().retainAll(reportedLights.keySet());
        var names = targets.stream().map(LightTarget::name).toList();
        if (!lights.getItems().equals(names)) {
            String selected = lights.getValue();
            lights.getItems().setAll(names);
            if (selected != null && names.contains(selected)) {
                lights.setValue(selected);
            } else {
                lights.getSelectionModel().selectFirst();
            }
        }
    }

    private void execute(Command command) {
        if (!(driver instanceof DeviceControls controls) || commanding) return;
        Printer printer = printers.getSelectionModel().getSelectedItem();
        if (printer == null) return;
        long revision = generation.get();
        commanding = true;
        message.setText(t("commandPending"));
        updateControls();
        worker.execute(() -> {
            if (generation.get() != revision) return;
            String result;
            boolean accepted = false;
            try {
                synchronized (PrinterPane.operationLock(printer)) {
                    if (generation.get() != revision) return;
                    controls.execute(printer, command);
                }
                accepted = true;
                result = t("commandAccepted");
            } catch (UnconfirmedCommandException failure) {
                result = t("commandUnconfirmed");
            } catch (JobRejectedException failure) {
                result = failure.getMessage();
            } catch (Exception failure) {
                result = t("commandFailed");
            }
            String outcome = result;
            boolean confirmed = accepted;
            Platform.runLater(() -> {
                if (generation.get() != revision) return;
                if (command instanceof Light light) recordLightCommand(light, confirmed);
                commanding = false;
                message.setText(outcome);
                updateControls();
                pollStatus();
            });
        });
    }

    private void recordLightCommand(Light light, boolean accepted) {
        if (accepted) {
            var state = light.on() ? LightState.ON : LightState.OFF;
            acknowledgedLights.put(light.target(), state);
            reportedLights.put(light.target(), state);
        } else {
            acknowledgedLights.remove(light.target());
            reportedLights.put(light.target(), LightState.UNKNOWN);
        }
    }

    private void updateControls() {
        boolean ready = observation != null
                && switch (observation.state()) {
                    case OFFLINE, UNKNOWN, ERROR -> false;
                    default -> true;
                };
        boolean motion = capabilities != null
                && capabilities.motion()
                && observation != null
                && DeviceControls.canMove(observation);
        boolean motionDisabled = !motion || commanding;
        motionButtons.forEach(button -> button.setDisable(motionDisabled));
        step.setDisable(motionDisabled);
        motionStatus.setText(motionMessage(motion));
        updateLightControl(ready);
        startVideo.setDisable(!ready || cameras.getValue() == null);
        startVideo.setVisible(playing == null);
        stopVideo.setVisible(playing != null);
    }

    private void updateLightControl(boolean ready) {
        String target = lights.getValue();
        boolean available = target != null;
        boolean disabled = !ready || !available || commanding;
        lights.setDisable(disabled);
        lightToggle.setDisable(disabled);
        lightToggle.setVisible(available);
        lightToggle.setManaged(available);
        var state = reportedLights.getOrDefault(target, LightState.UNKNOWN);
        if (state == LightState.UNKNOWN) {
            state = acknowledgedLights.getOrDefault(target, LightState.UNKNOWN);
        }
        lightToggle.setSelected(state == LightState.ON);
        UiHelp.describe(lightToggle, t(state == LightState.ON ? "off" : "on"));
        if (capabilities != null && !available) {
            lightStatus.setText(t("lightUnavailable"));
        } else {
            lightStatus.setText(available && state == LightState.UNKNOWN ? t("state.UNKNOWN") : "");
        }
    }

    private String motionMessage(boolean motion) {
        if (driver == null) return "";
        if (!(driver instanceof DeviceControls)) return t("controlsUnavailable");
        return observation != null && !motion ? t("motionUnavailable") : "";
    }

    private void startCamera() {
        Camera camera = cameras.getValue();
        if (camera == null || playing != null) return;
        var playback = new Playback();
        playing = playback;
        video.setScaleX(camera.flipHorizontal() ? -1 : 1);
        video.setScaleY(camera.flipVertical() ? -1 : 1);
        video.setRotate(camera.rotation());
        boolean quarterTurn = camera.rotation() == 90 || camera.rotation() == 270;
        var frame = (StackPane) video.getParent();
        video.fitWidthProperty().unbind();
        video.fitHeightProperty().unbind();
        video.fitWidthProperty().bind((quarterTurn ? frame.heightProperty() : frame.widthProperty()).subtract(16));
        video.fitHeightProperty().bind((quarterTurn ? frame.widthProperty() : frame.heightProperty()).subtract(16));
        cameraStatus.setText(t("cameraConnecting"));
        playback.thread =
                Thread.ofVirtual().name("voxelbrew-device-camera").unstarted(() -> readCamera(camera, playback));
        playback.thread.start();
        frames.start();
        updateControls();
    }

    private void readCamera(Camera camera, Playback playback) {
        try {
            var stream = camera.open().get();
            playback.stream.set(stream);
            try {
                while (!playback.stopped) {
                    playback.latest.set(stream.nextFrame());
                }
            } finally {
                if (playback.stream.compareAndSet(stream, null)) Playback.closeStream(stream);
            }
        } catch (IOException | RuntimeException failure) {
            Platform.runLater(() -> {
                if (playing != playback) return;
                stopCamera();
                cameraStatus.setText(t("cameraFailed"));
            });
        }
    }

    private void showFrame() {
        if (playing == null) return;
        byte[] bytes = playing.latest.getAndSet(null);
        if (bytes == null) return;
        var image = new Image(new ByteArrayInputStream(bytes), 1280, 1280, true, true);
        if (image.isError()) {
            stopCamera();
            cameraStatus.setText(t("cameraFailed"));
            return;
        }
        video.setImage(image);
        cameraStatus.setText("");
    }

    private void stopCamera() {
        if (playing != null) {
            playing.stop();
            playing = null;
        }
        frames.stop();
        video.setImage(null);
        cameraStatus.setText(cameras.getValue() == null ? t("cameraUnavailable") : t("cameraStopped"));
        updateControls();
    }

    private String lightName(String light) {
        return switch (light) {
            case "chamber_light" -> t("chamberLight");
            case "work_light" -> t("workLight");
            default -> light;
        };
    }

    private String t(String key) {
        return text.translate("device.live." + key);
    }

    @Override
    public void close() {
        if (closed) return;
        setWorkspaceActive(false);
        closed = true;
    }
}
