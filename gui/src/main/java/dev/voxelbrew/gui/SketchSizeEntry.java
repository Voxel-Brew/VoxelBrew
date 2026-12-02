package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Type;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;

/** Keyboard entry for line length and angle, circle radius or rectangle size. */
final class SketchSizeEntry extends HBox {
    private final TextField first;
    private final TextField second;
    private final Shape shape;
    private final Vec anchor;
    private final Vec direction;
    private final double rectangleFactor;
    private final SketchSettings settings;

    private boolean firstEdited;
    private boolean secondEdited;

    record Dimensions(Shape shape, Double first, Double second) {
        private static SketchGeometry add(SketchGeometry g, String id, Type type, double value) {
            var entity = g.entity(id);
            return g.add(SketchConstraints.create(g, id + "-" + type.name(), type, List.of(entity.ref()), value));
        }

        SketchGeometry apply(SketchGeometry g, String id) {
            if (shape == Shape.RECTANGLE || shape == Shape.CENTER_RECTANGLE) {
                if (first != null) g = add(g, id + "-bottom", Type.LENGTH, first);
                if (second != null) g = add(g, id + "-right", Type.LENGTH, second);
            } else {
                if (first != null) g = add(g, id, shape == Shape.CIRCLE ? Type.RADIUS : Type.LENGTH, first);
                if (second != null) g = add(g, id, Type.ANGLE, second);
            }
            return g;
        }
    }

    enum Shape {
        LINE,
        CIRCLE,
        RECTANGLE,
        CENTER_RECTANGLE
    }

    private static void focus(TextField field) {
        field.requestFocus();
        field.selectAll();
    }

    static double angleDegrees(Vec direction) {
        return Math.toDegrees(Math.atan2(direction.y(), direction.x()));
    }

    private static double readValue(TextField field, boolean validate, double minimum, double scale) {
        try {
            double value = DecimalInput.parse(field.getText()) * scale;
            if (Double.isFinite(value) && value >= minimum) return value;
        } catch (NumberFormatException invalid) {
            // Select the invalid entry so the next keystroke replaces it.
        }
        if (validate) {
            if (!field.getStyleClass().contains("invalid")) {
                field.getStyleClass().add("invalid");
            }
            focus(field);
        }
        return Double.NaN;
    }

    SketchSizeEntry(
            Vec anchor,
            Vec pointer,
            Shape shape,
            SketchSettings settings,
            TranslationService translations,
            Consumer<Vec> preview,
            BiConsumer<Vec, Dimensions> finish) {
        super(5);
        this.anchor = anchor;
        this.shape = shape;
        this.settings = settings;
        direction = pointer.minus(anchor);
        rectangleFactor = shape == Shape.CENTER_RECTANGLE ? 2 : 1;
        setId("sketch-size-entry");
        setAlignment(Pos.CENTER_LEFT);
        setManaged(false);
        switch (shape) {
            case LINE -> {
                first = lengthField("length", translations.translate("constraint.LENGTH"), direction.length());
                getChildren().add(new Label(settings.lengthUnit().toString()));
                second = field("angle", translations.translate("constraint.ANGLE"), angleDegrees(direction));
            }
            case CIRCLE -> {
                first = lengthField("radius", translations.translate("gui.radius"), direction.length());
                second = null;
            }
            case RECTANGLE, CENTER_RECTANGLE -> {
                first = lengthField(
                        "width", translations.translate("dimension.width"), Math.abs(direction.x()) * rectangleFactor);
                second = lengthField(
                        "height",
                        translations.translate("dimension.height"),
                        Math.abs(direction.y()) * rectangleFactor);
            }
            default -> throw new IllegalArgumentException("Unsupported sketch shape: " + shape);
        }
        getChildren()
                .add(new Label(shape == Shape.LINE ? "°" : settings.lengthUnit().toString()));
        javafx.beans.InvalidationListener changed = ignored -> submit(false, (point, sizes) -> preview.accept(point));
        first.textProperty().addListener(ignored -> firstEdited = true);
        if (second != null) second.textProperty().addListener(ignored -> secondEdited = true);
        first.textProperty().addListener(changed);
        if (second != null) second.textProperty().addListener(changed);
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.TAB) {
                event.consume();
                focus(first.isFocused() && second != null ? second : first);
            } else if (event.getCode() == KeyCode.ENTER) {
                event.consume();
                submit(true, finish);
            }
        });
    }

    private void submit(boolean validate, BiConsumer<Vec, Dimensions> accept) {
        double millimetersPerUnit = settings.modelLength(1);
        double size = readValue(first, validate, 1e-6, millimetersPerUnit);
        if (!Double.isFinite(size)) return;
        Double firstValue = firstEdited || !secondEdited ? size : null;
        if (shape == Shape.LINE) {
            double degrees = readValue(second, validate, Double.NEGATIVE_INFINITY, 1);
            if (Double.isFinite(degrees)) {
                double radians = Math.toRadians(degrees % 360);
                accept.accept(
                        anchor.plus(new Vec(Math.cos(radians), Math.sin(radians)).times(size)),
                        new Dimensions(shape, firstValue, secondEdited ? degrees : null));
            }
        } else if (second == null) {
            var axis = direction.length() > 0 ? direction.unit() : new Vec(1, 0);
            accept.accept(anchor.plus(axis.times(size)), new Dimensions(shape, size, null));
        } else {
            double h = readValue(second, validate, 1e-6, millimetersPerUnit);
            if (Double.isFinite(h)) {
                accept.accept(
                        anchor.plus(new Vec(
                                Math.copySign(size / rectangleFactor, direction.x()),
                                Math.copySign(h / rectangleFactor, direction.y()))),
                        new Dimensions(shape, firstValue, secondEdited ? h : null));
            }
        }
    }

    private TextField lengthField(String id, String caption, double millimeters) {
        return field(id, caption, settings.displayLength(millimeters));
    }

    private TextField field(String id, String caption, double value) {
        var input = new TextField(Double.toString(value));
        input.setId("sketch-size-" + id);
        input.setAccessibleText(caption);
        input.setPrefColumnCount(6);
        input.textProperty().addListener(o -> input.getStyleClass().remove("invalid"));
        var label = new Label(caption);
        label.setLabelFor(input);
        getChildren().addAll(label, input);
        return input;
    }

    void begin(String typed) {
        focus(first);
        if (!typed.isEmpty()) first.replaceSelection(typed);
    }
}
