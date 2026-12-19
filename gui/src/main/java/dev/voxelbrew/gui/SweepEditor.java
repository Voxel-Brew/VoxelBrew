package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.construction.ConstructionGeometry;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.model.BodySweep;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

/** The viewport can supply body references while the form also exposes every available input by name. */
final class SweepEditor extends VBox {
    private final Map<String, DocumentController.Body> bodies = new LinkedHashMap<>();
    private final Map<Feature.BodyRef, CheckBox> targets = new LinkedHashMap<>();
    private final ComboBox<BodySweep.Section> section = new ComboBox<>();
    private final ComboBox<BodySweep.Path> path = new ComboBox<>();
    private final ComboBox<BodySweep.Path> rail = new ComboBox<>();
    private final ComboBox<BodySweep.Face> surface = new ComboBox<>();
    private final ComboBox<GuideMode> guide = new ComboBox<>();
    private final ComboBox<BodySweep.RailScaling> scaling = new ComboBox<>();
    private final ComboBox<BodySweep.RailExtent> extent = new ComboBox<>();
    private final ComboBox<BodySweep.Orientation> orientation = new ComboBox<>();
    private final ComboBox<BodySweep.Axis> axis = new ComboBox<>();
    private final ComboBox<BodySweep.Operation> operation = new ComboBox<>();
    private final ComboBox<SweepAnalysis> analysis = new ComboBox<>();
    private final FormulaField distance;
    private final FormulaField railDistance;
    private final FormulaField taper;
    private final FormulaField twist;
    private final ParameterSet parameters;
    private final String featureId;
    private final CheckBox reverse;
    private final CheckBox chain;
    private Pick pick = Pick.NONE;
    private Runnable change = () -> {};

    private enum GuideMode {
        NONE,
        RAIL,
        SURFACE
    }

    private enum Pick {
        NONE,
        SECTION,
        PATH,
        RAIL,
        SURFACE
    }

    private static void addSketch(
            Feature.Sketch sketch,
            Function<String, String> labels,
            TranslationService translations,
            Map<BodySweep.Section, String> sections,
            Map<BodySweep.Path, String> paths) {
        var name = labels.apply(sketch.id());
        if (sketch.profile() instanceof Feature.Constrained constrained) {
            try {
                var regions = SketchProfiles.selectableRegions(constrained.geometry());
                for (int i = 0; i < regions.size(); i++) {
                    sections.put(
                            new BodySweep.Profile(new Feature.ProfileRef(
                                    sketch.id(), SketchProfiles.regionProfileId(sketch.profileId(), regions.get(i)))),
                            name + " · " + translations.translate("sweep.region", i + 1));
                }
            } catch (IllegalArgumentException ignored) {
                // Open sketches remain selectable as paths.
            }
            for (var entity : constrained.geometry().entities()) {
                if (!entity.construction()
                        && switch (entity.kind()) {
                            case POINT, TEXT -> false;
                            default -> true;
                        }) {
                    paths.put(new BodySweep.SketchCurve(sketch.id(), entity.id()), name + " · " + entity.id());
                }
            }
        } else {
            sections.put(new BodySweep.Profile(new Feature.ProfileRef(sketch.id(), sketch.profileId())), name);
        }
    }

    private static String sectionName(
            BodySweep.Section value,
            Function<String, String> sketchLabel,
            Function<Feature.BodyRef, String> bodyLabel) {
        return switch (value) {
            case BodySweep.Profile profile -> sketchLabel.apply(profile.ref().sketchId());
            case BodySweep.Face face -> bodyLabel.apply(face.body()) + " · " + (face.index() + 1);
            case BodySweep.Body body -> bodyLabel.apply(body.ref());
        };
    }

    private static String pathName(
            BodySweep.Path value, Function<String, String> sketchLabel, Function<Feature.BodyRef, String> bodyLabel) {
        return switch (value) {
            case BodySweep.SketchCurve curve -> sketchLabel.apply(curve.sketchId()) + " · " + curve.entityId();
            case BodySweep.Edge edge -> bodyLabel.apply(edge.body()) + " · " + edge.index();
        };
    }

    private static Node field(TranslationService translations, String key, Node control) {
        return InspectorDetails.field(new Label(translations.translate(key)), control);
    }

    private static void visibleWhen(Node node, javafx.beans.value.ObservableBooleanValue show) {
        node.visibleProperty().bind(show);
        node.managedProperty().bind(show);
    }

    private static String binding(FormulaField field, boolean enabled) {
        if (!enabled) return "";
        var expression = field.expression();
        return Expressions.isNumber(expression) ? "" : expression;
    }

    private static <T> void restore(ComboBox<T> choice, T value) {
        if (!choice.getItems().contains(value)) choice.getItems().add(value);
        choice.setValue(value);
    }

    SweepEditor(
            List<Feature> history,
            List<DocumentController.Body> available,
            Map<String, ConstructionGeometry.Datum> construction,
            BodySweep original,
            String featureId,
            ParameterSet parameters,
            String selectedSketch,
            Function<String, String> sketchLabel,
            Function<Feature.BodyRef, String> bodyLabel,
            TranslationService translations,
            Consumer<Boolean> pickMode) {
        super(8);
        this.featureId = featureId;
        this.parameters = parameters;
        distance = formula("distance", "100", ParameterUnit.NUMBER, translations)
                .displayUnit("%")
                .bounds(0, false, 100, true);
        railDistance = formula("railDistance", "100", ParameterUnit.NUMBER, translations)
                .displayUnit("%")
                .bounds(0, false, 100, true);
        taper = formula("taper", "0", ParameterUnit.DEG, translations)
                .bounds(-BodySweep.TAPER_LIMIT, false, BodySweep.TAPER_LIMIT, false);
        twist = formula("twist", "0", ParameterUnit.DEG, translations)
                .bounds(-BodySweep.TWIST_LIMIT, true, BodySweep.TWIST_LIMIT, true);
        var sections = new LinkedHashMap<BodySweep.Section, String>();
        var paths = new LinkedHashMap<BodySweep.Path, String>();
        var surfaces = new LinkedHashMap<BodySweep.Face, String>();
        reverse = new CheckBox(translations.translate("sweep.reverse"));
        chain = new CheckBox(translations.translate("sweep.chain"));
        chain.setSelected(true);
        for (var feature : history) {
            if (feature instanceof Feature.Sketch sketch) addSketch(sketch, sketchLabel, translations, sections, paths);
        }
        for (var body : available) {
            bodies.put(body.id(), body);
            var name = bodyLabel.apply(body.output());
            sections.put(new BodySweep.Body(body.output()), name);
            body.planarFaces()
                    .forEach(face -> sections.put(
                            new BodySweep.Face(body.output(), face.faceIndex()),
                            name + " · " + translations.translate("sweep.face", face.faceIndex() + 1)));
            var faceEdges = body.faceEdges();
            for (int i = 0; i < faceEdges.length; i += 2) {
                int face = faceEdges[i];
                surfaces.putIfAbsent(
                        new BodySweep.Face(body.output(), face),
                        name + " · " + translations.translate("sweep.face", face + 1));
            }
            var samples = body.edgeSamples();
            for (int i = 0; i < samples.length; i += 4) {
                int edge = (int) samples[i];
                paths.putIfAbsent(
                        new BodySweep.Edge(body.output(), edge),
                        name + " · " + translations.translate("sweep.edge", edge));
            }
            targets.put(body.output(), new CheckBox(name));
        }
        section.setId("sweep-section");
        path.setId("sweep-path");
        rail.setId("sweep-rail");
        surface.setId("sweep-surface");
        orientation.setId("sweep-orientation");
        axis.setId("sweep-axis");
        operation.setId("sweep-operation");
        analysis.setId("sweep-analysis");
        section.getItems().setAll(sections.keySet());
        path.getItems().setAll(paths.keySet());
        rail.getItems().setAll(paths.keySet());
        surface.getItems().setAll(surfaces.keySet());
        UiText.choices(section, value -> sections.getOrDefault(value, sectionName(value, sketchLabel, bodyLabel)));
        UiText.choices(path, value -> paths.getOrDefault(value, pathName(value, sketchLabel, bodyLabel)));
        UiText.choices(rail, value -> paths.getOrDefault(value, pathName(value, sketchLabel, bodyLabel)));
        UiText.choices(
                surface,
                value -> surfaces.getOrDefault(
                        value,
                        bodyLabel.apply(value.body()) + " · "
                                + translations.translate("sweep.face", value.index() + 1)));
        guide.getItems().setAll(GuideMode.values());
        scaling.getItems().setAll(BodySweep.RailScaling.values());
        extent.getItems().setAll(BodySweep.RailExtent.values());
        orientation.getItems().setAll(BodySweep.Orientation.PERPENDICULAR, BodySweep.Orientation.PARALLEL);
        axis.getItems().addAll(BodySweep.OriginAxis.values());
        history.stream()
                .map(Feature::id)
                .filter(id -> construction.get(id) instanceof ConstructionGeometry.Axis)
                .map(BodySweep.DatumAxis::new)
                .forEach(axis.getItems()::add);
        UiText.choices(axis, value -> switch (value) {
            case BodySweep.OriginAxis origin -> translations.translate("sweep.axis.origin", origin.name());
            case BodySweep.DatumAxis datum -> sketchLabel.apply(datum.id());
        });
        operation.getItems().setAll(BodySweep.Operation.values());
        analysis.getItems().setAll(SweepAnalysis.values());
        UiText.enums(guide, translations, "sweep.guide.");
        UiText.enums(scaling, translations, "sweep.scale.");
        UiText.enums(extent, translations, "sweep.extent.");
        UiText.enums(orientation, translations, "sweep.orientation.");
        UiText.enums(operation, translations, "sweep.operation.");
        UiText.enums(analysis, translations, "sweep.analysis.");
        guide.setValue(GuideMode.NONE);
        scaling.setValue(BodySweep.RailScaling.NONE);
        extent.setValue(BodySweep.RailExtent.FULL);
        orientation.setValue(BodySweep.Orientation.PERPENDICULAR);
        operation.setValue(BodySweep.Operation.NEW_BODY);
        analysis.setValue(SweepAnalysis.NONE);
        section.valueProperty().addListener((observable, previous, next) -> {
            var aligned = BodySweep.Orientation.ALIGNED;
            if (next instanceof BodySweep.Body) {
                if (!orientation.getItems().contains(aligned)) {
                    orientation.getItems().add(aligned);
                }
            } else if (orientation.getItems().contains(aligned)) {
                if (orientation.getValue() == aligned) orientation.setValue(BodySweep.Orientation.PERPENDICULAR);
                orientation.getItems().remove(aligned);
            }
        });
        section.getItems().stream()
                .filter(s ->
                        s instanceof BodySweep.Profile p && p.ref().sketchId().equals(selectedSketch))
                .findFirst()
                .ifPresent(section::setValue);
        if (original != null) populate(original, bodyLabel);
        var targetList = new VBox(4);
        targetList.getChildren().setAll(targets.values());
        var targetRow = InspectorDetails.field(new Label(translations.translate("sweep.targets")), targetList);
        visibleWhen(
                targetRow,
                javafx.beans.binding.Bindings.createBooleanBinding(
                        () -> operation.getValue() != null
                                && !operation.getValue().createsBody(),
                        operation.valueProperty()));
        var railBox = new VBox(
                6,
                field(translations, "sweep.rail", picker(rail, Pick.RAIL, translations, pickMode)),
                field(translations, "sweep.extent", extent),
                field(translations, "sweep.railDistance", railDistance),
                field(translations, "sweep.scaling", scaling));
        visibleWhen(railBox, guide.valueProperty().isEqualTo(GuideMode.RAIL));
        var surfaceRow = field(translations, "sweep.surface", picker(surface, Pick.SURFACE, translations, pickMode));
        visibleWhen(surfaceRow, guide.valueProperty().isEqualTo(GuideMode.SURFACE));
        var axisRow = field(translations, "sweep.axis", axis);
        visibleWhen(axisRow, orientation.valueProperty().isEqualTo(BodySweep.Orientation.ALIGNED));
        var basic = new VBox(
                6,
                field(translations, "sweep.orientation", orientation),
                axisRow,
                field(translations, "sweep.taper", taper),
                field(translations, "sweep.twist", twist));
        visibleWhen(basic, guide.valueProperty().isEqualTo(GuideMode.NONE));
        var feature = new VBox(
                8,
                field(translations, "sweep.section", picker(section, Pick.SECTION, translations, pickMode)),
                field(translations, "sweep.path", picker(path, Pick.PATH, translations, pickMode)),
                new FlowPane(8, 4, chain, reverse),
                field(translations, "sweep.distance", distance),
                field(translations, "sweep.guide", guide),
                railBox,
                surfaceRow,
                basic,
                field(translations, "extrude.operation", operation),
                targetRow);
        var tabs = new TabPane(
                new Tab(translations.translate("sweep.feature"), feature),
                new Tab(
                        translations.translate("sweep.analysis"),
                        field(translations, "sweep.analysis.mode", analysis)));
        tabs.setId("sweep-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        getChildren().add(tabs);
    }

    private FormulaField formula(String key, String initial, ParameterUnit unit, TranslationService translations) {
        var field = FormulaField.number(initial, () -> parameters, unit, translations);
        field.setId("sweep-" + key);
        return field;
    }

    private void restoreFormula(FormulaField field, String key, double value) {
        var binding = parameters.binding(new ParameterSet.Target(featureId, key));
        field.setExpression(binding.isEmpty() ? Double.toString(value) : binding);
    }

    private void populate(BodySweep original, Function<Feature.BodyRef, String> bodyLabel) {
        restore(section, original.section());
        restore(path, original.path());
        var settings = original.settings();
        restoreFormula(distance, "distance", 100 * settings.distance());
        reverse.setSelected(settings.reversed());
        chain.setSelected(settings.tangentChain());
        orientation.setValue(settings.orientation());
        if (settings.axis() != null) restore(axis, settings.axis());
        restoreFormula(taper, "taper", settings.taper());
        restoreFormula(twist, "twist", settings.twist());
        operation.setValue(original.operation());
        original.targets()
                .forEach(ref -> targets.computeIfAbsent(ref, key -> new CheckBox(bodyLabel.apply(key)))
                        .setSelected(true));
        switch (original.guide()) {
            case BodySweep.Rail value -> {
                guide.setValue(GuideMode.RAIL);
                restore(rail, value.path());
                scaling.setValue(value.scaling());
                extent.setValue(value.extent());
                restoreFormula(railDistance, "railDistance", 100 * value.distance());
            }
            case BodySweep.Face value -> {
                guide.setValue(GuideMode.SURFACE);
                restore(surface, value);
            }
            case null -> {}
        }
    }

    private Node picker(Node choice, Pick input, TranslationService translations, Consumer<Boolean> mode) {
        var button = new Button(translations.translate("sweep.pick"));
        button.setId(choice.getId() + "-pick");
        button.setOnAction(event -> {
            pick = input;
            mode.accept(input == Pick.PATH || input == Pick.RAIL);
        });
        return new VBox(4, choice, button);
    }

    boolean picking() {
        return pick != Pick.NONE;
    }

    void pick(String id, Feature.BodyRef displayed, int index, boolean edge) {
        var body = bodies.get(id);
        if (body == null) {
            if (pick == Pick.SECTION) pickSketch(id, null);
            return;
        }
        if (!body.output().equals(displayed)) return;
        if (edge) {
            var candidate = new BodySweep.Edge(body.output(), index);
            var choice = pick == Pick.RAIL ? rail : path;
            choose(choice, candidate);
        } else if (index >= 0) {
            var face = new BodySweep.Face(body.output(), index);
            if (pick == Pick.SURFACE) choose(surface, face);
            if (pick == Pick.SECTION) choose(section, face);
        }
    }

    boolean pickSketch(String id, String entity) {
        if (pick == Pick.SECTION) {
            var profiles = section.getItems().stream()
                    .filter(value -> value instanceof BodySweep.Profile profile
                            && profile.ref().sketchId().equals(id))
                    .toList();
            if (profiles.size() != 1) return false;
            choose(section, profiles.getFirst());
            return true;
        }
        if ((pick == Pick.PATH || pick == Pick.RAIL) && entity != null) {
            var input = new BodySweep.SketchCurve(id, entity);
            var choice = pick == Pick.PATH ? path : rail;
            if (!choice.getItems().contains(input)) return false;
            choose(choice, input);
            return true;
        }
        return false;
    }

    void onChange(Runnable change) {
        this.change = () -> {
            pick = Pick.NONE;
            change.run();
        };
        for (var choice :
                List.of(section, path, rail, surface, guide, scaling, extent, operation, orientation, axis, analysis)) {
            choice.valueProperty().addListener(ignored -> this.change.run());
        }
        for (var field : List.of(distance, railDistance, taper, twist)) {
            field.textProperty().addListener(ignored -> this.change.run());
        }
        chain.selectedProperty().addListener(ignored -> this.change.run());
        reverse.selectedProperty().addListener(ignored -> this.change.run());
        targets.values().forEach(box -> box.selectedProperty().addListener(ignored -> this.change.run()));
        this.change.run();
    }

    private <T> void choose(ComboBox<T> choice, T value) {
        if (!choice.getItems().contains(value)) return;
        if (value.equals(choice.getValue())) change.run();
        else choice.setValue(value);
    }

    SweepAnalysis analysis() {
        return analysis.getValue();
    }

    double handleFraction(boolean guidePath) {
        try {
            return (guidePath ? railDistance : distance).value() / 100;
        } catch (IllegalArgumentException ignored) {
            return 1;
        }
    }

    void handleFraction(boolean guidePath, double fraction) {
        var field = guidePath ? railDistance : distance;
        field.setExpression(java.math.BigDecimal.valueOf(100 * Math.max(fraction, 0.0001))
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString());
    }

    BodySweep definition() {
        if (section.getValue() == null || path.getValue() == null) return null;
        boolean guided = guide.getValue() != GuideMode.NONE;
        var direction = guided ? BodySweep.Orientation.PERPENDICULAR : orientation.getValue();
        if (direction == BodySweep.Orientation.ALIGNED && axis.getValue() == null) return null;
        var settings = new BodySweep.Settings(
                distance.value() / 100,
                reverse.isSelected(),
                chain.isSelected(),
                direction,
                guided ? 0 : taper.value(),
                guided ? 0 : twist.value(),
                direction == BodySweep.Orientation.ALIGNED ? axis.getValue() : null);
        BodySweep.Guide guideInput = switch (guide.getValue()) {
            case NONE -> null;
            case RAIL ->
                rail.getValue() == null
                        ? null
                        : new BodySweep.Rail(
                                rail.getValue(), railDistance.value() / 100, scaling.getValue(), extent.getValue());
            case SURFACE -> surface.getValue();
        };
        if (guided && guideInput == null) return null;
        var selectedTargets = new ArrayList<Feature.BodyRef>();
        if (!operation.getValue().createsBody()) {
            targets.forEach((ref, check) -> {
                if (check.isSelected()) selectedTargets.add(ref);
            });
        }
        return new BodySweep(
                section.getValue(), path.getValue(), guideInput, settings, operation.getValue(), selectedTargets);
    }

    ParameterSet bindings() {
        var mode = guide.getValue();
        return parameters
                .bind(new ParameterSet.Target(featureId, "distance"), binding(distance, true))
                .bind(new ParameterSet.Target(featureId, "railDistance"), binding(railDistance, mode == GuideMode.RAIL))
                .bind(new ParameterSet.Target(featureId, "taper"), binding(taper, mode == GuideMode.NONE))
                .bind(new ParameterSet.Target(featureId, "twist"), binding(twist, mode == GuideMode.NONE));
    }
}
