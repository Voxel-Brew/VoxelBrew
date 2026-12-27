package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import java.util.Objects;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

final class NozzleTemperatureControls extends VBox {
    private final TextField temperature = new TextField();
    private final Label status = new Label();
    private final Button reset;
    private final TranslationService translations;
    private final Consumer<NozzleTemperature> commit;
    private NozzleTemperature setting = new NozzleTemperature(null);
    private String displayed = "";
    private boolean loading;
    private boolean valid = true;

    private static String preset(CadDocument document) {
        var setup = document.printSetup();
        if (setup.backendId().equals("orca") && !setup.instances().isEmpty()) return "";
        var materials = setup.instances().stream()
                .map(instance -> document.bodyStyle(instance.bodyId()).material())
                .map(material -> material.isBlank() ? setup.materialId() : material)
                .distinct()
                .toList();
        if (materials.size() > 1) return "";
        String material = materials.isEmpty() ? setup.materialId() : materials.getFirst();
        var value = NozzleTemperature.preset(material);
        return value.isPresent() ? Integer.toString((int) value.getAsDouble()) : "";
    }

    NozzleTemperatureControls(
            TranslationService translations, Consumer<NozzleTemperature> commit, Runnable onDraftChanged) {
        super(7);
        this.translations = translations;
        this.commit = commit;
        setId("print-nozzle-temperature-settings");
        temperature.setId("print-nozzle-temperature");
        temperature.setPrefColumnCount(5);
        temperature.setPromptText(translations.translate("print.nozzleTemperature.filamentPresets"));
        var label = new Label(translations.translate("print.nozzleTemperature.label"));
        label.setLabelFor(temperature);
        reset = new Button(translations.translate("print.bed.reset"));
        reset.setId("print-nozzle-temperature-reset");
        UiHelp.install(reset, translations);
        status.setId("print-nozzle-temperature-status");
        status.setWrapText(true);
        getChildren().addAll(label, new HBox(8, temperature, reset), status);

        reset.setOnAction(event -> commit.accept(new NozzleTemperature(null)));
        temperature.setOnAction(event -> applyDraft());
        temperature.focusedProperty().addListener((observable, before, focused) -> {
            if (!focused) applyDraft();
        });
        temperature.textProperty().addListener((observable, before, text) -> {
            if (loading) return;
            updateStatus();
            onDraftChanged.run();
        });
    }

    void load(CadDocument document) {
        setting = NozzleTemperature.read(document.printSetup());
        displayed = Objects.toString(setting.overrideCelsius(), null);
        if (displayed == null) displayed = preset(document);
        loading = true;
        try {
            temperature.setText(displayed);
        } finally {
            loading = false;
        }
        updateStatus();
    }

    boolean valid() {
        return valid;
    }

    boolean applyDraft() {
        if (!loading && valid && changed()) {
            commit.accept(new NozzleTemperature(NozzleTemperature.parseCelsius(temperature.getText())));
        }
        return valid;
    }

    private boolean changed() {
        return !temperature.getText().strip().equals(displayed);
    }

    private void updateStatus() {
        boolean edited = changed();
        String error = edited ? draftError() : "";
        valid = error.isEmpty();
        boolean manual = edited || setting.overrideCelsius() != null;
        reset.setDisable(!manual);
        String source = translations.translate(manual ? "print.bed.manual" : "print.bed.preset");
        status.setText(valid ? source : error);
    }

    private String draftError() {
        int celsius;
        try {
            celsius = NozzleTemperature.parseCelsius(temperature.getText());
        } catch (IllegalArgumentException invalid) {
            return translations.translate("print.bed.wholeNumber");
        }
        return NozzleTemperature.inRange(celsius)
                ? ""
                : translations.translate("print.nozzleTemperature.range", NozzleTemperature.MAX_CELSIUS);
    }
}
