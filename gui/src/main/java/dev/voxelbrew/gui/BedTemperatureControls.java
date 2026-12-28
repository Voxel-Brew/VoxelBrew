package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.BedSettings.Surface;
import dev.voxelbrew.api.model.printing.PrintProfile;
import dev.voxelbrew.engine.printing.CustomTemperatures;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableSet;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class BedTemperatureControls extends VBox {
    private final ComboBox<Surface> surface = new ComboBox<>();
    private final ObservableSet<Surface> unavailableSurfaces =
            FXCollections.observableSet(EnumSet.noneOf(Surface.class));
    private final FormulaField temperature;
    private final Label status = new Label();
    private final TranslationService translations;
    private final Consumer<BedSettings> commit;
    private BedSettings settings;
    private BedSettings.Target target;
    private String displayed = "";
    private Integer draft;
    private boolean customMaterial;
    private boolean loading;
    private boolean valid = true;

    BedTemperatureControls(
            TranslationService translations,
            Supplier<ParameterSet> parameters,
            Consumer<BedSettings> commit,
            Runnable onDraftChanged) {
        super(7);
        setId("print-bed-settings");
        this.translations = translations;
        this.commit = commit;
        surface.setId("print-build-surface");
        surface.setMaxWidth(Double.MAX_VALUE);
        surface.setButtonCell(surfaceCell());
        surface.setCellFactory(list -> {
            var cell = surfaceCell();
            cell.disableProperty()
                    .bind(Bindings.createBooleanBinding(
                            () -> unavailableSurfaces.contains(cell.getItem()),
                            unavailableSurfaces,
                            cell.itemProperty()));
            cell.opacityProperty()
                    .bind(Bindings.when(cell.disabledProperty()).then(0.45).otherwise(1.0));
            return cell;
        });
        surface.setConverter(new StringConverter<>() {
            @Override
            public String toString(Surface value) {
                return value == null ? "" : surfaceName(value);
            }

            @Override
            public Surface fromString(String value) {
                return Surface.parse(value);
            }
        });
        var surfaceLabel = new Label(translations.translate("print.bed.surface"));
        surfaceLabel.setLabelFor(surface);

        temperature = FormulaField.number("", parameters, ParameterUnit.NUMBER, translations)
                .dragStep(1);
        temperature.setId("print-bed-temperature");
        temperature.setPrefColumnCount(5);
        temperature.setMaxWidth(Double.MAX_VALUE);
        temperature.setDisable(true);
        temperature.validateWith(value -> {
            if (value != Math.rint(value)) {
                throw new IllegalArgumentException(translations.translate("print.bed.wholeNumber"));
            }
        });
        var temperatureLabel = new Label(translations.translate("print.bed.temperature"));
        temperatureLabel.setId("print-bed-temperature-label");
        temperatureLabel.setLabelFor(temperature);
        status.setId("print-bed-temperature-status");
        status.setWrapText(true);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        getChildren().addAll(surfaceLabel, surface, temperatureLabel, temperature, status);

        new ConfirmedComboSelection<>(surface, this::selectedSurface, this::selectSurface);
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
        customMaterial = CustomTemperatures.selected(setup);
        settings = BedSettings.read(setup);
        target = settings.target(document);
        displayed = Objects.toString(settings.custom() ? settings.overrideCelsius() : presetTemperature(), "");
        loading = true;
        try {
            updateSurfaceChoices(document);
            surface.setValue(selectedSurface());
            var maximum = target.maximumCelsius();
            temperature.bounds(0, true, maximum == null ? Double.POSITIVE_INFINITY : maximum, maximum != null);
            temperature.setExpression(displayed);
            temperature.setDisable(selectedSurface() != Surface.CUSTOM);
        } finally {
            loading = false;
        }
        updateStatus();
    }

    boolean valid() {
        return valid;
    }

    boolean applyDraft() {
        if (!loading && valid && draft != null && changed()) {
            commit.accept(new BedSettings(settings.surface(), draft));
        }
        return valid;
    }

    private void selectSurface() {
        var selected = surface.getValue();
        if (loading || selected == null) return;
        if (!surface.getItems().contains(selected) || unavailableSurfaces.contains(selected)) {
            surface.setValue(selectedSurface());
            return;
        }
        if (selected == Surface.CUSTOM) {
            if (!settings.custom() && !customMaterial) {
                commit.accept(new BedSettings(settings.surface(), presetTemperature(), true));
                temperature.requestFocus();
            }
        } else if (settings.custom() || selected != settings.surface()) {
            commit.accept(new BedSettings(selected, null));
        }
    }

    private Surface selectedSurface() {
        if (customMaterial || settings.custom()) return Surface.CUSTOM;
        return surface.getItems().contains(settings.surface()) ? settings.surface() : null;
    }

    private void updateSurfaceChoices(CadDocument document) {
        var setup = document.printSetup();
        var filament = List.of(setup.materialId());
        var visible = new ArrayList<Surface>();
        for (var candidate : Surface.values()) {
            if (candidate == Surface.CUSTOM) continue;
            var preset = new BedSettings(candidate, null);
            boolean supported = PrintProfile.materialPresets().stream()
                    .anyMatch(material ->
                            preset.target(setup, List.of(material.id())).issue() != BedSettings.Issue.NO_PRESET);
            if (!supported) continue;
            visible.add(candidate);
            if (!customMaterial
                    && preset.target(setup, filament).issue() == null
                    && preset.target(document).issue() == null) {
                unavailableSurfaces.remove(candidate);
            } else {
                unavailableSurfaces.add(candidate);
            }
        }
        visible.add(Surface.CUSTOM);
        unavailableSurfaces.retainAll(visible);
        if (!surface.getItems().equals(visible)) surface.getItems().setAll(visible);
    }

    private ListCell<Surface> surfaceCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(Surface item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : surfaceName(item));
            }
        };
    }

    private String surfaceName(Surface value) {
        return switch (value) {
            case SMOOTH_PEI -> translations.translate("print.bed.smoothPei");
            case TEXTURED_PEI -> translations.translate("print.bed.texturedPei");
            case SUPERTACK -> "SuperTack";
            case HIGH_TEMP -> translations.translate("print.bed.highTemp");
            case BAMBU_3D_EFFECT -> "Bambu 3D Effect Plate";
            case GRAPHIC_EFFECT -> "Snapmaker Graphic Effect Plate";
            case CUSTOM -> translations.translate("print.bed.custom");
        };
    }

    private Integer presetTemperature() {
        return target.issue() == null ? target.celsius() : null;
    }

    private boolean changed() {
        return !temperature.getText().strip().equals(displayed);
    }

    private void updateStatus() {
        draft = null;
        String message = temperature.isDisabled() ? presetError() : draftError();
        valid = message.isEmpty();
        status.setText(message);
    }

    private String draftError() {
        if (temperature.getText().isBlank()) return translations.translate("print.bed.wholeNumber");
        try {
            draft = temperature.integer();
            return "";
        } catch (IllegalArgumentException invalid) {
            return invalid.getMessage();
        }
    }

    private String presetError() {
        return switch (target.issue()) {
            case null -> "";
            case NO_PRESET -> translations.translate("print.bed.noPreset");
            case CONFLICTING_PRESETS -> translations.translate("print.bed.conflict");
            case MISSING_CUSTOM_TEMPERATURE -> translations.translate("print.bed.wholeNumber");
            case OUTSIDE_PRINTER_RANGE -> translations.translate("print.bed.range", target.maximumCelsius());
        };
    }
}
