package dev.voxelbrew.engine.model;

import static dev.voxelbrew.engine.model.Evaluation.State.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.ModelException;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionGeometry;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Entity;
import dev.voxelbrew.engine.feature.FeatureRegistry;
import dev.voxelbrew.engine.geometry.GeometryException;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.geometry.SweepGeometry;
import dev.voxelbrew.engine.sketch.BodyProjection;
import dev.voxelbrew.engine.sketch.FaceProjection;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import dev.voxelbrew.engine.sketch.SketchSolver;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Deterministic full replay. Only earlier, named outputs can be referenced. */
@lombok.extern.slf4j.Slf4j
public final class Evaluator {
    private static final class ReplayGeometry {
        private final List<Solid> owned = new ArrayList<>();
        private final Map<String, Feature.Sketch> sketches = new LinkedHashMap<>();
        private final Map<String, Feature.Plane> planes = new LinkedHashMap<>();
        private final Map<String, List<Entity>> projections = new LinkedHashMap<>();
        private final Map<Feature.BodyRef, Evaluation.Body> outputs = new LinkedHashMap<>();
        private final Map<String, Evaluation.Body> active = new LinkedHashMap<>();
        private final Map<String, Evaluation.PatternCopy> patternCopies = new LinkedHashMap<>();
        private final Map<String, Evaluation.SweepTrace> sweepTraces = new LinkedHashMap<>();
        private final Map<String, String> bodyComponents = new LinkedHashMap<>();
        private final boolean traceSweeps;
        private final Map<String, Integer> copyCounts = new LinkedHashMap<>();
        private final Map<String, dev.voxelbrew.api.model.construction.ConstructionGeometry.Datum> construction =
                new LinkedHashMap<>();

        private ReplayGeometry(boolean traceSweeps) {
            this.traceSweeps = traceSweeps;
        }

        private void rebuild(Feature feature, Function<Feature.Custom, Solid> customEvaluator) {
            switch (feature) {
                case ConstructionFeature definition -> rebuildConstructionFeature(definition);
                case Feature.Sketch s -> rebuildSketch(s);
                case Feature.Custom custom
                when BodyExtrusion.matches(custom) -> rebuildExtrude(BodyExtrusion.from(custom));
                case Feature.Custom custom
                when BodySweep.matches(custom) -> rebuildSweep(custom.id(), BodySweep.from(custom));
                case Feature.Custom custom
                when BodyRevolution.matches(custom) -> rebuildRevolution(custom.id(), BodyRevolution.from(custom));
                case Feature.Custom custom
                when BodyEmboss.matches(custom) -> rebuildEmboss(custom.id(), BodyEmboss.from(custom));
                case Feature.Custom custom
                when BodyLoft.matches(custom) -> rebuildLoft(custom.id(), BodyLoft.from(custom));
                case Feature.Custom custom
                when BodyPattern.matches(custom) -> rebuildPattern(custom.id(), BodyPattern.from(custom));
                case Feature.Custom custom
                when BodyJoin.matches(custom) -> rebuildJoin(custom.id(), BodyJoin.from(custom));
                case Feature.Custom custom when Rib.matches(custom) -> rebuildRib(custom.id(), Rib.from(custom));
                case Feature.Custom custom when CutTargets.through(custom) -> rebuildThroughCut(custom);
                case Feature.Custom custom -> rebuildCustom(custom, customEvaluator);
                case Feature.Extrude e -> rebuildExtrude(BodyExtrusion.from(e));
                case Feature.EdgeFinish finish -> rebuildEdgeFinish(finish);
                case Feature.Shell shell -> rebuildShell(shell);
                case Feature.SplitBody split -> rebuildSplitBody(split);
                case Feature.ThroughCut cut -> rebuildThroughCut(cut);
                default -> {}
            }
        }

        private void rebuildConstructionFeature(ConstructionFeature definition) {
            construction.put(
                    definition.id(),
                    dev.voxelbrew.engine.construction.ConstructionEvaluator.evaluate(
                            definition,
                            construction,
                            ref -> outputs.containsKey(ref) ? outputs.get(ref).solid() : null));
        }

        private Feature resolve(Feature feature, CadDocument document, Map<String, javax.measure.Quantity<?>> values) {
            var projected = feature instanceof Feature.Sketch sketch ? projectSketch(sketch) : feature;
            var resolved = dev.voxelbrew.engine.parameters.FeatureDimensions.resolve(
                    projected, document.features(), document.parameters(), values);
            if (feature instanceof Feature.Sketch old
                    && old.profile() instanceof Feature.Constrained original
                    && projected instanceof Feature.Sketch next
                    && resolved instanceof Feature.Sketch sketch
                    && sketch.profile() instanceof Feature.Constrained c) {
                var geometry = old.profile() != next.profile()
                        ? SketchSolver.solve(c.geometry()).requireSolved()
                        : c.geometry();
                geometry = SketchConstraints.resetMovedLabels(original.geometry(), geometry);
                if (geometry != c.geometry()) {
                    return new Feature.Sketch(
                            sketch.id(), sketch.profileId(), sketch.plane(), new Feature.Constrained(geometry));
                }
            }
            return resolved;
        }

        private Feature.Sketch projectSketch(Feature.Sketch sketch) {
            var s = resolveSketchPlane(sketch);
            if (s.profile() instanceof Feature.Constrained c) {
                var geometry = BodyProjection.refresh(
                        c.geometry(),
                        s.plane().frame(),
                        outputs.keySet(),
                        ref -> outputs.get(ref).solid().edgeSamples());
                if (geometry != c.geometry()) {
                    return new Feature.Sketch(s.id(), s.profileId(), s.plane(), new Feature.Constrained(geometry));
                }
            }
            return s;
        }

        private Feature.Sketch resolveSketchPlane(Feature.Sketch s) {
            if (!s.plane().constructionSupport().isEmpty()) {
                var datum = construction.get(s.plane().constructionSupport());
                if (!(datum instanceof ConstructionGeometry.Plane plane)) {
                    throw new ModelException(s.id(), "Supporting construction output is not a plane");
                }
                return new Feature.Sketch(
                        s.id(),
                        s.profileId(),
                        new Feature.Plane(
                                s.plane().id(),
                                s.plane().offsetZ(),
                                plane.frame(),
                                null,
                                s.plane().constructionSupport()),
                        s.profile());
            }
            if (s.plane().support() == null) return s;
            var support = s.plane().support();
            var source = outputs.get(support.body());
            if (source == null) throw new ModelException(s.id(), "Missing supporting body output " + support.body());
            var solid = source.solid();
            var faces = solid.planarFaces();
            var plane = new Feature.Plane(
                    s.plane().id(),
                    s.plane().offsetZ(),
                    support.resolve(faces, s.plane().frame()),
                    support);
            var edges = FaceProjection.edges(plane, faces, solid.faceEdges(), solid.edgeSamples());
            var profile = s.profile();
            if (profile instanceof Feature.Constrained c) {
                edges = FaceProjection.retainReferenceIds(c.geometry(), edges);
            }
            projections.put(s.id(), edges);
            if (profile instanceof Feature.Constrained c) {
                var next = FaceProjection.refresh(c.geometry(), edges);
                if (next != c.geometry()) profile = new Feature.Constrained(next);
            }
            return new Feature.Sketch(s.id(), s.profileId(), plane, profile);
        }

        private void rebuildSketch(Feature.Sketch s) {
            var earlier = planes.get(s.plane().id());
            if (earlier != null && !earlier.equals(s.plane())) {
                throw new ModelException(
                        s.id(), "conflicting definition of plane '" + s.plane().id() + "'");
            }
            planes.put(s.plane().id(), s.plane());
            sketches.put(s.id(), s);
        }

        private void rebuildCustom(Feature.Custom custom, Function<Feature.Custom, Solid> customEvaluator) {
            Solid solid = customEvaluator.apply(custom);
            owned.add(solid);
            var body = new Evaluation.Body(custom.id() + ".body", new Feature.BodyRef(custom.id(), "body"), solid);
            outputs.put(body.output(), body);
            active.put(body.id(), body);
        }

        private Feature.Plane extrusionReference(String id, ExtrusionStart.Reference position) {
            return switch (position) {
                case ExtrusionStart.Plane reference -> extrusionPlane(id, reference);
                case ExtrusionStart.BodyFace reference -> {
                    var source = outputs.get(reference.body());
                    if (source == null) {
                        throw new ModelException(id, "Missing body output for extrusion face");
                    }
                    yield reference.resolve(source.solid().planarFaces());
                }
            };
        }

        private void rebuildExtrude(BodyExtrusion definition) {
            var e = definition.extrusion();
            Feature.Sketch sketch = profile(e.id(), e.profile(), sketches);
            var plane = sketch.plane();
            double start = switch (definition.start()) {
                case ExtrusionStart.Sketch ignored -> plane.offsetZ();
                case ExtrusionStart.Offset offset -> plane.offsetZ() + offset.millimeters();
                case ExtrusionStart.Reference reference ->
                    ExtrusionStart.planeOffset(plane, extrusionReference(e.id(), reference));
            };
            var end = definition.end() == null
                    ? null
                    : ExtrusionEnd.relativeTo(plane, extrusionReference(e.id(), definition.end()));
            if (!Double.isFinite(start) || !Double.isFinite(end == null ? start + e.distance() : end.offset())) {
                throw new ModelException(e.id(), "Extrusion start and end must be finite");
            }
            Function<java.util.function.DoubleFunction<Solid>, Solid> sweep =
                    prism -> place(end == null ? prism.apply(e.distance()) : end.sweep(start, prism), plane.frame());
            Solid solid;
            var additionalBodies = new ArrayList<Evaluation.Body>();
            if (sketch.profile() instanceof Feature.Rectangle r) {
                solid = sweep.apply(
                        distance -> Solid.rectanglePrism(r.x(), r.y(), start, r.width(), r.height(), distance));
            } else if (sketch.profile() instanceof Feature.Circle c) {
                solid = sweep.apply(
                        distance -> Solid.circlePrism(c.centerX(), c.centerY(), start, c.diameter(), distance));
            } else if (sketch.profile() instanceof Feature.Constrained) {
                var regions = dev.voxelbrew.engine.sketch.SketchProfiles.referencedRegions(
                        sketch, e.profile().profileId());
                solid = sweep.apply(
                        distance -> Solid.profilePrism(regions.getFirst().profile(), start, distance));
                owned.add(solid);
                for (int region = 1; region < regions.size(); region++) {
                    var r = regions.get(region);
                    var extra = sweep.apply(distance -> Solid.profilePrism(r.profile(), start, distance));
                    owned.add(extra);
                    String name = "body-" + r.id();
                    var body = new Evaluation.Body(e.id() + "." + name, new Feature.BodyRef(e.id(), name), extra);
                    additionalBodies.add(body);
                }
            } else {
                throw new ModelException(e.id(), "unsupported extrusion profile");
            }
            if (!owned.contains(solid)) owned.add(solid);
            if (definition.target() != null) {
                var tools = new ArrayList<Solid>();
                tools.add(solid);
                additionalBodies.forEach(body -> tools.add(body.solid()));
                modifyTargets(
                        e.id(),
                        definition.targets(),
                        input -> input.combine(tools, definition.operation() == BodyExtrusion.Operation.CUT));
                return;
            }
            var body = new Evaluation.Body(e.id() + ".body", new Feature.BodyRef(e.id(), "body"), solid);
            outputs.put(body.output(), body);
            active.put(body.id(), body);
            for (var additional : additionalBodies) {
                outputs.put(additional.output(), additional);
                active.put(additional.id(), additional);
            }
        }

        private void rebuildEmboss(String id, BodyEmboss emboss) {
            var sketch = profile(id, emboss.profile(), sketches);
            var frame = sketch.plane()
                    .frame()
                    .compose(Transform.translation(0, 0, sketch.plane().offsetZ()));
            var regions = switch (sketch.profile()) {
                case Feature.Rectangle r -> {
                    double x = r.x(), y = r.y(), right = x + r.width(), top = y + r.height();
                    var lines = List.of(
                                    List.of(x, y, right, y),
                                    List.of(right, y, right, top),
                                    List.of(right, top, x, top),
                                    List.of(x, top, x, y))
                            .stream()
                            .map(values -> new PlanarProfile.Segment(PlanarProfile.Kind.LINE, values, false))
                            .toList();
                    yield List.of(new PlanarProfile(List.of(lines)));
                }
                case Feature.Circle c ->
                    List.of(new PlanarProfile(List.of(List.of(new PlanarProfile.Segment(
                            PlanarProfile.Kind.CIRCLE, List.of(c.centerX(), c.centerY(), c.diameter() / 2), false)))));
                case Feature.Constrained ignored ->
                    dev.voxelbrew.engine.sketch.SketchProfiles.referencedRegions(
                                    sketch, emboss.profile().profileId())
                            .stream()
                            .map(dev.voxelbrew.engine.sketch.SketchProfiles.Region::profile)
                            .toList();
                default -> throw new ModelException(id, "Unsupported emboss profile");
            };
            modifyTargets(
                    id,
                    List.of(emboss.target()),
                    input -> input.emboss(
                            regions,
                            emboss.resolveFaces(input),
                            frame,
                            emboss.depth(),
                            emboss.horizontal(),
                            emboss.vertical(),
                            emboss.angle(),
                            emboss.flipNormal(),
                            emboss.tangentChain()));
        }

        private void rebuildLoft(String id, BodyLoft loft) {
            var sections = new ArrayList<Solid.LoftSection>();
            for (var section : loft.sections()) {
                sections.add(
                        switch (section) {
                            case BodyLoft.SketchSection s -> {
                                var sketch = profile(id, s.profile(), sketches);
                                yield new Solid.LoftSection.Sketch(
                                        BodyLoft.planarProfile(sketch, s.profile()),
                                        sketch.plane().placement());
                            }
                            case BodyLoft.FaceSection f -> {
                                var source = outputs.get(f.face().body());
                                if (source == null) throw new ModelException(id, "Missing loft section body");
                                yield new Solid.LoftSection.Face(
                                        source.solid(), f.resolve(source.solid().planarFaces()));
                            }
                        });
            }
            var solid = Solid.loft(sections, loft.mergeEdges());
            owned.add(solid);
            if (loft.operation() == BodyLoft.Operation.NEW_BODY) {
                var body = new Evaluation.Body(id + ".body", new Feature.BodyRef(id, "body"), solid);
                outputs.put(body.output(), body);
                active.put(body.id(), body);
                return;
            }
            modifyTargets(id, loft.targets(), input -> switch (loft.operation()) {
                case JOIN -> input.join(List.of(solid));
                case CUT -> input.combine(List.of(solid), true);
                case INTERSECT -> input.intersect(List.of(solid));
                case NEW_BODY -> throw new IllegalStateException("New loft body has no target");
            });
        }

        private Feature.Plane extrusionPlane(String id, ExtrusionStart.Plane reference) {
            switch (reference.source()) {
                case ORIGIN -> {
                    return Feature.Plane.origin(reference.id());
                }
                case CONSTRUCTION -> {
                    if (construction.get(reference.id()) instanceof ConstructionGeometry.Plane plane) {
                        return new Feature.Plane(reference.id(), 0, plane.frame(), null);
                    }
                }
                case SKETCH -> {
                    var sketch = sketches.get(reference.id());
                    if (sketch != null) return sketch.plane();
                }
            }
            throw new ModelException(id, "Missing extrusion plane " + reference.id());
        }

        private void rebuildSweep(String id, BodySweep definition) {
            var settings = definition.settings();
            var tools = new ArrayList<Solid>();
            try (var fullPath = sweepPath(id, definition.path(), settings, 1);
                    var fullRail = definition.guide() instanceof BodySweep.Rail rail
                            ? sweepPath(id, rail.path(), settings, 1)
                            : null;
                    var guide = switch (definition.guide()) {
                        case BodySweep.Rail rail -> fullRail.trim(rail.distance(), null);
                        case BodySweep.Face face -> sweepSource(id, face.body()).sweepFace(face.index());
                        case null -> null;
                    };
                    var extent = fullPath.trim(1, perpendicularExtent(definition) ? guide : null);
                    var path = extent.trim(settings.distance(), null)) {
                if (traceSweeps) {
                    sweepTraces.put(
                            id,
                            new Evaluation.SweepTrace(
                                    extent.pathTrace(), fullRail == null ? new double[0] : fullRail.pathTrace()));
                }
                switch (definition.section()) {
                    case BodySweep.Profile section -> {
                        var sketch = profile(id, section.ref(), sketches);
                        for (var region :
                                SweepProfiles.sections(sketch, section.ref().profileId())) {
                            try (var input = SweepGeometry.sketch(region, sketch.plane(), true, false, 1)) {
                                tools.add(buildSweep(definition, input, path, guide));
                            }
                        }
                    }
                    case BodySweep.Face face -> {
                        try (var input = sweepSource(id, face.body()).sweepFace(face.index())) {
                            tools.add(buildSweep(definition, input, path, guide));
                        }
                    }
                    case BodySweep.Body body -> {
                        try (var input = sweepSource(id, body.ref()).sweepBody()) {
                            tools.add(buildSweep(definition, input, path, guide));
                        }
                    }
                }
            } finally {
                owned.addAll(tools);
            }
            if (definition.operation().createsBody()) {
                for (int i = 0; i < tools.size(); i++) {
                    String name = CutTargets.output(i);
                    var body = new Evaluation.Body(id + "." + name, new Feature.BodyRef(id, name), tools.get(i));
                    outputs.put(body.output(), body);
                    active.put(body.id(), body);
                    if (definition.operation() == BodySweep.Operation.NEW_COMPONENT) bodyComponents.put(body.id(), id);
                }
            } else {
                modifyTargets(id, definition.targets(), input -> switch (definition.operation()) {
                    case JOIN -> input.combine(tools, false);
                    case CUT -> input.combine(tools, true);
                    case INTERSECT -> input.intersect(tools);
                    case NEW_BODY, NEW_COMPONENT -> throw new IllegalStateException("Unexpected sweep operation");
                });
            }
        }

        private Solid buildSweep(BodySweep definition, SweepGeometry section, SweepGeometry path, SweepGeometry guide) {
            var settings = definition.settings();
            int scale = switch (definition.guide()) {
                case BodySweep.Rail rail ->
                    switch (rail.scaling()) {
                        case NONE -> 0;
                        case SCALE -> 1;
                        case STRETCH -> 2;
                    };
                case null, default -> 0;
            };
            return SweepGeometry.build(
                    section,
                    path,
                    guide,
                    scale,
                    settings.orientation() == BodySweep.Orientation.PARALLEL,
                    sweepAxis(settings.axis()),
                    settings.taper(),
                    settings.twist(),
                    perpendicularExtent(definition));
        }

        private double[] sweepAxis(BodySweep.Axis selection) {
            return switch (selection) {
                case BodySweep.OriginAxis axis ->
                    switch (axis) {
                        case X -> new double[] {1, 0, 0};
                        case Y -> new double[] {0, 1, 0};
                        case Z -> new double[] {0, 0, 1};
                    };
                case BodySweep.DatumAxis axis -> {
                    if (!(construction.get(axis.id()) instanceof ConstructionGeometry.Axis datum)) {
                        throw new IllegalArgumentException("The selected sweep datum is no longer an axis");
                    }
                    var direction = datum.direction();
                    yield new double[] {direction.x(), direction.y(), direction.z()};
                }
                case null -> new double[0];
            };
        }

        private boolean perpendicularExtent(BodySweep definition) {
            return definition.guide() instanceof BodySweep.Rail rail
                    && rail.extent() == BodySweep.RailExtent.PERPENDICULAR;
        }

        private SweepGeometry sweepPath(String id, BodySweep.Path path, BodySweep.Settings settings, double distance) {
            return switch (path) {
                case BodySweep.SketchCurve curve -> {
                    var sketch = sketches.get(curve.sketchId());
                    if (sketch == null) throw new ModelException(id, "Missing sketch for sweep path");
                    yield SweepGeometry.sketch(
                            SweepProfiles.path(sketch, curve.entityId(), settings.tangentChain()),
                            sketch.plane(),
                            false,
                            settings.reversed(),
                            distance);
                }
                case BodySweep.Edge edge ->
                    sweepSource(id, edge.body())
                            .sweepEdge(edge.index(), settings.tangentChain(), settings.reversed(), distance);
            };
        }

        private Solid sweepSource(String id, Feature.BodyRef ref) {
            var body = outputs.get(ref);
            if (body == null) throw new ModelException(id, "Missing sweep body output " + ref);
            return body.solid();
        }

        private void rebuildRevolution(String id, BodyRevolution definition) {
            var axis = switch (definition.axis()) {
                case BodyRevolution.SketchLine line ->
                    RevolutionGeometry.sketchAxis(sketches.get(line.sketchId()), line.entityId());
                case BodyRevolution.AxisReference reference ->
                    dev.voxelbrew.engine.construction.ConstructionEvaluator.revolutionAxis(
                            reference.input(),
                            construction,
                            ref -> outputs.containsKey(ref) ? outputs.get(ref).solid() : null);
            };
            var bodies = new ArrayList<Evaluation.Body>();
            switch (definition.source()) {
                case BodyRevolution.PlanarFace face -> {
                    var input = face.input();
                    var source = outputs.get(new Feature.BodyRef(input.source(), input.output()));
                    if (source == null) throw new ModelException(id, "Missing body output for revolution face");
                    bodies.add(revolutionBody(
                            id, "body", RevolutionGeometry.revolveFace(source.solid(), input, axis, definition)));
                }
                case BodyRevolution.SketchProfile source -> {
                    var ref = source.profile();
                    var sketch = profile(id, ref, sketches);
                    var placement = sketch.plane().placement();
                    var local = RevolutionGeometry.localAxis(axis, placement, definition.projectAxis());
                    for (var region : RevolutionGeometry.profiles(sketch, ref.profileId())) {
                        var solid = place(
                                Solid.revolveProfile(
                                        region.profile(), local, definition.startAngle(), definition.sweepAngle()),
                                placement);
                        bodies.add(revolutionBody(id, bodies.isEmpty() ? "body" : "body-" + region.id(), solid));
                    }
                }
            }
            if (definition.operation() == BodyRevolution.Operation.NEW_BODY) {
                for (var body : bodies) {
                    outputs.put(body.output(), body);
                    active.put(body.id(), body);
                }
                return;
            }
            var tools = bodies.stream().map(Evaluation.Body::solid).toList();
            modifyTargets(id, definition.targets(), input -> switch (definition.operation()) {
                case JOIN -> input.combine(tools, false);
                case CUT -> input.combine(tools, true);
                case INTERSECT -> input.intersect(tools);
                case NEW_BODY -> throw new IllegalStateException("Missing revolution boolean operation");
            });
        }

        private Evaluation.Body revolutionBody(String id, String output, Solid solid) {
            owned.add(solid);
            return new Evaluation.Body(id + "." + output, new Feature.BodyRef(id, output), solid);
        }

        private void rebuildJoin(String id, BodyJoin join) {
            var inputs = new ArrayList<Evaluation.Body>();
            for (var ref : join.bodies()) {
                var input = outputs.get(ref);
                if (input == null || active.get(input.id()) != input) {
                    throw new ModelException(id, "Join body is missing or superseded: " + ref);
                }
                inputs.add(input);
            }
            var solid = inputs.getFirst()
                    .solid()
                    .join(inputs.stream().skip(1).map(Evaluation.Body::solid).toList());
            owned.add(solid);
            var body = new Evaluation.Body(id + ".body", new Feature.BodyRef(id, "body"), solid);
            if (!join.keepOriginals()) inputs.forEach(input -> active.remove(input.id()));
            inheritComponent(inputs.getFirst(), body);
            outputs.put(body.output(), body);
            active.put(body.id(), body);
        }

        private void rebuildRib(String id, Rib rib) {
            var sketch = sketches.get(rib.profile().sketchId());
            if (sketch == null || !(sketch.profile() instanceof Feature.Constrained constrained)) {
                throw new ModelException(id, "Rib sketch is missing");
            }
            var open = SketchProfiles.openProfiles(constrained.geometry()).stream()
                    .filter(candidate -> candidate.id().equals(rib.profile().profileId()))
                    .findFirst()
                    .orElseThrow(() -> new ModelException(id, "Selected open rib profile no longer exists"));
            var plane = sketch.plane();
            modifyTargets(id, List.of(rib.target()), input -> {
                var frame = plane.frame();
                Function<Solid, Solid> build = solid -> solid.rib(
                        open.curves(),
                        open.start(),
                        open.end(),
                        plane.offsetZ() + rib.thicknessOffset(),
                        rib.thickness(),
                        rib.reversed(),
                        rib.depth());
                if (frame.equals(Transform.IDENTITY)) {
                    return build.apply(input);
                }
                try (var local = input.transformed(frame.inverse())) {
                    return place(build.apply(local), frame);
                }
            });
        }

        private void rebuildPattern(String id, BodyPattern pattern) {
            var source = outputs.get(pattern.source());
            if (source == null || active.get(source.id()) != source) {
                throw new ModelException(id, "Pattern source is missing or superseded");
            }
            var copies = new ArrayList<Evaluation.Body>();
            for (int j = 0; j < pattern.secondCount(); j++) {
                for (int i = 0; i < pattern.firstCount(); i++) {
                    if (i == 0 && j == 0) continue;
                    var solid = pattern.copy(source.solid(), i, j);
                    owned.add(solid);
                    var name = "copy-" + i + "-" + j;
                    copies.add(new Evaluation.Body(id + "." + name, new Feature.BodyRef(id, name), solid));
                }
            }
            int sourceNumber = new ArrayList<>(active.keySet()).indexOf(source.id()) + 1;
            for (var body : copies) {
                int index = 1 + copyCounts.merge(source.id(), 1, Integer::sum);
                patternCopies.put(body.id(), new Evaluation.PatternCopy(source.id(), sourceNumber, index));
                inheritComponent(source, body);
                outputs.put(body.output(), body);
                active.put(body.id(), body);
            }
        }

        private void rebuildEdgeFinish(Feature.EdgeFinish finish) {
            Evaluation.Body input = outputs.get(finish.body());
            if (input == null) {
                throw new ModelException(finish.id(), "missing body output " + finish.body());
            }
            if (active.get(input.id()) != input) {
                throw new ModelException(finish.id(), "body input has been superseded by a later feature");
            }
            Solid solid = input.solid()
                    .edgeFinish(
                            finish.kind() == Feature.EdgeFinish.Kind.FILLET,
                            finish.size(),
                            finish.edges().stream().mapToInt(Integer::intValue).toArray());
            owned.add(solid);
            var body = new Evaluation.Body(input.id(), new Feature.BodyRef(finish.id(), "body"), solid);
            outputs.put(body.output(), body);
            active.put(body.id(), body);
        }

        private void rebuildShell(Feature.Shell shell) {
            Evaluation.Body input = outputs.get(shell.body());
            if (input == null) throw new ModelException(shell.id(), "missing body output " + shell.body());
            if (active.get(input.id()) != input) {
                throw new ModelException(shell.id(), "body input has been superseded by a later feature");
            }
            Solid solid = input.solid().shell(shell.thickness(), shell.removedFace());
            owned.add(solid);
            var body = new Evaluation.Body(input.id(), new Feature.BodyRef(shell.id(), "body"), solid);
            outputs.put(body.output(), body);
            active.put(body.id(), body);
        }

        private void rebuildSplitBody(Feature.SplitBody split) {
            Evaluation.Body input = outputs.get(split.body());
            if (input == null) throw new ModelException(split.id(), "missing body output " + split.body());
            if (active.get(input.id()) != input) {
                throw new ModelException(split.id(), "body input has been superseded by a later feature");
            }
            var p = split.plane();
            var parts = input.solid().split(p.normalX(), p.normalY(), p.normalZ(), p.offset());
            owned.add(parts.negative());
            owned.add(parts.positive());
            active.remove(input.id());
            for (var side : List.of("negative", "positive")) {
                var body = new Evaluation.Body(
                        split.id() + "." + side,
                        new Feature.BodyRef(split.id(), side),
                        side.equals("negative") ? parts.negative() : parts.positive());
                inheritComponent(input, body);
                outputs.put(body.output(), body);
                active.put(body.id(), body);
            }
        }

        private void inheritComponent(Evaluation.Body source, Evaluation.Body result) {
            String component = bodyComponents.get(source.id());
            if (component != null) bodyComponents.put(result.id(), component);
        }

        private void modifyTargets(String id, List<Feature.BodyRef> targets, Function<Solid, Solid> operation) {
            var results = new ArrayList<Evaluation.Body>();
            for (var target : targets) {
                var input = outputs.get(target);
                if (input == null) throw new ModelException(id, "missing body output " + target);
                if (active.get(input.id()) != input) {
                    throw new ModelException(id, "body input has been superseded: " + target);
                }
                var solid = operation.apply(input.solid());
                if (!owned.contains(solid)) owned.add(solid);
                var output = new Feature.BodyRef(id, CutTargets.output(results.size()));
                results.add(new Evaluation.Body(input.id(), output, solid));
            }
            for (var result : results) {
                outputs.put(result.output(), result);
                active.put(result.id(), result);
            }
        }

        private void rebuildThroughCut(Feature feature) {
            var cut = CutTargets.firstThroughCut(feature);
            Feature.Sketch sketch = profile(cut.id(), cut.profile(), sketches);
            if (!(sketch.profile() instanceof Feature.Circle) && !(sketch.profile() instanceof Feature.Constrained)) {
                throw new ModelException(cut.id(), "through-all cut requires a circle profile");
            }
            modifyTargets(
                    cut.id(), CutTargets.throughTargets(feature).bodies(), input -> throughSolid(sketch, cut, input));
        }

        private Solid throughSolid(Feature.Sketch sketch, Feature.ThroughCut cut, Solid input) {
            // Evaluate through-all in sketch coordinates, then restore model
            // coordinates.
            var frame = sketch.plane().frame();
            Solid local = input;
            if (!frame.equals(Transform.IDENTITY)) {
                local = local.transformed(frame.inverse());
                owned.add(local);
            }
            Solid solid;
            if (sketch.profile() instanceof Feature.Circle circle) {
                solid = local.cutThroughCircle(circle.centerX(), circle.centerY(), circle.diameter());
            } else {
                solid = local;
                for (var region : dev.voxelbrew.engine.sketch.SketchProfiles.referencedRegions(
                        sketch, cut.profile().profileId())) {
                    solid = solid.cutThroughProfile(region.profile());
                    owned.add(solid);
                }
            }
            if (!frame.equals(Transform.IDENTITY)) {
                if (!owned.contains(solid)) owned.add(solid);
                solid = solid.transformed(frame);
            }
            return solid;
        }
    }

    private static final class Blocked extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Blocked(String message) {
            super(message);
        }
    }

    /** Checks each earlier body with the native boolean operation used to commit the extrusion. */
    public static List<Feature.BodyRef> extrusionTargets(Evaluation evaluation, String extrusionId, boolean subtract) {
        var bodies = evaluation.requireCompleteDocument();
        var tools = bodies.stream()
                .filter(body -> body.output().featureId().equals(extrusionId))
                .map(Evaluation.Body::solid)
                .toList();
        if (tools.isEmpty()) return List.of();
        var eligible = new ArrayList<Feature.BodyRef>();
        for (var body : bodies) {
            if (body.output().featureId().equals(extrusionId)) continue;
            try (var result = body.solid().combine(tools, subtract)) {
                if (result.volume() > 0) eligible.add(body.output());
            } catch (GeometryException incompatible) {
                log.debug("Extrusion cannot modify {}", body.output(), incompatible);
            }
        }
        return List.copyOf(eligible);
    }

    public static Evaluation evaluate(CadDocument document) {
        return evaluate(document, FeatureRegistry.defaultDirectory());
    }

    /** The registry lives only on the evaluating thread; results contain engine-owned solids. */
    public static Evaluation evaluate(CadDocument document, Path pluginDirectory) {
        return evaluate(document, pluginDirectory, false);
    }

    public static Evaluation evaluate(CadDocument document, Path pluginDirectory, boolean traceSweeps) {
        if (document.features().stream()
                .noneMatch(f -> f instanceof Feature.Custom
                        && !BodyExtrusion.matches(f)
                        && !BodySweep.matches(f)
                        && !BodyRevolution.matches(f)
                        && !BodyLoft.matches(f)
                        && !BodyEmboss.matches(f)
                        && !BodyPattern.matches(f)
                        && !BodyJoin.matches(f)
                        && !Rib.matches(f)
                        && !CutTargets.through(f))) {
            return replay(
                    document,
                    custom -> {
                        throw new AssertionError("No custom features");
                    },
                    traceSweeps);
        }
        Evaluation result = null;
        try (var registry = new FeatureRegistry(pluginDirectory)) {
            result = replay(document, registry::evaluate, traceSweeps);
            return result;
        } catch (IOException failure) {
            log.warn("Cannot load feature plugins from {}", pluginDirectory, failure);
            if (result != null) result.close();
            return replay(
                    document,
                    custom -> {
                        throw new ModelException(
                                custom.id(), "Cannot load feature plugins: " + failure.getMessage(), failure);
                    },
                    traceSweeps);
        }
    }

    private static Evaluation replay(
            CadDocument document, Function<Feature.Custom, Solid> customEvaluator, boolean traceSweeps) {
        long started = System.nanoTime();
        log.debug(
                "Rebuilding document {}: {} features, cursor {}",
                document.id(),
                document.features().size(),
                document.cursor());
        var diagnostics = new ArrayList<Evaluation.Diagnostic>();
        var geometry = new ReplayGeometry(traceSweeps);
        Map<String, Evaluation.State> states = new LinkedHashMap<>();
        var resolved = new ArrayList<>(document.features());
        Map<String, javax.measure.Quantity<?>> parameterValues;
        try {
            parameterValues = document.parameters().values();
            for (var binding : document.parameters().bindings()) {
                if (document.features().stream()
                        .noneMatch(f -> f.id().equals(binding.target().featureId()))) {
                    throw new IllegalArgumentException("Binding refers to missing feature " + binding.target());
                }
            }
        } catch (IllegalArgumentException failure) {
            log.debug("Parameter evaluation failed for document {}", document.id(), failure);
            return new Evaluation(
                    document,
                    List.of(new Evaluation.Diagnostic("parameters", FAILED, failure.getMessage())),
                    List.of(),
                    List.of());
        }
        try {
            for (int index = 0; index < document.features().size(); index++) {
                Feature feature = document.features().get(index);
                if (index >= document.cursor()) {
                    diagnostics.add(new Evaluation.Diagnostic(feature.id(), ROLLED_BACK, "after timeline cursor"));
                    continue;
                }
                try {
                    for (var reference : GeometryInputs.of(feature)) {
                        String input = reference.featureId();
                        if (!states.containsKey(input)) {
                            throw new ModelException(feature.id(), "missing or non-earlier input '" + input + "'");
                        }
                        if (states.get(input) != OK) {
                            throw new Blocked("input '" + input + "' did not rebuild");
                        }
                    }
                    feature = geometry.resolve(feature, document, parameterValues);
                    resolved.set(index, feature);
                    FeatureValidation.validate(feature);
                    geometry.rebuild(feature, customEvaluator);
                    states.put(feature.id(), OK);
                    diagnostics.add(new Evaluation.Diagnostic(feature.id(), OK, "rebuilt"));
                } catch (Blocked failure) {
                    log.debug("Feature {} blocked: {}", feature.id(), failure.getMessage());
                    states.put(feature.id(), BLOCKED);
                    diagnostics.add(new Evaluation.Diagnostic(feature.id(), BLOCKED, failure.getMessage()));
                } catch (RuntimeException failure) {
                    log.debug("Feature {} failed in document {}", feature.id(), document.id(), failure);
                    states.put(feature.id(), FAILED);
                    String key =
                            failure instanceof GeometryException geometryFailure ? geometryFailure.getMessageKey() : "";
                    diagnostics.add(new Evaluation.Diagnostic(feature.id(), FAILED, failure.getMessage(), key));
                }
            }
            if (log.isDebugEnabled()) {
                log.debug(
                        "Rebuilt document {} in {} ms: {} active bodies, {} failed features",
                        document.id(),
                        (System.nanoTime() - started) / 1_000_000,
                        geometry.active.size(),
                        diagnostics.stream().filter(d -> d.state() == FAILED).count());
            }
            var result = new Evaluation(
                    document, diagnostics, new ArrayList<>(geometry.active.values()), geometry.owned, resolved);
            result.construction(geometry.construction);
            result.projections(geometry.projections);
            result.indexBodyOutputs(geometry.outputs);
            result.patternCopies(geometry.patternCopies);
            result.sweepTraces(geometry.sweepTraces);
            result.bodyComponents(geometry.bodyComponents);
            return result;
        } catch (Throwable failure) {
            geometry.owned.forEach(Solid::close);
            throw failure;
        }
    }

    private static Feature.Sketch profile(String owner, Feature.ProfileRef ref, Map<String, Feature.Sketch> sketches) {
        Feature.Sketch sketch = sketches.get(ref.sketchId());
        if (sketch != null && sketch.profile() instanceof Feature.Constrained) {
            dev.voxelbrew.engine.sketch.SketchProfiles.referencedRegions(sketch, ref.profileId());
            return sketch;
        }
        if (sketch == null || !sketch.profileId().equals(ref.profileId())) {
            throw new ModelException(owner, "missing sketch/profile '" + ref.sketchId() + "/" + ref.profileId() + "'");
        }
        return sketch;
    }

    private static Solid place(Solid local, Transform frame) {
        if (frame.equals(Transform.IDENTITY)) return local;
        try (local) {
            return local.transformed(frame);
        }
    }

    private Evaluator() {}
}
