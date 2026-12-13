package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Type;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

/** Keyboard entry for line length and angle, circle radius or rectangle size. */
final class SketchSizeEntry extends HBox {
    private final FormulaField first;
    private final FormulaField second;
    private final Shape shape;
    private final Vec anchor;
    private final Vec direction;
    private final double rectangleFactor;

    private boolean firstEdited;
    private boolean secondEdited;

    record Size(double value, String expression) {}

    record Dimensions(Shape shape, Size first, Size second) {
        private record DrivingSize(String entityId, Type type, Size size) {
            String constraintId() {
                return entityId + "-" + type.name();
            }
        }

        private List<DrivingSize> drivingSizes(String id) {
            boolean rectangle = shape == Shape.RECTANGLE || shape == Shape.CENTER_RECTANGLE;
            var sizes = new ArrayList<DrivingSize>(2);
            if (first != null) {
                sizes.add(new DrivingSize(
                        rectangle ? id + "-bottom" : id, shape == Shape.CIRCLE ? Type.RADIUS : Type.LENGTH, first));
            }
            if (second != null) {
                sizes.add(
                        new DrivingSize(rectangle ? id + "-right" : id, rectangle ? Type.LENGTH : Type.ANGLE, second));
            }
            return sizes;
        }

        SketchGeometry apply(SketchGeometry g, String id) {
            for (var entry : drivingSizes(id)) {
                g = g.add(SketchConstraints.create(
                        g,
                        entry.constraintId(),
                        entry.type(),
                        List.of(g.entity(entry.entityId()).ref()),
                        entry.size().value()));
            }
            return g;
        }

        ParameterSet bind(ParameterSet parameters, String featureId, String id) {
            for (var entry : drivingSizes(id)) {
                String expression = entry.size().expression();
                if (!Expressions.isNumber(expression)) {
                    parameters = parameters.bind(
                            new ParameterSet.Target(featureId, "constraint:" + entry.constraintId()), expression);
                }
            }
            return parameters;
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

    private static Size readSize(FormulaField field, boolean validate, double minimum) {
        try {
            var size = new Size(field.value(), field.expression());
            if (Double.isFinite(size.value()) && size.value() >= minimum) return size;
        } catch (IllegalArgumentException invalid) {
            // Select the invalid entry so the next keystroke replaces it.
        }
        if (validate) {
            if (!field.getStyleClass().contains("invalid")) {
                field.getStyleClass().add("invalid");
            }
            focus(field);
        }
        return null;
    }

    SketchSizeEntry(
            Vec anchor,
            Vec pointer,
            Shape shape,
            BiFunction<String, ParameterUnit, FormulaField> numeric,
            TranslationService translations,
            Consumer<Vec> preview,
            BiConsumer<Vec, Dimensions> finish) {
        super(5);
        this.anchor = anchor;
        this.shape = shape;
        direction = pointer.minus(anchor);
        rectangleFactor = shape == Shape.CENTER_RECTANGLE ? 2 : 1;
        setId("sketch-size-entry");
        setAlignment(Pos.CENTER_LEFT);
        setManaged(false);
        switch (shape) {
            case LINE -> {
                first = field(
                        "length",
                        translations.translate("constraint.LENGTH"),
                        numeric.apply(Double.toString(direction.length()), ParameterUnit.MM));
                second = field(
                        "angle",
                        translations.translate("constraint.ANGLE"),
                        numeric.apply(Double.toString(angleDegrees(direction)), ParameterUnit.DEG));
            }
            case CIRCLE -> {
                first = field(
                        "radius",
                        translations.translate("gui.radius"),
                        numeric.apply(Double.toString(direction.length()), ParameterUnit.MM));
                second = null;
            }
            case RECTANGLE, CENTER_RECTANGLE -> {
                first = field(
                        "width",
                        translations.translate("dimension.width"),
                        numeric.apply(Double.toString(Math.abs(direction.x()) * rectangleFactor), ParameterUnit.MM));
                second = field(
                        "height",
                        translations.translate("dimension.height"),
                        numeric.apply(Double.toString(Math.abs(direction.y()) * rectangleFactor), ParameterUnit.MM));
            }
            default -> throw new IllegalArgumentException("Unsupported sketch shape: " + shape);
        }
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
        var width = readSize(first, validate, 1e-6);
        if (width == null) return;
        double size = width.value();
        var firstValue = firstEdited || !secondEdited ? width : null;
        if (shape == Shape.LINE) {
            var angle = readSize(second, validate, Double.NEGATIVE_INFINITY);
            if (angle != null) {
                double radians = Math.toRadians(angle.value() % 360);
                accept.accept(
                        anchor.plus(new Vec(Math.cos(radians), Math.sin(radians)).times(size)),
                        new Dimensions(shape, firstValue, secondEdited ? angle : null));
            }
        } else if (second == null) {
            var axis = direction.length() > 0 ? direction.unit() : new Vec(1, 0);
            accept.accept(anchor.plus(axis.times(size)), new Dimensions(shape, width, null));
        } else {
            var height = readSize(second, validate, 1e-6);
            if (height != null) {
                accept.accept(
                        anchor.plus(new Vec(
                                Math.copySign(size / rectangleFactor, direction.x()),
                                Math.copySign(height.value() / rectangleFactor, direction.y()))),
                        new Dimensions(shape, firstValue, secondEdited ? height : null));
            }
        }
    }

    private FormulaField field(String id, String caption, FormulaField input) {
        input.setId("sketch-size-" + id);
        input.setAccessibleText(caption);
        input.setPrefColumnCount(12);
        input.textProperty().addListener(o -> input.getStyleClass().remove("invalid"));
        var label = new Label(caption);
        label.setMinWidth(Region.USE_PREF_SIZE);
        label.setLabelFor(input);
        getChildren().addAll(label, input);
        return input;
    }

    void begin(String typed) {
        focus(first);
        if (!typed.isEmpty()) first.replaceSelection(typed);
    }
}
