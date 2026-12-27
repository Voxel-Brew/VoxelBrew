package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.engine.printing.NozzleTemperatureFormula;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

final class NozzleTemperatureControls extends VBox {
    private final FormulaField temperature;
    private final Label status = new Label();
    private final Button reset;
    private final TranslationService translations;
    private final Consumer<String> commit;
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
            TranslationService translations,
            Supplier<ParameterSet> parameters,
            Consumer<String> commit,
            Runnable onDraftChanged) {
        super(7);
        this.translations = translations;
        this.commit = commit;
        setId("print-nozzle-temperature-settings");
        temperature = FormulaField.number("", parameters, ParameterUnit.NUMBER, translations)
                .bounds(NozzleTemperatureFormula.MIN_CELSIUS, true, NozzleTemperature.MAX_CELSIUS, true)
                .dragStep(1);
        temperature.setId("print-nozzle-temperature");
        temperature.setPromptText(translations.translate("print.nozzleTemperature.filamentPresets"));
        temperature.validateWith(value -> {
            if (value != Math.rint(value)) {
                throw new IllegalArgumentException(translations.translate("print.bed.wholeNumber"));
            }
            NozzleTemperatureFormula.requireIndependent(temperature.expression(), parameters.get());
        });
        var label = new Label(translations.translate("print.nozzleTemperature.label"));
        label.setLabelFor(temperature);
        reset = new Button(translations.translate("print.bed.reset"));
        reset.setId("print-nozzle-temperature-reset");
        UiHelp.install(reset, translations);
        status.setId("print-nozzle-temperature-status");
        status.setWrapText(true);
        getChildren().addAll(label, temperature, new HBox(8, reset, status));

        reset.setOnAction(event -> commit.accept(""));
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
        var setup = document.printSetup();
        setting = NozzleTemperature.read(setup);
        displayed = NozzleTemperatureFormula.expression(setup);
        if (displayed.isEmpty()) displayed = Objects.toString(setting.overrideCelsius(), null);
        if (displayed == null) displayed = preset(document);
        loading = true;
        try {
            temperature.setExpression(displayed);
        } finally {
            loading = false;
        }
        refresh();
    }

    void refresh() {
        temperature.refreshFormula();
        updateStatus();
    }

    boolean valid() {
        return valid;
    }

    boolean applyDraft() {
        if (!loading && valid && changed()) {
            commit.accept(temperature.expression());
        }
        return valid;
    }

    private boolean changed() {
        return !temperature.expression().strip().equals(displayed);
    }

    private void updateStatus() {
        boolean manual = changed() || setting.overrideCelsius() != null;
        String error = manual ? draftError() : "";
        valid = error.isEmpty();
        reset.setDisable(!manual);
        String source = translations.translate(manual ? "print.bed.manual" : "print.bed.preset");
        status.setText(valid ? source : error);
    }

    private String draftError() {
        try {
            if (!temperature.expression().isBlank()) temperature.integer();
            return "";
        } catch (IllegalArgumentException invalid) {
            return invalid.getMessage();
        }
    }
}
