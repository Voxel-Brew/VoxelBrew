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
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javafx.animation.AnimationTimer;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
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
    private final Label message = new Label();
    private final Label motionStatus = new Label();
    private final Label lightStatus = new Label();
    private final Label cameraStatus = new Label();
    private final ComboBox<Step> step = new ComboBox<>();
    private final ComboBox<String> lights = new ComboBox<>();
    private final ComboBox<Camera> cameras = new ComboBox<>();
    private final List<Button> motionButtons = new ArrayList<>();
    private final Button lightOn;
    private final Button lightOff;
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
        getStyleClass().add("printer-workspace");
        setPadding(new Insets(16));

        printers.setId("device-list");
        printers.setPlaceholder(new Label(t("empty")));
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
        manage.setOnAction(
                event -> this.configure.show(getScene().getWindow(), List.copyOf(printers.getItems()), this::reload));
        var refresh = button("refresh", this::reload);
        var list = new VBox(10, section("list"), printers, new FlowPane(8, 8, manage, refresh));
        VBox.setVgrow(printers, Priority.ALWAYS);
        list.setPadding(new Insets(10));
        list.setMinWidth(170);
        list.setPrefWidth(250);

        step.getItems().setAll(Step.values());
        step.setValue(Step.ONE);
        step.setConverter(display(Step::millimeters));
        step.setId("device-jog-step");
        var stepLabel = new Label(t("step"));
        stepLabel.setLabelFor(step);
        var home = button("home", () -> execute(new Home()));
        motionButtons.add(home);
        var jogs = new GridPane();
        jogs.setHgap(8);
        jogs.setVgap(8);
        for (var axis : Axis.values()) {
            jogs.addRow(axis.ordinal(), jog(axis, false), jog(axis, true));
        }

        lights.setConverter(display(this::lightName));
        lights.setId("device-light-target");
        lights.setAccessibleText(t("light"));
        lightOn = button("on", () -> execute(new Light(lights.getValue(), true)));
        lightOff = button("off", () -> execute(new Light(lights.getValue(), false)));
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
        var cameraImage = new StackPane(video);
        cameraImage.setMinWidth(0);
        cameraImage.setPrefWidth(320);
        cameraImage.setMaxWidth(780);
        cameraImage.prefHeightProperty().bind(cameraImage.widthProperty().multiply(0.65));
        cameraImage.setMinHeight(120);
        cameraImage.managedProperty().bind(video.imageProperty().isNotNull());
        cameraImage.visibleProperty().bind(cameraImage.managedProperty());
        video.fitWidthProperty().bind(cameraImage.widthProperty());
        video.fitHeightProperty().bind(cameraImage.heightProperty());

        status.setId("device-connection-status");
        message.setId("device-command-status");
        cameraStatus.setId("device-camera-status");
        for (var label : List.of(status, message, motionStatus, lightStatus, cameraStatus)) {
            label.setWrapText(true);
            label.managedProperty().bind(label.textProperty().isNotEmpty());
        }
        var controls = new VBox(
                12,
                section("controls"),
                new FlowPane(8, 8, stepLabel, step, home),
                jogs,
                motionStatus,
                section("light"),
                new FlowPane(8, 8, lights, lightOn, lightOff),
                lightStatus,
                message);
        controls.setPrefWidth(218);
        controls.setMinWidth(185);
        var cameraPanel = new VBox(
                12, section("camera"), new FlowPane(8, 8, cameras, startVideo, stopVideo), cameraStatus, cameraImage);
        cameraPanel.setMinWidth(150);
        HBox.setHgrow(cameraPanel, Priority.ALWAYS);
        var details = new VBox(
                14, status, new HBox(18, controls, new Separator(javafx.geometry.Orientation.VERTICAL), cameraPanel));
        details.setPadding(new Insets(10));
        var scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        var split = new SplitPane(list, scroll);
        split.setDividerPositions(0.26);
        setCenter(split);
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

    private Button jog(Axis axis, boolean positive) {
        String direction = axis + (positive ? "+" : "−");
        var button = new Button(direction);
        button.setId("device-jog-" + axis.name().toLowerCase(java.util.Locale.ROOT) + (positive ? "-plus" : "-minus"));
        button.setAccessibleText(text.translate("device.live.jog", direction));
        button.setOnAction(event -> execute(new Jog(axis, step.getValue(), positive)));
        motionButtons.add(button);
        return button;
    }

    private Button button(String id, Runnable action) {
        var button = new Button(t(id));
        button.setId("device-" + id);
        button.setOnAction(event -> action.run());
        return button;
    }

    private Label section(String key) {
        var label = new Label(t(key));
        label.getStyleClass().add("printer-section-title");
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
        observation = null;
        capabilities = null;
        reading = false;
        commanding = false;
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
                    if (inspect && selected instanceof DeviceControls controls) {
                        discovered = controls.inspect(printer);
                        next = discovered.status();
                    } else {
                        next = selected.readPrinterStatus(printer.driverConfiguration());
                    }
                }
                Capabilities ready = discovered;
                Platform.runLater(() -> acceptStatus(revision, next, ready));
            } catch (Exception failure) {
                Platform.runLater(() -> acceptStatus(revision, null, null));
            }
        });
    }

    private void acceptStatus(long revision, DriverStatus next, Capabilities discovered) {
        if (generation.get() != revision) return;
        reading = false;
        observation = next;
        status.setText(next == null ? t("offline") : t("state." + next.state().name()));
        if (discovered != null) {
            capabilities = discovered;
            lights.getItems().setAll(discovered.lights());
            lights.getSelectionModel().selectFirst();
            cameras.getItems().setAll(discovered.cameras());
            cameras.getSelectionModel().selectFirst();
        }
        if (playing == null && (discovered != null || capabilities == null)) {
            cameraStatus.setText(
                    capabilities != null && !capabilities.cameras().isEmpty() ? "" : t("cameraUnavailable"));
        }
        updateControls();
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
            try {
                synchronized (PrinterPane.operationLock(printer)) {
                    if (generation.get() != revision) return;
                    controls.execute(printer, command);
                }
                result = t("commandAccepted");
            } catch (UnconfirmedCommandException failure) {
                result = t("commandUnconfirmed");
            } catch (JobRejectedException failure) {
                result = failure.getMessage();
            } catch (Exception failure) {
                result = t("commandFailed");
            }
            String outcome = result;
            Platform.runLater(() -> {
                if (generation.get() != revision) return;
                commanding = false;
                message.setText(outcome);
                updateControls();
                pollStatus();
            });
        });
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
        boolean hasLights = lights.getValue() != null;
        boolean lightsDisabled = !ready || !hasLights || commanding;
        lights.setDisable(lightsDisabled);
        lightOn.setDisable(lightsDisabled);
        lightOff.setDisable(lightsDisabled);
        lightStatus.setText(capabilities != null && !hasLights ? t("lightUnavailable") : "");
        startVideo.setDisable(!ready || cameras.getValue() == null || playing != null);
        stopVideo.setDisable(playing == null);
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
        video.fitWidthProperty().bind(quarterTurn ? frame.heightProperty() : frame.widthProperty());
        video.fitHeightProperty().bind(quarterTurn ? frame.widthProperty() : frame.heightProperty());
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
        cameraStatus.setText("");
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
