package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.userconfig.UserConfigException;
import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.util.update.*;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.StringConverter;

/** Explicit updater. All network, archive and helper work stays off the JavaFX thread. */
@lombok.extern.slf4j.Slf4j
final class UpdateDialog {
    private final UpdateServiceFactory factory;

    private final TranslationService translations;

    private final Consumer<Runnable> beforeInstall;

    private final ExecutorService worker;

    private final UpdateCancellation cancellation = new UpdateCancellation();

    private final Dialog<ButtonType> dialog = new Dialog<>();

    private final CheckBox force;

    private final ComboBox<UpdateLevel> level;
    private final ComboBox<UpdateService.Choice> versions;
    private final VBox versionField;
    private final Label installed;
    private final Label status;

    private final ProgressIndicator progress = new ProgressIndicator();

    private final Button check, download;
    private final Button install, cancel;

    private UpdateService service;

    private UpdateService.Check selected;

    private UpdateService.Prepared prepared;
    private UpdateCheck initialCheck;

    private boolean busy, closed, scheduled;

    interface Factory {
        UpdateDialog create(Consumer<Runnable> beforeInstall);
    }

    static boolean showAvailable(
            Window owner, TranslationService translations, ReleaseVersion current, ReleaseVersion version) {
        var download = new ButtonType(translations.translate("update.download"), ButtonBar.ButtonData.OK_DONE);
        String versions = current + " → " + version;
        var prompt = new Alert(
                Alert.AlertType.INFORMATION,
                translations.translate("update.available", versions),
                download,
                ButtonType.CANCEL);
        prompt.setHeaderText(translations.translate("update.heading"));
        var pane = prompt.getDialogPane();
        pane.setPrefWidth(480);
        pane.lookupButton(download).setId("update-prompt-download");
        pane.lookupButton(ButtonType.CANCEL).setId("update-prompt-cancel");
        return Dialogs.show(prompt, owner, translations)
                .filter(download::equals)
                .isPresent();
    }

    static boolean show(Window owner, Factory factory, Consumer<Runnable> beforeInstall, UpdateCheck initialCheck) {
        var updates = factory.create(beforeInstall);
        try {
            if (initialCheck != null) updates.observe(initialCheck);
            Dialogs.show(updates.dialog, owner, updates.translations);
            return updates.scheduled;
        } finally {
            updates.closed = true;
            if (updates.initialCheck != null) {
                updates.initialCheck.setOnSucceeded(null);
                updates.initialCheck.setOnFailed(null);
                updates.initialCheck.stop();
            }
            updates.cancellation.cancel();
            var prepared = updates.prepared;
            if (prepared != null) updates.worker.execute(() -> cleanup(prepared));
            updates.worker.shutdown();
        }
    }

    private static void cleanup(UpdateService.Prepared prepared) {
        try {
            prepared.close();
        } catch (IOException failure) {
            log.warn("Update staging cleanup failed", failure);
        }
    }

    private static <T> ComboBox<T> combo(String id, Function<T, String> label) {
        var box = new ComboBox<T>();
        box.setId(id);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setConverter(new StringConverter<>() {
            @Override
            public String toString(T value) {
                return value == null ? "" : label.apply(value);
            }

            @Override
            public T fromString(String value) {
                throw new UnsupportedOperationException("The update choices are read-only");
            }
        });
        return box;
    }

    private static VBox field(ComboBox<?> box, String text) {
        var label = new Label(text);
        label.setLabelFor(box);
        return new VBox(4, label, box);
    }

    UpdateDialog(
            UpdateServiceFactory factory,
            TranslationService translations,
            UserConfigService configuration,
            java.util.function.Supplier<ExecutorService> workers,
            Consumer<Runnable> beforeInstall) {
        this.factory = factory;
        this.translations = translations;
        this.beforeInstall = beforeInstall;
        this.worker = workers.get();
        this.force = new CheckBox(translations.tryTranslate("update.reinstall").orElseThrow());
        this.status = new Label();
        level = combo(
                "update-level",
                choice -> translations.translate(
                        switch (choice) {
                            case PATCH -> "update.level.patch";
                            case MINOR -> "update.level.minor";
                            case MAJOR -> "update.level.major";
                        }));
        level.getItems().setAll(UpdateLevel.values());
        level.setValue(UpdateLevel.load(configuration));
        level.valueProperty().addListener((observable, old, value) -> {
            try {
                value.save(configuration);
            } catch (UserConfigException failure) {
                log.warn("Cannot save the update preference", failure);
                status.setText(translations.translate("update.preferenceFailed"));
            }
        });
        versions = combo(
                "update-version",
                choice -> translations.translate(
                        switch (choice.level()) {
                            case PATCH -> "update.choice.patch";
                            case MINOR -> "update.choice.minor";
                            case MAJOR -> "update.choice.major";
                        },
                        choice.check().release().version()));
        versionField = field(versions, translations.translate("update.version"));
        versionField.managedProperty().bind(versionField.visibleProperty());
        var checkType =
                new ButtonType(translations.tryTranslate("update.check").orElseThrow(), ButtonBar.ButtonData.OK_DONE);
        var downloadType =
                new ButtonType(translations.tryTranslate("update.download").orElseThrow(), ButtonBar.ButtonData.APPLY);
        var installType =
                new ButtonType(translations.tryTranslate("update.install").orElseThrow(), ButtonBar.ButtonData.APPLY);
        dialog.setTitle(translations.tryTranslate("update.title").orElseThrow());
        dialog.setHeaderText(translations.tryTranslate("update.heading").orElseThrow());
        dialog.getDialogPane().setPrefWidth(480);
        dialog.getDialogPane().getButtonTypes().setAll(checkType, downloadType, installType, ButtonType.CANCEL);
        check = (Button) dialog.getDialogPane().lookupButton(checkType);
        download = (Button) dialog.getDialogPane().lookupButton(downloadType);
        install = (Button) dialog.getDialogPane().lookupButton(installType);
        cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        install.setId("update-install");
        cancel.setId("update-cancel");
        cancel.setText(translations.translate("action.cancel"));
        check.setId("update-check");
        download.setId("update-download");
        force.setId("update-force");
        UiHelp.install(force, translations);
        for (var button : java.util.List.of(check, download, install)) {
            button.getStyleClass().add("update-action");
            button.managedProperty().bind(button.visibleProperty());
        }
        status.setId("update-status");
        status.setWrapText(true);
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        progress.setMaxSize(20, 20);
        progress.setMinSize(20, 20);
        progress.managedProperty().bind(progress.visibleProperty());
        var feedback = new HBox(10, progress, status);
        feedback.setAlignment(Pos.CENTER_LEFT);
        feedback.getStyleClass().add("update-feedback");
        feedback.visibleProperty().bind(status.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        installed = new Label(translations.translate("update.installed", BuildVersion.current()));
        installed.getStyleClass().add("update-installed");
        dialog.getDialogPane()
                .setContent(new VBox(
                        14,
                        installed,
                        field(level, translations.translate("update.notifications")),
                        force,
                        versionField,
                        feedback));
        busy(false);
        versions.valueProperty().addListener((observable, old, value) -> {
            if (value != null) {
                selected = value.check();
                showSelection();
            }
        });
        force.selectedProperty().addListener((observable, old, value) -> invalidateSelection());
        check.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            check();
        });
        download.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            download();
        });
        install.addEventFilter(ActionEvent.ACTION, e -> {
            if (scheduled) return;
            e.consume();
            if (!busy && prepared != null) {
                beforeInstall.accept(() -> {
                    if (!closed && !busy) handOff();
                });
            }
        });
    }

    private void invalidateSelection() {
        versions.getItems().clear();
        selected = null;
        status.setText("");
        busy(false);
    }

    private void busy(boolean value) {
        busy = value;
        boolean available = selected != null && selected.available() && selected.installable();
        boolean ready = prepared != null;
        progress.setVisible(value);
        force.setDisable(value || ready);
        level.setDisable(value || ready);
        versions.setDisable(value || ready);
        versionField.setVisible(!versions.getItems().isEmpty());
        check.setVisible(!ready);
        check.setDisable(value);
        download.setVisible(available && !ready);
        download.setDisable(value);
        install.setVisible(ready);
        install.setDisable(value);
        check.setDefaultButton(!available && !ready);
        download.setDefaultButton(available && !ready);
        install.setDefaultButton(ready);
        var primary = javafx.css.PseudoClass.getPseudoClass("recommended");
        check.pseudoClassStateChanged(primary, !available);
        download.pseudoClassStateChanged(primary, true);
        install.pseudoClassStateChanged(primary, true);
    }

    private void observe(UpdateCheck task) {
        initialCheck = task;
        switch (task.getState()) {
            case SUCCEEDED -> showResult(task.getValue());
            case FAILED -> showFailure(task.getException());
            default -> {
                busy(true);
                status.setText(translations.translate("update.checking"));
                task.setOnSucceeded(event -> showResult(task.getValue()));
                task.setOnFailed(event -> showFailure(task.getException()));
            }
        }
    }

    private void showResult(UpdateCheck.Result result) {
        service = result.service();
        installed.setText(translations.translate("update.installed", service.currentVersion()));
        selected = result.selection();
        if (selected.available()) showSelection();
        else showStatus("update.none", selected.installable());
    }

    private void check() {
        boolean reinstall = force.isSelected();
        var maximum = level.getValue();
        invalidateSelection();
        busy(true);
        status.setText(translations.translate("update.checking"));
        worker.execute(() -> {
            try {
                var created = factory.create();
                var choices = created.choices(reinstall, cancellation);
                Platform.runLater(() -> {
                    if (closed) return;
                    service = created;
                    installed.setText(translations.translate("update.installed", created.currentVersion()));
                    showChoices(choices, maximum, created.canInstall());
                });
            } catch (Exception failure) {
                failed(failure);
            }
        });
    }

    private void showChoices(List<UpdateService.Choice> choices, UpdateLevel maximum, boolean installable) {
        if (choices.isEmpty()) {
            showStatus("update.none", installable);
            return;
        }
        versions.getItems().setAll(choices);
        var preferred = choices.stream()
                .filter(choice -> choice.level().compareTo(maximum) <= 0)
                .reduce((first, second) -> second)
                .orElse(choices.getFirst());
        versions.setValue(preferred);
    }

    private void showSelection() {
        showStatus(
                "update.available", selected.installable(), selected.release().version());
    }

    private void showStatus(String key, boolean installable, Object... arguments) {
        String message = translations.translate(key, arguments);
        if (!installable) message += "\n" + translations.translate("about.development");
        status.setText(message);
        busy(false);
    }

    private void download() {
        var selection = selected;
        var updater = service;
        busy(true);
        worker.execute(() -> {
            try {
                var ready = updater.prepare(
                        selection,
                        cancellation,
                        message -> Platform.runLater(() -> {
                            if (!closed) status.setText(message);
                        }));
                Platform.runLater(() -> {
                    if (closed) {
                        Thread.startVirtualThread(() -> cleanup(ready));
                        return;
                    }
                    prepared = ready;
                    status.setText(translations.translate("update.ready"));
                    busy(false);
                });
            } catch (Exception failure) {
                failed(failure);
            }
        });
    }

    private void handOff() {
        busy(true);
        cancel.setDisable(true);
        status.setText(translations.translate("update.starting"));
        worker.execute(() -> {
            try {
                prepared.handOff();
                Platform.runLater(() -> {
                    scheduled = true;
                    install.setDisable(false);
                    install.fire();
                });
            } catch (Exception failure) {
                var failed = prepared;
                prepared = null;
                cleanup(failed);
                failed(failure);
            }
        });
    }

    private void failed(Exception failure) {
        Platform.runLater(() -> {
            if (!closed) showFailure(failure);
        });
    }

    private void showFailure(Throwable failure) {
        if (failure instanceof CancellationException) log.debug("Update operation cancelled");
        else {
            log.error("Update operation failed", failure);
        }
        status.setText(
                failure instanceof CancellationException
                        ? translations.translate("gui.update_cancelled")
                        : translations.translate("update.failed", failure.getMessage()));
        cancel.setDisable(false);
        busy(false);
    }
}
