package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.*;
import dev.voxelbrew.api.model.construction.ConstructionTools.InputRole;
import dev.voxelbrew.api.model.construction.ConstructionTools.Tool;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.construction.ConstructionEvaluator;
import dev.voxelbrew.engine.model.ModelSession;
import dev.voxelbrew.engine.parameters.FeatureDimensions;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

/** Window-local draft: preview never changes the document or its undo stack. */
final class ConstructionEditor extends VBox {
    private static final Vector ORIGIN = new Vector(0, 0, 0);

    private final List<ComboBox<Input>> selectors = new ArrayList<>();

    private final List<List<FormulaField>> coordinates = new ArrayList<>();

    private final DocumentController controller;

    private final Viewport viewport;

    private final TranslationService translations;

    private final ConstructionFeature original;

    private final String id;

    private final Tool tool;

    private final boolean percentage;

    private final Runnable finished;

    private final ModelSession.Snapshot snapshot;

    private final PauseTransition previewDelay = new PauseTransition(Duration.millis(150));

    private final FormulaField value;

    private final CheckBox alternate = new CheckBox();

    private final Label error = new Label();

    private int active;

    private long generation;

    private boolean closed;

    private boolean evaluating;

    private boolean applyRequested;

    private boolean previewRequested;

    private record Draft(ConstructionFeature feature, ParameterSet parameters) {}

    static String valueKey(Tool tool) {
        return switch (tool) {
            case OFFSET_PLANE -> "construction.distance";
            case ANGLED_PLANE -> "construction.angle";
            case TANGENT_PLANE, PLANE_ALONG_PATH, POINT_ALONG_PATH -> "construction.fraction";
            default -> null;
        };
    }

    static boolean usesPercentage(Tool tool) {
        return switch (tool) {
            case TANGENT_PLANE, PLANE_ALONG_PATH, POINT_ALONG_PATH -> true;
            default -> false;
        };
    }

    static String inputLabel(Input input, DocumentController controller, TranslationService translations) {
        return inputLabel(input, controller.snapshot().document(), controller.build(), translations);
    }

    static String inputLabel(
            Input input,
            dev.voxelbrew.api.model.CadDocument document,
            DocumentController.Build build,
            TranslationService translations) {
        if (input.selection() == Selection.ORIGIN_PLANE) return new String[] {"YZ", "XZ", "XY"}[input.index()];
        if (input.selection() == Selection.ORIGIN_AXIS) return "XYZ".substring(input.index(), input.index() + 1);
        if (input.selection() == Selection.DATUM) {
            return document.featureName(input.source(), input.source())
                    + (build.construction().get(input.source()) instanceof CoordinateSystem
                            ? " · " + new String[] {"O", "X", "Y", "Z", "YZ", "XZ", "XY"}[input.index()]
                            : "");
        }
        String name = translations.translate("construction.selection." + input.selection());
        return input.source().isEmpty()
                ? name
                : name + " " + (input.index() + 1) + " · " + input.source() + "/" + input.output();
    }

    private static String formulaBody(String expression) {
        return Expressions.isFormula(expression) ? expression.stripLeading().substring(1) : expression;
    }

    /** The model stores fractions, including expressions authored before the percentage field. */
    private static String showPercentage(String fraction) {
        if (fraction.isEmpty()) return "";
        if (fraction.startsWith("=(") && fraction.endsWith(")/100")) {
            return "=" + fraction.substring(2, fraction.length() - 5);
        }
        return "=(" + formulaBody(fraction) + ")*100";
    }

    ConstructionEditor(
            Tool tool,
            ConstructionFeature original,
            DocumentController controller,
            Viewport viewport,
            TranslationService translations,
            FlowPane actions,
            Runnable finished) {
        super(8);
        this.tool = tool;
        percentage = usesPercentage(tool);
        this.original = original;
        this.controller = controller;
        this.viewport = viewport;
        this.translations = translations;
        this.finished = finished;
        snapshot = controller.snapshot();
        id = original == null
                ? "construction-"
                        + controller.snapshot().document().uuidGenerator().next()
                : original.id();
        var hint = new Label(translations.translate("construction.select"));
        hint.setWrapText(true);
        getChildren().add(hint);
        var choices = inputChoices();
        addInputSelectors(choices);
        String key = valueKey(tool);
        value = valueField();
        if (key != null) {
            getChildren().add(InspectorDetails.field(new Label(translations.translate(key)), value));
            value.textProperty().addListener((o, before, after) -> updatePreview());
        }
        alternate.setText(translations.translate("construction.alternate"));
        if (original != null) alternate.setSelected(original.alternate());
        if (tool == Tool.MIDPLANE) getChildren().add(alternate);
        var apply = new Button(translations.translate("dialog.apply"));
        apply.setId("construction-apply");
        var cancel = new Button(translations.translate("action.cancel"));
        cancel.setId("construction-cancel");
        apply.setOnAction(event -> {
            previewDelay.stop();
            applyRequested = true;
            evaluate();
        });
        cancel.setOnAction(event -> {
            close();
            finished.run();
        });
        error.setWrapText(true);
        error.getStyleClass().add("error");
        error.setId("construction-error");
        apply.getStyleClass().add("primary");
        actions.getChildren().setAll(apply, cancel);
        getChildren().add(error);
        previewDelay.setOnFinished(event -> {
            previewRequested = true;
            evaluate();
        });
        selectors.forEach(selector -> selector.valueProperty().addListener((o, before, after) -> updatePreview()));
        coordinates.forEach(
                row -> row.forEach(field -> field.textProperty().addListener((o, before, after) -> updatePreview())));
        alternate.selectedProperty().addListener((o, before, after) -> updatePreview());
        activate(0);
        updatePreview();
    }

    void pick(String bodyId, int face) {
        pickTopology(bodyId, face, Selection.FACE);
    }

    void pickEdge(String bodyId, int edge) {
        pickTopology(bodyId, edge - 1, Selection.EDGE);
    }

    private void pickTopology(String bodyId, int index, Selection selection) {
        if (index < 0) return;
        controller.build().bodies().stream()
                .filter(b -> b.id().equals(bodyId))
                .findFirst()
                .ifPresent(body -> pickInput(new Input(
                        selection, body.output().featureId(), body.output().outputName(), index, ORIGIN)));
    }

    void pickDatum(String id) {
        var matches = selectors.get(active).getItems().stream()
                .filter(i -> i.selection() == Selection.DATUM && i.source().equals(id))
                .toList();
        if (matches.size() == 1) pickInput(matches.getFirst());
    }

    private void pickOrigin(Selection selection, int index) {
        pickInput(new Input(selection, "", "", index, ORIGIN));
    }

    private void pickInput(Input input) {
        var selector = selectors.get(active);
        if (!selector.getItems().contains(input)) return;
        selector.setValue(input);
        for (int i = active + 1; i < selectors.size(); i++) {
            if (selectors.get(i).getValue() == null) {
                activate(i);
                selectors.get(i).requestFocus();
                break;
            }
        }
    }

    private void activate(int slot) {
        active = slot;
        var choices = selectors.get(slot).getItems();
        viewport.showConstructionTargets(
                index -> choices.contains(Input.originPlane(index)),
                index -> choices.contains(new Input(Selection.ORIGIN_AXIS, "", "", index, ORIGIN)),
                index -> pickOrigin(Selection.ORIGIN_PLANE, index),
                index -> pickOrigin(Selection.ORIGIN_AXIS, index));
        viewport.pickEdges(choices.stream().anyMatch(input -> input.selection() == Selection.EDGE));
    }

    private FormulaField formulaField(String field, double initial, ParameterUnit unit) {
        var parameters = snapshot.document().parameters();
        var input = FormulaField.number(Double.toString(initial), () -> parameters, unit, translations);
        input.setId("construction-" + field.replace(':', '-'));
        var binding = parameters.binding(new ParameterSet.Target(id, field));
        if (!binding.isEmpty()) input.setExpression(binding);
        return input;
    }

    private FormulaField valueField() {
        double initial = original == null ? 0 : original.value();
        if (percentage) {
            var parameters = snapshot.document().parameters();
            var input = FormulaField.number(
                            BigDecimal.valueOf(initial)
                                    .movePointRight(2)
                                    .stripTrailingZeros()
                                    .toPlainString(),
                            () -> parameters,
                            ParameterUnit.NUMBER,
                            translations)
                    .displayUnit("%")
                    .bounds(0, true, 100, true);
            input.setId("construction-value");
            var binding = showPercentage(parameters.binding(new ParameterSet.Target(id, "value")));
            if (!binding.isEmpty()) input.setExpression(binding);
            return input;
        }
        var input = formulaField("value", initial, FeatureDimensions.constructionValueUnit(tool));
        if (tool == Tool.ANGLED_PLANE) input.bounds(-180, true, 180, true);
        return input;
    }

    private ParameterSet bind(ParameterSet parameters, String field, FormulaField input) {
        var target = new ParameterSet.Target(id, field);
        var expression = input == null ? "" : input.expression().strip();
        if (Expressions.isNumber(expression)) expression = "";
        var previous = parameters.binding(target);
        if (percentage && input == value && !expression.isEmpty()) {
            if (showPercentage(previous).equals(expression)) return parameters;
            expression = "=(" + formulaBody(expression) + ")/100";
        }
        return previous.equals(expression) ? parameters : parameters.bind(target, expression);
    }

    private Draft definition() {
        var inputs = new ArrayList<Input>();
        var parameters = snapshot.document().parameters();
        for (int i = 0; i < selectors.size(); i++) {
            var input = selectors.get(i).getValue();
            if (input == null) {
                throw new IllegalArgumentException(translations.translate("construction.select"));
            }
            if (input.selection() == Selection.POSITION) {
                var xyz = coordinates.get(i);
                input = new Input(
                        Selection.POSITION,
                        "",
                        "",
                        0,
                        new Vector(
                                xyz.get(0).value(),
                                xyz.get(1).value(),
                                xyz.get(2).value()));
            }
            for (int axis = 0; axis < 3; axis++) {
                parameters = bind(
                        parameters,
                        FeatureDimensions.constructionPositionField(i, axis),
                        input.selection() == Selection.POSITION
                                ? coordinates.get(i).get(axis)
                                : null);
            }
            inputs.add(input);
        }
        double numericValue = original == null ? 0 : original.value();
        if (valueKey(tool) != null) {
            numericValue = value.value();
            if (percentage) numericValue /= 100;
            parameters = bind(parameters, "value", value);
        }
        return new Draft(new ConstructionFeature(id, tool, inputs, numericValue, alternate.isSelected()), parameters);
    }

    private void updatePreview() {
        generation++;
        applyRequested = false;
        previewRequested = false;
        error.setText("");
        viewport.previewConstruction(null);
        previewDelay.stop();
        if (selectors.stream().allMatch(selector -> selector.getValue() != null)) previewDelay.playFromStart();
    }

    private void evaluate() {
        if (closed || evaluating || (!applyRequested && !previewRequested)) return;
        boolean commit = applyRequested;
        applyRequested = false;
        previewRequested = false;
        if (!controller.snapshot().equals(snapshot)) {
            viewport.previewConstruction(null);
            error.setText(translations.translate("construction.changed"));
            return;
        }
        try {
            var draft = definition();
            long request = generation;
            error.setText("");
            evaluating = true;
            controller
                    .previewConstruction(draft.feature(), draft.parameters())
                    .whenComplete((datum, failure) -> Platform.runLater(() -> {
                        evaluating = false;
                        if (closed) return;
                        if (request != generation) {
                            evaluate();
                            return;
                        }
                        if (!controller.snapshot().equals(snapshot)) {
                            viewport.previewConstruction(null);
                            error.setText(translations.translate("construction.changed"));
                            return;
                        }
                        if (failure != null) {
                            error.setText(
                                    failure.getCause() == null
                                            ? failure.getMessage()
                                            : failure.getCause().getMessage());
                        } else if (commit) {
                            close();
                            if (original == null) controller.add(draft.feature(), draft.parameters());
                            else {
                                controller.replaceFeature(draft.feature(), draft.parameters());
                            }
                            finished.run();
                        } else {
                            viewport.previewConstruction(datum);
                        }
                        evaluate();
                    }));
        } catch (RuntimeException failure) {
            evaluating = false;
            error.setText(failure.getMessage());
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        generation++;
        previewDelay.stop();
        viewport.previewConstruction(null);
        viewport.stopPlaneSelection();
        viewport.pickEdges(false);
    }

    boolean stale() {
        return !closed && !snapshot.equals(controller.snapshot());
    }

    private List<Input> inputChoices() {
        var choices = new ArrayList<Input>();
        for (int i = 0; i < 3; i++) {
            choices.add(Input.originPlane(i));
            choices.add(new Input(Selection.ORIGIN_AXIS, "", "", i, ORIGIN));
        }
        choices.add(new Input(Selection.ORIGIN_POINT, "", "", 0, ORIGIN));
        choices.add(new Input(Selection.POSITION, "", "", 0, ORIGIN));
        var upstream = new HashSet<String>();
        var datums = controller.build().construction();
        var document = snapshot.document();
        for (var feature : document.features().subList(0, document.cursor())) {
            if (feature.id().equals(id)) break;
            upstream.add(feature.id());
            if (datums.containsKey(feature.id())) {
                int parts = datums.get(feature.id()) instanceof CoordinateSystem ? 7 : 1;
                for (int part = 0; part < parts; part++) {
                    choices.add(new Input(Selection.DATUM, feature.id(), "", part, ORIGIN));
                }
            }
        }
        choices.addAll(controller.build().constructionInputs().keySet().stream()
                .filter(i -> upstream.contains(i.source()))
                .toList());
        return choices;
    }

    private boolean accepts(Input input, InputRole role) {
        return switch (input.selection()) {
            case ORIGIN_PLANE -> acceptsPlane(role);
            case ORIGIN_AXIS -> role == InputRole.AXIS;
            case ORIGIN_POINT, POSITION -> role == InputRole.POINT;
            case FACE, EDGE, VERTEX ->
                ConstructionEvaluator.acceptsTopology(
                        tool, role, controller.build().constructionInputs().get(input));
            case DATUM ->
                switch (controller.build().construction().get(input.source())) {
                    case Plane ignored -> acceptsPlane(role);
                    case Axis ignored -> role == InputRole.AXIS;
                    case Point ignored -> role == InputRole.POINT;
                    case CoordinateSystem ignored ->
                        switch (input.index()) {
                            case 0 -> role == InputRole.POINT;
                            case 1, 2, 3 -> role == InputRole.AXIS;
                            default -> acceptsPlane(role);
                        };
                };
        };
    }

    private boolean acceptsPlane(InputRole role) {
        return role == InputRole.PLANE || (role == InputRole.SURFACE && tool == Tool.AXIS_NORMAL);
    }

    private void addInputSelectors(List<Input> choices) {
        int count = tool.inputs().size();
        for (int i = 0; i < count; i++) {
            int slot = i;
            var selector = new ComboBox<Input>();
            selector.setId("construction-input-" + i);
            selector.setMaxWidth(Double.MAX_VALUE);
            selector.setMinWidth(0);
            selector.setPrefWidth(220);
            var role = tool.inputs().get(slot);
            selector.getItems()
                    .setAll(choices.stream()
                            .filter(input -> accepts(input, role))
                            .toList());
            UiText.choices(selector, input -> inputLabel(input, controller, translations));
            selector.setOnMousePressed(event -> {
                if (active != slot) activate(slot);
            });
            selector.focusedProperty().addListener((o, a, focused) -> {
                if (focused && active != slot) activate(slot);
            });
            var stored = original == null ? null : original.inputs().get(slot);
            List<FormulaField> xyz = List.of();
            if (role == InputRole.POINT || stored != null && stored.selection() == Selection.POSITION) {
                xyz = coordinateFields(slot, stored == null ? ORIGIN : stored.position());
            }
            var row = new VBox(4);
            for (int axis = 0; axis < xyz.size(); axis++) {
                row.getChildren()
                        .add(InspectorDetails.field(new Label("XYZ".substring(axis, axis + 1)), xyz.get(axis)));
            }
            row.visibleProperty().bind(selector.valueProperty().map(v -> v.selection() == Selection.POSITION));
            row.managedProperty().bind(row.visibleProperty());
            selectors.add(selector);
            coordinates.add(xyz);
            getChildren()
                    .addAll(
                            InspectorDetails.field(
                                    new Label(translations.translate(
                                            "construction.role." + tool.inputs().get(i))),
                                    selector),
                            row);
            if (stored != null) {
                selector.setValue(
                        stored.selection() == Selection.POSITION
                                ? new Input(Selection.POSITION, "", "", 0, ORIGIN)
                                : stored);
            }
        }
    }

    private List<FormulaField> coordinateFields(int slot, Vector position) {
        return List.of(
                formulaField(FeatureDimensions.constructionPositionField(slot, 0), position.x(), ParameterUnit.MM),
                formulaField(FeatureDimensions.constructionPositionField(slot, 1), position.y(), ParameterUnit.MM),
                formulaField(FeatureDimensions.constructionPositionField(slot, 2), position.z(), ParameterUnit.MM));
    }
}
