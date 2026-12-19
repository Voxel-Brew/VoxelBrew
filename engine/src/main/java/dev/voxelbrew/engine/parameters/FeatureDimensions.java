package dev.voxelbrew.engine.parameters;

import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.construction.ConstructionTools.Tool;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.sketch.*;
import dev.voxelbrew.engine.model.*;
import dev.voxelbrew.engine.sketch.*;
import java.util.*;
import javax.measure.Quantity;

/**
 * Shared field metadata and simultaneous dimension edits; solving is performed by the caller's
 * worker.
 */
public final class FeatureDimensions {
    public record Dimension(ParameterSet.Target target, ParameterUnit unit, double value) {
        public javax.measure.Unit<?> measurementUnit() {
            return unit.unit();
        }

        public Quantity<?> quantity() {
            return dev.voxelbrew.api.model.units.Measurements.quantity(value, unit.canonicalUnit());
        }

        @Override
        public String toString() {
            return target + " (" + unit + ")";
        }
    }

    public record Converted(SketchGeometry geometry, ParameterSet parameters) {}

    public static ParameterUnit unit(SketchGeometry.Type type) {
        return switch (type) {
            case ANGLE -> ParameterUnit.DEG;
            case RHO, TEXT_SPACING -> ParameterUnit.NUMBER;
            default -> ParameterUnit.MM;
        };
    }

    public static ParameterUnit constructionValueUnit(Tool tool) {
        return switch (tool) {
            case OFFSET_PLANE -> ParameterUnit.MM;
            case ANGLED_PLANE -> ParameterUnit.DEG;
            default -> ParameterUnit.NUMBER;
        };
    }

    public static String constructionPositionField(int input, int axis) {
        return "position:" + input + ":" + "xyz".charAt(axis);
    }

    private static boolean sharesOffsetPlane(Feature feature, List<Feature> all, ParameterSet.Binding binding) {
        if (feature instanceof Feature.Sketch sketch && binding.target().field().equals("offsetZ")) {
            return all.stream()
                    .anyMatch(f -> f.id().equals(binding.target().featureId())
                            && f instanceof Feature.Sketch other
                            && other.plane().id().equals(sketch.plane().id()));
        }
        return false;
    }

    public static List<Dimension> list(Feature feature) {
        var result = new ArrayList<Dimension>();
        java.util.function.BiConsumer<String, Double> length = (key, value) ->
                result.add(new Dimension(new ParameterSet.Target(feature.id(), key), ParameterUnit.MM, value));
        if (feature instanceof Feature.Sketch s) {
            if (!s.plane().isOrigin()) length.accept("offsetZ", s.plane().offsetZ());
            if (s.profile() instanceof Feature.Rectangle r) {
                length.accept("x", r.x());
                length.accept("y", r.y());
                length.accept("width", r.width());
                length.accept("height", r.height());
            } else if (s.profile() instanceof Feature.Circle c) {
                length.accept("centerX", c.centerX());
                length.accept("centerY", c.centerY());
                length.accept("diameter", c.diameter());
            } else if (s.profile() instanceof Feature.Constrained c) {
                for (var d : c.geometry().constraints()) {
                    if (SketchConstraints.drivingDimension(d)) {
                        result.add(new Dimension(
                                new ParameterSet.Target(s.id(), "constraint:" + d.id()),
                                unit(d.type()),
                                d.values().getFirst()));
                    }
                }
            }
        } else if (feature instanceof ConstructionFeature c) {
            result.add(new Dimension(
                    new ParameterSet.Target(c.id(), "value"), constructionValueUnit(c.tool()), c.value()));
            for (int i = 0; i < c.inputs().size(); i++) {
                var input = c.inputs().get(i);
                if (input.selection() != ConstructionFeature.Selection.POSITION) continue;
                length.accept(constructionPositionField(i, 0), input.position().x());
                length.accept(constructionPositionField(i, 1), input.position().y());
                length.accept(constructionPositionField(i, 2), input.position().z());
            }
        } else {
            solidDimensions(feature, result, length);
        }
        return List.copyOf(result);
    }

    private static void revolutionDimensions(Feature feature, List<Dimension> result) {
        var revolution = BodyRevolution.from(feature);
        if (revolution.extent() != BodyRevolution.Extent.FULL) {
            result.add(new Dimension(
                    new ParameterSet.Target(feature.id(), "angle"), ParameterUnit.DEG, revolution.angle()));
        }
        if (revolution.extent() == BodyRevolution.Extent.TWO_SIDES) {
            result.add(new Dimension(
                    new ParameterSet.Target(feature.id(), "oppositeAngle"),
                    ParameterUnit.DEG,
                    revolution.oppositeAngle()));
        }
    }

    private static void solidDimensions(
            Feature feature, List<Dimension> result, java.util.function.BiConsumer<String, Double> length) {
        if (BodyPattern.matches(feature)) {
            var p = BodyPattern.from(feature);
            if (p.kind() != BodyPattern.Kind.MIRROR) {
                result.add(new Dimension(
                        new ParameterSet.Target(feature.id(), "count"), ParameterUnit.NUMBER, p.firstCount()));
            }
            result.add(new Dimension(
                    new ParameterSet.Target(feature.id(), "step"),
                    p.kind() == BodyPattern.Kind.CIRCULAR ? ParameterUnit.DEG : ParameterUnit.MM,
                    p.firstStep()));
            if (p.kind() == BodyPattern.Kind.RECTANGULAR) {
                result.add(new Dimension(
                        new ParameterSet.Target(feature.id(), "rows"), ParameterUnit.NUMBER, p.secondCount()));
                length.accept("spacing", p.secondStep());
            }
        } else if (BodyRevolution.matches(feature)) {
            revolutionDimensions(feature, result);
        } else if (BodyEmboss.matches(feature)) {
            var emboss = BodyEmboss.from(feature);
            length.accept("depth", emboss.depth());
            length.accept("horizontal", emboss.horizontal());
            length.accept("vertical", emboss.vertical());
            result.add(
                    new Dimension(new ParameterSet.Target(feature.id(), "angle"), ParameterUnit.DEG, emboss.angle()));
        } else if (BodyExtrusion.matches(feature)) {
            extrusionDimensions(BodyExtrusion.from(feature), length);
        } else if (Rib.matches(feature)) {
            var rib = Rib.from(feature);
            length.accept("thickness", rib.thickness());
            if (rib.depth() != null) length.accept("depth", rib.depth());
        } else if (BodySweep.matches(feature)) {
            sweepDimensions(feature, result);
        } else if (feature instanceof Feature.EdgeFinish f) {
            length.accept("size", f.size());
        } else if (feature instanceof Feature.Shell s) {
            length.accept("thickness", s.thickness());
        } else if (feature instanceof Feature.SplitBody s) {
            length.accept("offset", s.plane().offset());
        }
    }

    private static void extrusionDimensions(
            BodyExtrusion extrusion, java.util.function.BiConsumer<String, Double> length) {
        if (extrusion.end() == null) {
            length.accept("distance", extrusion.extrusion().distance());
        }
        if (extrusion.start() instanceof ExtrusionStart.Offset offset) {
            length.accept("startOffset", offset.millimeters());
        }
    }

    private static void sweepDimensions(Feature feature, List<Dimension> result) {
        var sweep = BodySweep.from(feature);
        var id = feature.id();
        result.add(new Dimension(
                new ParameterSet.Target(id, "distance"),
                ParameterUnit.NUMBER,
                100 * sweep.settings().distance()));
        switch (sweep.guide()) {
            case BodySweep.Rail rail ->
                result.add(new Dimension(
                        new ParameterSet.Target(id, "railDistance"), ParameterUnit.NUMBER, 100 * rail.distance()));
            case BodySweep.Face ignored -> {}
            case null -> {
                result.add(new Dimension(
                        new ParameterSet.Target(id, "taper"),
                        ParameterUnit.DEG,
                        sweep.settings().taper()));
                result.add(new Dimension(
                        new ParameterSet.Target(id, "twist"),
                        ParameterUnit.DEG,
                        sweep.settings().twist()));
            }
        }
    }

    public static Dimension dimension(Feature feature, String field) {
        return list(feature).stream()
                .filter(d -> d.target().field().equals(field))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown or non-drivable dimension: " + feature.id() + "/" + field));
    }

    private static Feature applyExtrusion(BodyExtrusion extrusion, Map<String, Double> changes) {
        var start = changes.containsKey("startOffset")
                ? new ExtrusionStart.Offset(changes.get("startOffset"))
                : extrusion.start();
        var e = extrusion.extrusion();
        return new BodyExtrusion(
                        new Feature.Extrude(e.id(), e.profile(), changes.getOrDefault("distance", e.distance())),
                        extrusion.operation(),
                        extrusion.target(),
                        extrusion.additionalTargets(),
                        start,
                        extrusion.end())
                .feature();
    }

    public static Feature apply(Feature feature, Map<String, Double> changes) {
        if (changes.isEmpty()) return feature;
        changes.keySet().forEach(k -> dimension(feature, k));
        if (BodyPattern.matches(feature)) {
            var p = BodyPattern.from(feature);
            return new BodyPattern(
                            p.kind(),
                            p.source(),
                            p.axis(),
                            patternCount(changes.getOrDefault("count", (double) p.firstCount())),
                            patternCount(changes.getOrDefault("rows", (double) p.secondCount())),
                            changes.getOrDefault("step", p.firstStep()),
                            changes.getOrDefault("spacing", p.secondStep()))
                    .feature(feature.id());
        }
        if (BodyRevolution.matches(feature)) {
            var r = BodyRevolution.from(feature);
            return new BodyRevolution(
                            r.source(),
                            r.axis(),
                            r.projectAxis(),
                            r.extent(),
                            changes.getOrDefault("angle", r.angle()),
                            changes.getOrDefault("oppositeAngle", r.oppositeAngle()),
                            r.operation(),
                            r.targets())
                    .feature(feature.id());
        }
        if (feature instanceof ConstructionFeature c) {
            var inputs = new ArrayList<>(c.inputs());
            for (int i = 0; i < inputs.size(); i++) {
                var input = inputs.get(i);
                if (input.selection() != ConstructionFeature.Selection.POSITION) continue;
                var p = input.position();
                var position = new Vector(
                        changes.getOrDefault(constructionPositionField(i, 0), p.x()),
                        changes.getOrDefault(constructionPositionField(i, 1), p.y()),
                        changes.getOrDefault(constructionPositionField(i, 2), p.z()));
                inputs.set(
                        i,
                        new ConstructionFeature.Input(
                                input.selection(), input.source(), input.output(), input.index(), position));
            }
            return new ConstructionFeature(
                    c.id(), c.tool(), inputs, changes.getOrDefault("value", c.value()), c.alternate());
        }
        if (BodyEmboss.matches(feature)) {
            var emboss = BodyEmboss.from(feature);
            return new BodyEmboss(
                            emboss.profile(),
                            emboss.target(),
                            emboss.faces(),
                            changes.getOrDefault("depth", emboss.depth()),
                            changes.getOrDefault("horizontal", emboss.horizontal()),
                            changes.getOrDefault("vertical", emboss.vertical()),
                            changes.getOrDefault("angle", emboss.angle()),
                            emboss.flipNormal(),
                            emboss.tangentChain())
                    .feature(feature.id());
        }
        if (BodyExtrusion.matches(feature)) {
            return applyExtrusion(BodyExtrusion.from(feature), changes);
        }
        if (Rib.matches(feature)) {
            var rib = Rib.from(feature);
            return new Rib(
                            rib.profile(),
                            rib.target(),
                            changes.getOrDefault("thickness", rib.thickness()),
                            rib.thicknessDirection(),
                            rib.reversed(),
                            changes.getOrDefault("depth", rib.depth()))
                    .feature(feature.id());
        }
        if (BodySweep.matches(feature)) return applySweep(feature, changes);
        if (feature instanceof Feature.EdgeFinish f) {
            return new Feature.EdgeFinish(
                    f.id(), f.body(), f.kind(), changes.getOrDefault("size", f.size()), f.edges());
        }
        if (feature instanceof Feature.Shell s) {
            return new Feature.Shell(
                    s.id(), s.body(), changes.getOrDefault("thickness", s.thickness()), s.removedFace());
        }
        if (feature instanceof Feature.SplitBody s) {
            return new Feature.SplitBody(
                    s.id(),
                    s.body(),
                    new Feature.SplitPlane(
                            s.plane().normalX(),
                            s.plane().normalY(),
                            s.plane().normalZ(),
                            changes.getOrDefault("offset", s.plane().offset())));
        }
        return applySketch((Feature.Sketch) feature, changes);
    }

    private static Feature.Sketch applySketch(Feature.Sketch s, Map<String, Double> changes) {
        var plane =
                s.plane().withOffset(changes.getOrDefault("offsetZ", s.plane().offsetZ()));
        Feature.Profile profile = s.profile();
        if (profile instanceof Feature.Rectangle r) {
            profile = new Feature.Rectangle(
                    changes.getOrDefault("x", r.x()),
                    changes.getOrDefault("y", r.y()),
                    changes.getOrDefault("width", r.width()),
                    changes.getOrDefault("height", r.height()));
        } else if (profile instanceof Feature.Circle c) {
            profile = new Feature.Circle(
                    changes.getOrDefault("centerX", c.centerX()),
                    changes.getOrDefault("centerY", c.centerY()),
                    changes.getOrDefault("diameter", c.diameter()));
        } else if (profile instanceof Feature.Constrained c) {
            var next = c.geometry()
                    .withConstraints(c.geometry().constraints().stream()
                            .map(d -> changes.containsKey("constraint:" + d.id())
                                    ? SketchConstraints.drivingValue(d, changes.get("constraint:" + d.id()))
                                    : d)
                            .toList());
            profile = new Feature.Constrained(SketchSolver.solve(next).requireSolved());
        }
        return new Feature.Sketch(s.id(), s.profileId(), plane, profile);
    }

    private static Feature applySweep(Feature feature, Map<String, Double> changes) {
        var sweep = BodySweep.from(feature);
        var settings = sweep.settings();
        var guide = sweep.guide();
        if (guide instanceof BodySweep.Rail rail && changes.containsKey("railDistance")) {
            guide = new BodySweep.Rail(rail.path(), changes.get("railDistance") / 100, rail.scaling(), rail.extent());
        }
        var updated = new BodySweep.Settings(
                changes.containsKey("distance") ? changes.get("distance") / 100 : settings.distance(),
                settings.reversed(),
                settings.tangentChain(),
                settings.orientation(),
                changes.getOrDefault("taper", settings.taper()),
                changes.getOrDefault("twist", settings.twist()),
                settings.axis());
        return new BodySweep(sweep.section(), sweep.path(), guide, updated, sweep.operation(), sweep.targets())
                .feature(feature.id());
    }

    private static int patternCount(double value) {
        if (value != Math.rint(value) || value < 1 || value > 256) {
            throw new IllegalArgumentException("Pattern count must be a whole number from 1 to 256");
        }
        return (int) value;
    }

    public static Feature resolve(
            Feature feature, List<Feature> all, ParameterSet parameters, Map<String, Quantity<?>> values) {
        var changes = new LinkedHashMap<String, Double>();
        for (var binding : parameters.bindings()) {
            boolean own = binding.target().featureId().equals(feature.id());
            boolean sharedPlane = sharesOffsetPlane(feature, all, binding);
            if (!own && !sharedPlane) continue;
            if (own && FeatureText.isField(binding.target().field())) {
                FeatureText.field(feature, binding.target().field());
                continue;
            }
            var descriptor = dimension(feature, binding.target().field());
            double value = descriptor
                    .unit()
                    .modelValue(Expressions.evaluate(binding.expression(), descriptor.unit(), values::get));
            var previous = changes.put(descriptor.target().field(), value);
            if (previous != null && Math.abs(previous - value) > 1e-9) {
                throw new IllegalArgumentException("Conflicting expressions for shared plane " + feature.id());
            }
        }
        if (feature instanceof Feature.Sketch sketch && sketch.profile() instanceof Feature.Constrained profile) {
            var geometry = FeatureText.resolve(profile.geometry(), feature.id(), parameters, values);
            if (geometry != profile.geometry()) {
                if (changes.isEmpty()) geometry = SketchSolver.solve(geometry).requireSolved();
                feature = new Feature.Sketch(
                        sketch.id(), sketch.profileId(), sketch.plane(), new Feature.Constrained(geometry));
            }
        }
        return apply(feature, changes);
    }

    public static ParameterSet bind(CadDocument document, ParameterSet.Target target, String expression) {
        var feature = document.features().stream()
                .filter(f -> f.id().equals(target.featureId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Missing feature: " + target.featureId()));
        boolean text = FeatureText.isField(target.field());
        if (text) FeatureText.field(feature, target.field());
        else {
            dimension(feature, target.field());
        }
        var parameters = document.parameters();
        // One shared plane has one expression, regardless of which sketch is used to edit it.
        if (feature instanceof Feature.Sketch s && target.field().equals("offsetZ")) {
            for (var f : document.features()) {
                if (f instanceof Feature.Sketch other
                        && s.plane().id().equals(other.plane().id())) {
                    parameters = parameters.bind(new ParameterSet.Target(f.id(), "offsetZ"), "");
                }
            }
        }
        var result = parameters.bind(target, expression);
        result.validate();
        if (!expression.isBlank()) {
            var configs = new ArrayList<String>();
            configs.add("");
            result.configurations().forEach(c -> configs.add(c.id()));
            for (var id : configs) {
                var values = result.values(id);
                if (text) FeatureText.validate(expression, values, result.builtins());
                else {
                    Expressions.evaluate(
                            expression, dimension(feature, target.field()).unit(), values::get);
                }
            }
        }
        return result;
    }

    public static void validateBindings(List<Feature> features, ParameterSet parameters) {
        parameters.validate();
        var configurations = new ArrayList<String>();
        configurations.add("");
        parameters.configurations().forEach(c -> configurations.add(c.id()));
        for (var configuration : configurations) {
            var values = parameters.values(configuration);
            for (var binding : parameters.bindings()) {
                var feature = features.stream()
                        .filter(f -> f.id().equals(binding.target().featureId()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Missing bound feature: " + binding.target()));
                try {
                    if (FeatureText.isField(binding.target().field())) {
                        FeatureText.field(feature, binding.target().field());
                        FeatureText.validate(binding.expression(), values, parameters.builtins());
                    } else {
                        var dimension = dimension(feature, binding.target().field());
                        Expressions.evaluate(binding.expression(), dimension.unit(), values::get);
                    }
                } catch (IllegalArgumentException failure) {
                    throw new IllegalArgumentException(binding.target() + ": " + failure.getMessage(), failure);
                }
            }
        }
    }

    public static ParameterSet retainSketchBindings(ParameterSet parameters, String id, SketchGeometry geometry) {
        var fields = new HashSet<String>();
        geometry.constraints().stream()
                .filter(c -> SketchConstraints.drivingDimension(c))
                .forEach(c -> fields.add("constraint:" + c.id()));
        FeatureText.list(id, geometry).forEach(f -> fields.add(f.target().field()));
        return new ParameterSet(
                parameters.parameters(),
                parameters.configurations(),
                parameters.active(),
                parameters.bindings().stream()
                        .filter(b -> !b.target().featureId().equals(id)
                                || (!b.target().field().startsWith("constraint:")
                                        && !FeatureText.isField(b.target().field()))
                                || fields.contains(b.target().field()))
                        .toList(),
                parameters.uuidGenerator(),
                parameters.builtins());
    }

    public static SketchGeometry resolveSketch(SketchGeometry geometry, String featureId, ParameterSet parameters) {
        var values = parameters.values();
        geometry = FeatureText.resolve(geometry, featureId, parameters, values);
        var changes = new LinkedHashMap<String, Double>();
        for (var b : parameters.bindings()) {
            if (b.target().featureId().equals(featureId) && b.target().field().startsWith("constraint:")) {
                String id = b.target().field().substring(11);
                var c = geometry.constraints().stream()
                        .filter(d -> d.id().equals(id) && SketchConstraints.drivingDimension(d))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Missing bound sketch dimension: " + id));
                changes.put(
                        id,
                        unit(c.type()).modelValue(Expressions.evaluate(b.expression(), unit(c.type()), values::get)));
            }
        }
        return geometry.withConstraints(geometry.constraints().stream()
                .map(c -> changes.containsKey(c.id()) ? SketchConstraints.drivingValue(c, changes.get(c.id())) : c)
                .toList());
    }

    public static Converted convert(Feature.Sketch sketch, ParameterSet parameters) {
        var g = Sketches.fromProfile(sketch.profile());
        if (sketch.profile() instanceof Feature.Constrained) return new Converted(g, parameters);
        boolean rectangle = sketch.profile() instanceof Feature.Rectangle;
        String x = rectangle ? "x" : "centerX", y = rectangle ? "y" : "centerY";
        if (!parameters.binding(new ParameterSet.Target(sketch.id(), x)).isEmpty()
                || !parameters.binding(new ParameterSet.Target(sketch.id(), y)).isEmpty()) {
            var point = rectangle
                    ? g.entity("rectangle-bottom").ref(SketchGeometry.Part.START)
                    : g.entity("circle").ref(SketchGeometry.Part.CENTER);
            var position = g.point(point);
            g = g.withConstraints(g.constraints().stream()
                    .filter(c -> !c.id().equals("anchor"))
                    .toList());
            g = g.add(SketchConstraints.create(
                    g, x, SketchGeometry.Type.DISTANCE_X, List.of(SketchGeometry.ORIGIN, point), position.x()));
            g = g.add(SketchConstraints.create(
                    g, y, SketchGeometry.Type.DISTANCE_Y, List.of(SketchGeometry.ORIGIN, point), position.y()));
        }
        var bindings = new ArrayList<ParameterSet.Binding>();
        for (var b : parameters.bindings()) {
            var target = b.target();
            if (target.featureId().equals(sketch.id()) && !target.field().equals("offsetZ")) {
                target = new ParameterSet.Target(sketch.id(), "constraint:" + target.field());
            }
            bindings.add(new ParameterSet.Binding(target, b.expression()));
        }
        return new Converted(
                g,
                new ParameterSet(
                        parameters.parameters(),
                        parameters.configurations(),
                        parameters.active(),
                        bindings,
                        parameters.uuidGenerator(),
                        parameters.builtins()));
    }

    private FeatureDimensions() {}
}
