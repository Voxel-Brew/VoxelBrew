package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.printer.Printer;
import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.gui.gcode.GCodeEditor;
import dev.voxelbrew.util.preferences.PrinterProfileGcode;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

final class PrinterGcodeOverride extends VBox implements AutoCloseable {
    private final UserConfigService configuration;
    private final TranslationService translations;
    private final Consumer<Optional<PrinterProfileGcode>> changed;
    private final SimpleBooleanProperty available = new SimpleBooleanProperty();
    private final Label target = new Label();
    private final Label status = new Label();
    private final CheckBox override = new CheckBox();
    private final GCodeEditor before = new GCodeEditor();
    private final GCodeEditor after = new GCodeEditor();
    private final Button save = new Button();
    private final Label hint = new Label();
    private String profileId;
    private Object project;
    private Printer printer;
    private Optional<PrinterProfileGcode> stored = Optional.empty();

    PrinterGcodeOverride(
            UserConfigService configuration,
            TranslationService translations,
            Consumer<Optional<PrinterProfileGcode>> changed) {
        super(8);
        this.configuration = configuration;
        this.translations = translations;
        this.changed = changed;
        target.setId("slicer-gcode-target");
        override.setText(text("overrideProfileGcode"));
        override.setId("printer-gcode-override");
        UiHelp.describe(override, text("projectGcodeHint"));
        before.setId("slicer-before-print-gcode");
        before.setPrefHeight(120);
        before.disableProperty().bind(override.selectedProperty().not());
        before.editableProperty().bind(override.selectedProperty());
        after.setId("slicer-after-print-gcode");
        after.setPrefHeight(120);
        after.disableProperty().bind(before.disableProperty());
        after.editableProperty().bind(before.editableProperty());
        var locked = available.not();
        override.disableProperty().bind(locked);
        save.disableProperty().bind(locked);
        var beforeLabel = new Label(text("beforePrintGcode"));
        beforeLabel.setLabelFor(before);
        var afterLabel = new Label(text("afterPrintGcode"));
        afterLabel.setLabelFor(after);
        save.setText(text("save"));
        save.setId("slicer-gcode-save");
        UiHelp.describe(save, text("gcodeSaved"));
        save.setOnAction(event -> save());
        hint.setWrapText(true);
        hint.setText(text("projectGcodeHint"));
        status.setWrapText(true);
        getChildren().addAll(target, override, beforeLabel, before, afterLabel, after, hint, save, status);
        reload();
    }

    void setTarget(Object identity, String profile, Printer next, Optional<PrinterProfileGcode> commands) {
        if (project == identity
                && Objects.equals(profileId, profile)
                && Objects.equals(printer, next)
                && stored.equals(commands)) return;
        project = identity;
        profileId = profile;
        printer = next;
        stored = commands;
        reload();
    }

    void reload() {
        target.setText(printer == null ? text("profileGcode") : printer.name());
        status.setText("");
        override.setSelected(false);
        available.set(false);
        before.setText("");
        after.setText("");
        if (profileId == null) return;
        try {
            var commands = stored.orElseGet(() -> PrinterProfileGcode.load(configuration, profileId));
            before.setText(commands.before());
            after.setText(commands.after());
            override.setSelected(stored.isPresent());
            available.set(true);
        } catch (RuntimeException failure) {
            status.setText(failure.getMessage());
        }
    }

    @Override
    public void close() {
        before.close();
        after.close();
    }

    private void save() {
        try {
            var commands = override.isSelected()
                    ? Optional.of(new PrinterProfileGcode(before.getText(), after.getText()))
                    : Optional.<PrinterProfileGcode>empty();
            changed.accept(commands);
            reload();
            if (status.getText().isEmpty()) status.setText(text("gcodeSaved"));
        } catch (RuntimeException failure) {
            status.setText(failure.getMessage());
        }
    }

    private String text(String key) {
        return translations.translate("device." + key);
    }
}
