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
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

final class ExtrusionStartFields extends VBox {
    private final ComboBox<Mode> mode = new ComboBox<>();
    private final ComboBox<ExtrusionStart.Reference> plane = new ComboBox<>();
    private final ComboBox<EndMode> endMode = new ComboBox<>();
    private final ComboBox<ExtrusionStart.Reference> endPlane = new ComboBox<>();
    private final FormulaField offset;
    private final Map<ExtrusionStart.Reference, Feature.Plane> planes;
    private final TranslationService translations;
    private final ExtrusionStart initial;

    private enum EndMode {
        DISTANCE,
        PLANE
    }

    private enum Mode {
        SKETCH,
        OFFSET,
        PLANE
    }

    ExtrusionStartFields(
            TranslationService translations,
            Supplier<ParameterSet> parameters,
            Map<ExtrusionStart.Reference, Feature.Plane> planes,
            Function<ExtrusionStart.Reference, String> planeName,
            ExtrusionStart initial,
            String offsetExpression,
            ExtrusionStart.Reference end) {
        super(5);
        this.translations = translations;
        this.planes = planes;
        this.initial = initial;
        mode.setId("extrude-start");
        mode.getItems().setAll(Mode.values());
        UiText.enums(mode, translations, "extrude.start.");
        if (planes.isEmpty()) {
            String reason = translations.translate("extrude.noStartPlane");
            mode.setTooltip(new Tooltip(reason));
            mode.setCellFactory(list -> new ListCell<>() {
                @Override
                protected void updateItem(Mode item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : mode.getConverter().toString(item));
                    boolean unavailable = !empty && item == Mode.PLANE;
                    setDisable(unavailable);
                    setTooltip(unavailable ? new Tooltip(reason) : null);
                }
            });
        } else {
            mode.setTooltip(new Tooltip(translations.translate("extrude.pickStartPlaneHint")));
        }
        mode.setValue(
                switch (initial) {
                    case ExtrusionStart.Sketch ignored -> Mode.SKETCH;
                    case ExtrusionStart.Offset ignored -> Mode.OFFSET;
                    case ExtrusionStart.Reference ignored -> Mode.PLANE;
                });
        mode.valueProperty().addListener((observable, previous, selected) -> {
            if (selected == Mode.PLANE && planes.isEmpty() && previous != Mode.PLANE) mode.setValue(previous);
        });
        plane.setId("extrude-start-plane");
        plane.getItems().setAll(planes.keySet());
        plane.setDisable(planes.isEmpty());
        if (initial instanceof ExtrusionStart.Reference saved && !planes.containsKey(saved)) {
            plane.getItems().add(saved);
        }
        plane.setValue(
                initial instanceof ExtrusionStart.Reference saved
                        ? saved
                        : plane.getItems().stream().findFirst().orElse(null));
        UiText.choices(plane, planeName);
        var endField = configureEnd(end, planeName);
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
                        planeField,
                        InspectorDetails.field(new Label(translations.translate("extrude.end")), endMode),
                        endField);
    }

    private VBox configureEnd(ExtrusionStart.Reference end, Function<ExtrusionStart.Reference, String> planeName) {
        endMode.setId("extrude-end");
        endMode.getItems().setAll(EndMode.values());
        UiText.enums(endMode, translations, "extrude.end.");
        endMode.setValue(end == null ? EndMode.DISTANCE : EndMode.PLANE);
        endMode.setDisable(planes.isEmpty() && end == null);
        endMode.setTooltip(new Tooltip(
                translations.translate(planes.isEmpty() ? "extrude.noStartPlane" : "extrude.pickStartPlaneHint")));
        endPlane.setId("extrude-end-plane");
        endPlane.getItems().setAll(planes.keySet());
        if (end != null && !planes.containsKey(end)) endPlane.getItems().add(end);
        UiText.choices(endPlane, planeName);
        endPlane.setValue(end);
        endPlane.setPromptText(translations.translate("extrude.start.PLANE"));
        var endField = InspectorDetails.field(new Label(translations.translate("extrude.start.PLANE")), endPlane);
        endField.visibleProperty().bind(toPlane());
        endField.managedProperty().bind(endField.visibleProperty());
        return endField;
    }

    javafx.beans.binding.BooleanBinding toPlane() {
        return endMode.valueProperty().isEqualTo(EndMode.PLANE);
    }

    ExtrusionStart.Reference end() {
        if (endMode.getValue() == EndMode.DISTANCE) return null;
        if (endPlane.getValue() == null) {
            throw new IllegalArgumentException(translations.translate("extrude.pickStartPlaneHint"));
        }
        return endPlane.getValue();
    }

    boolean offers(ExtrusionStart.Reference reference) {
        return planes.containsKey(reference);
    }

    void selectPickedPlane(ExtrusionStart.Reference reference) {
        if (!offers(reference)) return;
        if (endMode.getValue() == EndMode.PLANE) {
            endPlane.setValue(reference);
            return;
        }
        plane.setValue(reference);
        mode.setValue(Mode.PLANE);
    }

    javafx.beans.binding.BooleanBinding startsOnSketch() {
        return mode.valueProperty().isEqualTo(Mode.SKETCH);
    }

    ExtrusionStart value() {
        return switch (mode.getValue()) {
            case SKETCH -> ExtrusionStart.Sketch.PLANE;
            case OFFSET -> new ExtrusionStart.Offset(offset.value());
            case PLANE -> {
                if (!planes.containsKey(plane.getValue()) && !initial.equals(plane.getValue())) {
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
            case ExtrusionStart.Reference selected ->
                ExtrusionStart.planeOffset(sketch, planes.get(selected)) - sketch.offsetZ();
        };
    }

    String offsetExpression() {
        return mode.getValue() == Mode.OFFSET ? offset.expression().strip() : "";
    }

    void onChange(Runnable change) {
        mode.valueProperty().addListener((o, a, b) -> change.run());
        plane.valueProperty().addListener((o, a, b) -> {
            if (mode.getValue() == Mode.PLANE) change.run();
        });
        endMode.valueProperty().addListener((o, a, b) -> change.run());
        endPlane.valueProperty().addListener((o, a, b) -> change.run());
        offset.textProperty().addListener((o, a, b) -> change.run());
    }
}
