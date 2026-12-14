package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.model.ExtrusionStart;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

final class ExtrusionStartFields extends VBox {
    private final ComboBox<Mode> mode = new ComboBox<>();
    private final ComboBox<ExtrusionStart.Plane> plane = new ComboBox<>();
    private final FormulaField offset;
    private final Map<ExtrusionStart.Plane, Feature.Plane> planes;
    private final TranslationService translations;

    private enum Mode {
        SKETCH,
        OFFSET,
        PLANE
    }

    ExtrusionStartFields(
            TranslationService translations,
            Supplier<ParameterSet> parameters,
            Map<ExtrusionStart.Plane, Feature.Plane> planes,
            Function<ExtrusionStart.Plane, String> planeName,
            ExtrusionStart initial,
            String offsetExpression) {
        super(5);
        this.translations = translations;
        this.planes = planes;
        mode.setId("extrude-start");
        mode.getItems().setAll(Mode.values());
        UiText.enums(mode, translations, "extrude.start.");
        mode.setValue(
                switch (initial) {
                    case ExtrusionStart.Sketch ignored -> Mode.SKETCH;
                    case ExtrusionStart.Offset ignored -> Mode.OFFSET;
                    case ExtrusionStart.Plane ignored -> Mode.PLANE;
                });
        plane.setId("extrude-start-plane");
        plane.getItems().setAll(planes.keySet());
        if (initial instanceof ExtrusionStart.Plane saved && !planes.containsKey(saved)) {
            plane.getItems().add(saved);
        }
        plane.setValue(
                initial instanceof ExtrusionStart.Plane saved
                        ? saved
                        : plane.getItems().stream().findFirst().orElse(null));
        UiText.choices(plane, planeName);
        double initialOffset = initial instanceof ExtrusionStart.Offset saved ? saved.millimeters() : 0;
        offset = FormulaField.number(
                offsetExpression.isEmpty() ? Double.toString(initialOffset) : offsetExpression,
                parameters,
                ParameterUnit.MM,
                translations);
        offset.setId("extrude-start-offset");
        var planeField = InspectorDetails.field(new Label(translations.translate("extrude.start.PLANE")), plane);
        var offsetField = InspectorDetails.field(new Label(translations.translate("dimension.startOffset")), offset);
        planeField.visibleProperty().bind(mode.valueProperty().isEqualTo(Mode.PLANE));
        planeField.managedProperty().bind(planeField.visibleProperty());
        offsetField.visibleProperty().bind(mode.valueProperty().isEqualTo(Mode.OFFSET));
        offsetField.managedProperty().bind(offsetField.visibleProperty());
        getChildren()
                .addAll(
                        InspectorDetails.field(new Label(translations.translate("extrude.start")), mode),
                        offsetField,
                        planeField);
    }

    javafx.beans.binding.BooleanBinding startsOnSketch() {
        return mode.valueProperty().isEqualTo(Mode.SKETCH);
    }

    ExtrusionStart value() {
        return switch (mode.getValue()) {
            case SKETCH -> ExtrusionStart.Sketch.PLANE;
            case OFFSET -> new ExtrusionStart.Offset(offset.value());
            case PLANE -> {
                if (!planes.containsKey(plane.getValue())) {
                    throw new IllegalArgumentException(translations.translate("extrude.chooseParallelPlane"));
                }
                yield plane.getValue();
            }
        };
    }

    double displacement(Feature.Plane sketch, ExtrusionStart start) {
        return switch (start) {
            case ExtrusionStart.Sketch ignored -> 0;
            case ExtrusionStart.Offset shift -> shift.millimeters();
            case ExtrusionStart.Plane selected ->
                ExtrusionStart.planeOffset(sketch, planes.get(selected)) - sketch.offsetZ();
        };
    }

    String offsetExpression() {
        return mode.getValue() == Mode.OFFSET ? offset.expression().strip() : "";
    }

    void onChange(Runnable change) {
        mode.valueProperty().addListener((o, a, b) -> change.run());
        plane.valueProperty().addListener((o, a, b) -> change.run());
        offset.textProperty().addListener((o, a, b) -> change.run());
    }
}
