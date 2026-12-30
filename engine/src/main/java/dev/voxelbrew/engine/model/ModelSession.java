package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.BodyStyle;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.ModelException;
import dev.voxelbrew.api.model.TimelineGroup;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Both frontends submit these transactions. Undo/redo snapshots exclude the timeline cursor. */
@lombok.extern.slf4j.Slf4j
public final class ModelSession {
    private final String id;
    private final dev.voxelbrew.api.model.UuidGenerator uuidGenerator;
    private final Deque<State> undo = new ArrayDeque<>();
    private final Deque<State> redo = new ArrayDeque<>();
    private List<Feature> features;
    private List<TimelineGroup> groups;
    private dev.voxelbrew.api.model.printing.PrintSetup printSetup;
    private dev.voxelbrew.api.model.parameters.ParameterSet parameters;
    private java.util.Map<String, BodyStyle> bodyStyles;
    private java.util.Map<String, String> bodyNames;
    private java.util.Map<String, String> featureNames;
    private int cursor;
    private long revision;
    // Snapshots are immutable. Revalidating every G-code line on each UI query stalls JavaFX.
    private CadDocument cachedDocument;

    private java.util.Map<String, List<String>> gcode;

    private java.util.Map<String, dev.voxelbrew.api.model.printing.PrintArtifact> printArtifacts;

    private record State(
            List<Feature> features,
            dev.voxelbrew.api.model.printing.PrintSetup printSetup,
            dev.voxelbrew.api.model.parameters.ParameterSet parameters,
            java.util.Map<String, BodyStyle> bodyStyles,
            java.util.Map<String, String> bodyNames,
            java.util.Map<String, String> featureNames,
            List<TimelineGroup> groups) {}

    public record Snapshot(CadDocument document, long revision, boolean canUndo, boolean canRedo) {}

    private static Feature.Sketch editSketchDimension(Feature.Sketch s, String field, double value) {
        Feature.Profile profile = s.profile();
        Feature.Plane plane = s.plane();
        if (profile instanceof Feature.Rectangle r) {
            profile = switch (field) {
                case "x" -> new Feature.Rectangle(value, r.y(), r.width(), r.height());
                case "y" -> new Feature.Rectangle(r.x(), value, r.width(), r.height());
                case "width" -> new Feature.Rectangle(r.x(), r.y(), value, r.height());
                case "height" -> new Feature.Rectangle(r.x(), r.y(), r.width(), value);
                default -> throw new ModelException(s.id(), "unknown rectangle dimension '" + field + "'");
            };
        } else if (profile instanceof Feature.Circle c) {
            profile = switch (field) {
                case "centerX" -> new Feature.Circle(value, c.centerY(), c.diameter());
                case "centerY" -> new Feature.Circle(c.centerX(), value, c.diameter());
                case "diameter" -> new Feature.Circle(c.centerX(), c.centerY(), value);
                default -> throw new ModelException(s.id(), "unknown circle dimension '" + field + "'");
            };
        } else if (profile instanceof Feature.Constrained c) {
            String constraintId = field.startsWith("constraint:") ? field.substring(11) : field;
            profile = new Feature.Constrained(
                    dev.voxelbrew.engine.sketch.Sketches.editDimension(c.geometry(), constraintId, value));
        } else {
            throw new ModelException(s.id(), "unsupported profile");
        }
        return new Feature.Sketch(s.id(), s.profileId(), plane, profile);
    }

    private static Feature withDimension(Feature feature, String field, double value) {
        if (feature instanceof ConstructionFeature c && field.equals("value")) {
            return new ConstructionFeature(c.id(), c.tool(), c.inputs(), value, c.alternate());
        } else if (BodyExtrusion.matches(feature)
                || BodyRevolution.matches(feature)
                || Rib.matches(feature)
                || BodyEmboss.matches(feature)) {
            return dev.voxelbrew.engine.parameters.FeatureDimensions.apply(feature, java.util.Map.of(field, value));
        } else if (feature instanceof Feature.EdgeFinish f && field.equals("size")) {
            return new Feature.EdgeFinish(f.id(), f.body(), f.kind(), value, f.edges());
        } else if (feature instanceof Feature.Shell s && field.equals("thickness")) {
            return new Feature.Shell(s.id(), s.body(), value, s.removedFace());
        } else if (feature instanceof Feature.SplitBody s && field.equals("offset")) {
            var p = s.plane();
            return new Feature.SplitBody(
                    s.id(), s.body(), new Feature.SplitPlane(p.normalX(), p.normalY(), p.normalZ(), value));
        } else if (feature instanceof Feature.Sketch s) {
            return editSketchDimension(s, field, value);
        } else {
            throw new ModelException(feature.id(), "unknown dimension '" + field + "'");
        }
    }

    private static List<Feature.BodyRef> modifiedBodies(Feature feature) {
        if (BodySweep.matches(feature)) return BodySweep.from(feature).targets();
        if (BodyRevolution.matches(feature)) {
            return BodyRevolution.from(feature).targets();
        }
        if (BodyEmboss.matches(feature)) return List.of(BodyEmboss.from(feature).target());
        if (BodyLoft.matches(feature)) return BodyLoft.from(feature).targets();
        if (BodyExtrusion.modifiesBody(feature)) {
            return BodyExtrusion.from(feature).targets();
        }
        if (Rib.matches(feature)) return List.of(Rib.from(feature).target());
        if (CutTargets.through(feature)) {
            return CutTargets.throughTargets(feature).bodies();
        }
        if (feature instanceof Feature.EdgeFinish finish) return List.of(finish.body());
        if (feature instanceof Feature.Shell shell) return List.of(shell.body());
        return List.of();
    }

    private static Feature followBody(Feature feature, Feature.BodyRef previous, Feature.BodyRef replacement) {
        if (Rib.matches(feature)) {
            return followRibBody(feature, previous, replacement);
        }
        if (BodySweep.matches(feature)) {
            return followSweepBodies(feature, previous, replacement);
        }
        if (BodyLoft.matches(feature)) {
            var loft = BodyLoft.from(feature);
            var targets = new ArrayList<>(loft.targets());
            if (java.util.Collections.replaceAll(targets, previous, replacement)) {
                return new BodyLoft(loft.sections(), loft.operation(), targets, loft.mergeEdges())
                        .feature(feature.id());
            }
        }
        if (CutTargets.through(feature)) {
            var inputs = new ArrayList<>(modifiedBodies(feature));
            if (java.util.Collections.replaceAll(inputs, previous, replacement)) {
                return new CutTargets(inputs)
                        .throughFeature(
                                feature.id(),
                                CutTargets.firstThroughCut(feature).profile());
            }
        }
        if (feature instanceof Feature.SplitBody split && previous.equals(split.body())) {
            return new Feature.SplitBody(split.id(), replacement, split.plane());
        }
        if (BodyExtrusion.modifiesBody(feature)) {
            var extrusion = BodyExtrusion.from(feature);
            var inputs = new ArrayList<>(extrusion.targets());
            if (java.util.Collections.replaceAll(inputs, previous, replacement)) {
                return new BodyExtrusion(
                                extrusion.extrusion(),
                                extrusion.operation(),
                                inputs.getFirst(),
                                inputs.subList(1, inputs.size()),
                                extrusion.start(),
                                extrusion.end())
                        .feature();
            }
        }
        if (BodyPattern.matches(feature)) {
            var pattern = BodyPattern.from(feature);
            if (previous.equals(pattern.source())) {
                return new BodyPattern(
                                pattern.kind(),
                                replacement,
                                pattern.axis(),
                                pattern.firstCount(),
                                pattern.secondCount(),
                                pattern.firstStep(),
                                pattern.secondStep())
                        .feature(feature.id());
            }
        }
        if (BodyJoin.matches(feature)) {
            var join = BodyJoin.from(feature);
            var inputs = new ArrayList<>(join.bodies());
            if (java.util.Collections.replaceAll(inputs, previous, replacement)) {
                return new BodyJoin(inputs, join.keepOriginals()).feature(feature.id());
            }
        }
        return followRevolutionBody(feature, previous, replacement);
    }

    private static Feature followRevolutionBody(
            Feature feature, Feature.BodyRef previous, Feature.BodyRef replacement) {
        // Edge and face indices belong to their original solid and need explicit reselection.
        if (!BodyRevolution.matches(feature)) return feature;
        var revolution = BodyRevolution.from(feature);
        var targets = new ArrayList<>(revolution.targets());
        if (!java.util.Collections.replaceAll(targets, previous, replacement)) return feature;
        return new BodyRevolution(
                        revolution.source(),
                        revolution.axis(),
                        revolution.projectAxis(),
                        revolution.extent(),
                        revolution.angle(),
                        revolution.oppositeAngle(),
                        revolution.operation(),
                        targets)
                .feature(feature.id());
    }

    private static Feature followRibBody(Feature feature, Feature.BodyRef previous, Feature.BodyRef replacement) {
        var rib = Rib.from(feature);
        if (!previous.equals(rib.target())) return feature;
        return new Rib(
                        rib.profile(),
                        replacement,
                        rib.thickness(),
                        rib.thicknessDirection(),
                        rib.reversed(),
                        rib.depth())
                .feature(feature.id());
    }

    private static Feature followSweepBodies(Feature feature, Feature.BodyRef previous, Feature.BodyRef replacement) {
        var sweep = BodySweep.from(feature);
        var inputs = new ArrayList<>(sweep.targets());
        if (!java.util.Collections.replaceAll(inputs, previous, replacement)) return feature;
        return new BodySweep(sweep.section(), sweep.path(), sweep.guide(), sweep.settings(), sweep.operation(), inputs)
                .feature(feature.id());
    }

    private static Map<String, Integer> positions(List<Feature> features) {
        var result = new HashMap<String, Integer>();
        for (int i = 0; i < features.size(); i++) {
            result.put(features.get(i).id(), i);
        }
        return result;
    }

    private static boolean containsAffected(
            TimelineGroup group, List<Feature> features, Map<String, Integer> positions, Set<String> affected) {
        int first = positions.get(group.firstFeatureId());
        int last = positions.get(group.lastFeatureId());
        return features.subList(first, last + 1).stream().anyMatch(feature -> affected.contains(feature.id()));
    }

    private static Set<String> changedFeatures(State before, State after) {
        var affected = new HashSet<String>();
        var afterPositions = positions(after.features());
        var beforePositions = positions(before.features());
        for (var feature : before.features()) {
            String id = feature.id();
            Integer index = afterPositions.get(id);
            if (index == null
                    || !feature.equals(after.features().get(index))
                    || !java.util.Objects.equals(
                            before.featureNames().get(id), after.featureNames().get(id))) {
                affected.add(id);
            }
        }
        for (var feature : after.features()) {
            if (!beforePositions.containsKey(feature.id())) affected.add(feature.id());
        }
        if (!before.parameters().equals(after.parameters())) {
            before.parameters()
                    .bindings()
                    .forEach(binding -> affected.add(binding.target().featureId()));
            after.parameters()
                    .bindings()
                    .forEach(binding -> affected.add(binding.target().featureId()));
        }
        return affected;
    }

    public ModelSession(CadDocument document) {
        id = document.id();
        uuidGenerator = document.uuidGenerator();
        features = document.features();
        printSetup = dev.voxelbrew.engine.printing.NozzleTemperatureFormula.refresh(
                document.printSetup(), document.parameters());
        parameters = document.parameters().withPrintSetup(printSetup);
        bodyStyles = document.bodyStyles();
        bodyNames = document.bodyNames();
        featureNames = document.featureNames();
        cursor = document.cursor();
        groups = revealCursor(document.timelineGroups());
        gcode = document.gcode();
        printArtifacts = document.printArtifacts();
    }

    public synchronized CadDocument document() {
        if (cachedDocument != null) return cachedDocument;
        cachedDocument = new CadDocument(
                id,
                features,
                cursor,
                printSetup,
                parameters,
                bodyStyles,
                bodyNames,
                featureNames,
                gcode,
                printArtifacts,
                groups);
        return cachedDocument;
    }

    public synchronized void setGcode(java.util.Map<String, List<String>> jobs) {
        gcode = document().withGcode(jobs).gcode();
        printArtifacts = java.util.Map.of();
        cachedDocument = null;
    }

    public synchronized void setPrintArtifacts(
            java.util.Map<String, dev.voxelbrew.api.model.printing.PrintArtifact> artifacts) {
        printArtifacts = java.util.Map.copyOf(artifacts);
        cachedDocument = null;
    }

    public synchronized void invalidateGcode() {
        gcode = java.util.Map.of();
        printArtifacts = java.util.Map.of();
        cachedDocument = null;
    }

    private void advanceRevision() {
        cachedDocument = null;
        revision++;
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(document(), revision, !undo.isEmpty(), !redo.isEmpty());
    }

    public synchronized boolean canUndo() {
        return !undo.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redo.isEmpty();
    }

    public synchronized void add(Feature feature) {
        add(feature, parameters);
    }

    public synchronized void add(Feature feature, dev.voxelbrew.api.model.parameters.ParameterSet expressions) {
        FeatureValidation.validate(feature);
        var next = new ArrayList<>(features);
        next.add(cursor, feature);
        if (cursor < features.size()) {
            var inputs = modifiedBodies(feature);
            for (int i = 0; i < inputs.size(); i++) {
                var input = inputs.get(i);
                var output = new Feature.BodyRef(feature.id(), CutTargets.output(i));
                next.subList(cursor + 1, next.size()).replaceAll(later -> followBody(later, input, output));
            }
        }
        expressions.validate();
        commit(next, printSetup, expressions);
        cursor++;
    }

    public synchronized void replace(Feature feature) {
        replace(feature, parameters);
    }

    public synchronized void replace(Feature feature, dev.voxelbrew.api.model.parameters.ParameterSet expressions) {
        FeatureValidation.validate(feature);
        var next = new ArrayList<>(features);
        next.set(index(feature.id()), feature);
        expressions.validate();
        commit(next, printSetup, expressions);
    }

    /** Deletes a range in one undoable transaction, preserving repairable surviving references. */
    public synchronized void deleteFeatures(int from, int to) {
        java.util.Objects.checkFromToIndex(from, to, features.size());
        if (from == to) return;
        int nextCursor = cursor - Math.max(0, Math.min(cursor, to) - from);
        var removed = features.subList(from, to).stream().map(Feature::id).collect(java.util.stream.Collectors.toSet());
        var next = new ArrayList<>(features);
        next.subList(from, to).clear();
        var expressions = new dev.voxelbrew.api.model.parameters.ParameterSet(
                parameters.parameters(),
                parameters.configurations(),
                parameters.active(),
                parameters.bindings().stream()
                        .filter(b -> !removed.contains(b.target().featureId()))
                        .toList(),
                uuidGenerator,
                parameters.builtins());
        var remainingGroups = new ArrayList<TimelineGroup>();
        for (var group : groups) {
            var members = features.subList(index(group.firstFeatureId()), index(group.lastFeatureId()) + 1).stream()
                    .filter(feature -> !removed.contains(feature.id()))
                    .toList();
            if (!members.isEmpty()) {
                remainingGroups.add(group.withRange(
                        members.getFirst().id(), members.getLast().id()));
            }
        }
        commit(next, printSetup, expressions, bodyStyles, bodyNames, remainingGroups);
        cursor = nextCursor;
    }

    public synchronized void setParameters(dev.voxelbrew.api.model.parameters.ParameterSet next) {
        dev.voxelbrew.engine.parameters.FeatureDimensions.validateBindings(features, next);
        commit(features, printSetup, next);
    }

    public synchronized void bindExpression(String featureId, String field, String expression) {
        setParameters(dev.voxelbrew.engine.parameters.FeatureDimensions.bind(
                document(), new dev.voxelbrew.api.model.parameters.ParameterSet.Target(featureId, field), expression));
    }

    public synchronized void selectConfiguration(String nameOrId) {
        setParameters(parameters.select(nameOrId));
    }

    public synchronized void editDimension(String featureId, String field, double value) {
        editDimension(featureId, field, value, dev.voxelbrew.engine.feature.FeatureRegistry.defaultDirectory());
    }

    /** Converts a JSR 385 quantity before the existing validated numeric edit transaction. */
    public synchronized void editDimension(String featureId, String field, javax.measure.Quantity<?> value) {
        var feature = features.get(index(featureId));
        String target = feature instanceof Feature.Sketch s
                        && s.profile() instanceof Feature.Constrained
                        && !field.equals("offsetZ")
                        && !field.startsWith("constraint:")
                ? "constraint:" + field
                : field;
        var dimension = dev.voxelbrew.engine.parameters.FeatureDimensions.dimension(feature, target);
        editDimension(
                featureId, field, dev.voxelbrew.api.model.units.Measurements.value(value, dimension.measurementUnit()));
    }

    public synchronized void editDimension(
            String featureId, String field, double value, java.nio.file.Path pluginDirectory) {
        Feature feature = features.get(index(featureId));
        if (feature instanceof Feature.Custom custom
                && !BodyExtrusion.matches(feature)
                && !BodySweep.matches(feature)
                && !BodyRevolution.matches(feature)
                && !BodyEmboss.matches(feature)
                && !BodyPattern.matches(feature)
                && !Rib.matches(feature)
                && !BodyJoin.matches(feature)) {
            try (var registry = new dev.voxelbrew.engine.feature.FeatureRegistry(pluginDirectory)) {
                replace(registry.edit(custom, java.util.Map.of(field, value)));
            } catch (java.io.IOException failure) {
                throw new ModelException(featureId, "Cannot load feature plugins: " + failure.getMessage(), failure);
            }
            return;
        }
        if (feature instanceof Feature.Sketch selected && field.equals("offsetZ")) {
            editSharedPlaneOffset(selected, value);
            return;
        }
        Feature replacement = withDimension(feature, field, value);
        var unbound = parameters.bind(new dev.voxelbrew.api.model.parameters.ParameterSet.Target(featureId, field), "");
        if (feature instanceof Feature.Sketch s
                && s.profile() instanceof Feature.Constrained
                && !field.startsWith("constraint:")) {
            unbound = unbound.bind(
                    new dev.voxelbrew.api.model.parameters.ParameterSet.Target(featureId, "constraint:" + field), "");
        }
        replace(replacement, unbound);
    }

    private void editSharedPlaneOffset(Feature.Sketch selected, double value) {
        var next = new ArrayList<>(features);
        for (int i = 0; i < next.size(); i++) {
            if (next.get(i) instanceof Feature.Sketch sketch
                    && sketch.plane().id().equals(selected.plane().id())) {
                var changed = new Feature.Sketch(
                        sketch.id(), sketch.profileId(), sketch.plane().withOffset(value), sketch.profile());
                FeatureValidation.validate(changed);
                next.set(i, changed);
            }
        }
        var unbound = parameters;
        for (var candidate : next) {
            if (candidate instanceof Feature.Sketch s
                    && s.plane().id().equals(selected.plane().id())) {
                unbound =
                        unbound.bind(new dev.voxelbrew.api.model.parameters.ParameterSet.Target(s.id(), "offsetZ"), "");
            }
        }
        commit(next, printSetup, unbound);
    }

    public synchronized void createTimelineGroup(
            String name, TimelineGroup.Color color, String firstFeatureId, String lastFeatureId) {
        var next = new ArrayList<>(groups);
        next.add(new TimelineGroup(UUID.randomUUID().toString(), name, color, firstFeatureId, lastFeatureId, false));
        commitGroups(next);
    }

    public synchronized void updateTimelineGroup(TimelineGroup replacement) {
        var next = new ArrayList<>(groups);
        var previous = timelineGroup(replacement.id());
        next.set(next.indexOf(previous), replacement.withRolled(previous.rolled()));
        commitGroups(next);
    }

    public synchronized void ungroupTimeline(String groupId) {
        var next = new ArrayList<>(groups);
        next.remove(timelineGroup(groupId));
        commitGroups(next);
    }

    public synchronized void setTimelineGroupRolled(String groupId, boolean rolled) {
        var group = timelineGroup(groupId);
        if (group.rolled() == rolled) return;
        if (rolled && cursorInside(group, positions(features))) {
            cursor = index(group.lastFeatureId()) + 1;
            invalidateGcode();
        }
        groups = groups.stream()
                .map(candidate -> candidate.equals(group) ? group.withRolled(rolled) : candidate)
                .toList();
        advanceRevision();
    }

    private TimelineGroup timelineGroup(String groupId) {
        return groups.stream()
                .filter(group -> group.id().equals(groupId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown timeline group: " + groupId));
    }

    private void commitGroups(List<TimelineGroup> next) {
        var validated = document().withTimelineGroups(next).timelineGroups();
        if (validated.equals(groups)) return;
        saveUndo();
        groups = revealCursor(validated);
        advanceRevision();
    }

    private List<TimelineGroup> revealCursor(List<TimelineGroup> candidates) {
        if (candidates.stream().noneMatch(TimelineGroup::rolled)) return List.copyOf(candidates);
        var positions = positions(features);
        return candidates.stream()
                .map(group -> group.rolled() && cursorInside(group, positions) ? group.withRolled(false) : group)
                .toList();
    }

    private boolean cursorInside(TimelineGroup group, Map<String, Integer> positions) {
        return cursor > positions.get(group.firstFeatureId()) && cursor <= positions.get(group.lastFeatureId());
    }

    public synchronized void setCursor(int newCursor) {
        if (newCursor < 0 || newCursor > features.size()) {
            throw new IllegalArgumentException("cursor must be between 0 and " + features.size());
        }
        cursor = newCursor;
        groups = revealCursor(groups);
        invalidateGcode();
        advanceRevision();
        log.debug("Document {} moved to cursor {} at revision {}", id, cursor, revision);
    }

    public synchronized boolean undo() {
        if (undo.isEmpty()) {
            return false;
        }
        redo.push(state());
        restore(undo.pop());
        return true;
    }

    public synchronized boolean redo() {
        if (redo.isEmpty()) {
            return false;
        }
        undo.push(state());
        restore(redo.pop());
        return true;
    }

    private State state() {
        return new State(features, printSetup, parameters, bodyStyles, bodyNames, featureNames, groups);
    }

    private void saveUndo() {
        undo.push(state());
        redo.clear();
    }

    private void restore(State target) {
        int nextCursor = restoredCursor(target.features());
        var current = state();
        if (nextCursor != cursor
                || !features.equals(target.features())
                || !printSetup.equals(target.printSetup())
                || !parameters.equals(target.parameters())
                || !bodyStyles.equals(target.bodyStyles())
                || !bodyNames.equals(target.bodyNames())) {
            invalidateGcode();
        }
        var affected = changedFeatures(current, target);
        var beforePositions = positions(features);
        var afterPositions = positions(target.features());
        var beforeGroups = new HashMap<String, TimelineGroup>();
        groups.forEach(group -> beforeGroups.put(group.id(), group));
        var restored = target.groups().stream()
                .map(group -> {
                    var before = beforeGroups.get(group.id());
                    boolean rolled = before == null ? group.rolled() : before.rolled();
                    if (rolled
                            && (containsAffected(group, target.features(), afterPositions, affected)
                                    || (before != null
                                            && containsAffected(
                                                    before, current.features(), beforePositions, affected)))) {
                        rolled = false;
                    }
                    return group.withRolled(rolled);
                })
                .toList();
        cursor = nextCursor;
        features = target.features();
        printSetup = target.printSetup();
        parameters = target.parameters();
        bodyStyles = target.bodyStyles();
        bodyNames = target.bodyNames();
        featureNames = target.featureNames();
        groups = revealCursor(restored);
        advanceRevision();
    }

    private int restoredCursor(List<Feature> restored) {
        if (cursor == features.size()) return restored.size();
        String firstRolledBack = features.get(cursor).id();
        for (int i = 0; i < restored.size(); i++) {
            if (restored.get(i).id().equals(firstRolledBack)) return i;
        }
        return Math.min(cursor, restored.size());
    }

    public Evaluation evaluate() {
        return Evaluator.evaluate(document());
    }

    public Evaluation evaluate(java.nio.file.Path pluginDirectory) {
        return Evaluator.evaluate(document(), pluginDirectory);
    }

    private int index(String featureId) {
        for (int i = 0; i < features.size(); i++) {
            if (features.get(i).id().equals(featureId)) {
                return i;
            }
        }
        throw new ModelException(featureId, "feature does not exist");
    }

    /** Capture pending UI settings without re-importing the already validated print jobs. */
    public synchronized void setPrintWorkspace(Map<String, String> settings) {
        var retained = gcode;
        var retainedArtifacts = printArtifacts;
        commit(features, printSetup.withWorkspaceSettings(settings));
        gcode = retained;
        printArtifacts = retainedArtifacts;
    }

    public synchronized void setPrintSetup(dev.voxelbrew.api.model.printing.PrintSetup setup) {
        var retained = gcode;
        var retainedArtifacts = printArtifacts;
        boolean selectionOnly =
                printSetup.plates().stream().anyMatch(plate -> plate.id().equals(setup.activePlateId()))
                        && printSetup.selectPlate(setup.activePlateId()).equals(setup);
        commit(features, setup);
        if (selectionOnly) {
            gcode = retained;
            printArtifacts = retainedArtifacts;
        }
    }

    private void commit(List<Feature> next, dev.voxelbrew.api.model.printing.PrintSetup setup) {
        commit(next, setup, parameters);
    }

    private void commit(
            List<Feature> next,
            dev.voxelbrew.api.model.printing.PrintSetup setup,
            dev.voxelbrew.api.model.parameters.ParameterSet expressions) {
        commit(next, setup, expressions, bodyStyles);
    }

    /** Null removes the override and restores the default or inherited split-body assignment. */
    public synchronized void setBodyStyle(String bodyId, BodyStyle style) {
        BodyStyle.requireBodyId(bodyId);
        var next = new java.util.HashMap<>(bodyStyles);
        if (style == null) next.remove(bodyId);
        else {
            next.put(bodyId, style);
        }
        commit(features, printSetup, parameters, next);
        log.debug("Updated material and color for body {} in document {}", bodyId, id);
    }

    private void commit(
            List<Feature> next,
            dev.voxelbrew.api.model.printing.PrintSetup setup,
            dev.voxelbrew.api.model.parameters.ParameterSet expressions,
            java.util.Map<String, BodyStyle> styles) {
        commit(next, setup, expressions, styles, bodyNames);
    }

    /** Null restores the generated label; assignments are one undoable document transaction. */
    public synchronized void renameBody(String bodyId, String name) {
        BodyStyle.requireBodyId(bodyId);
        if (name != null) {
            CadDocument.requireBodyName(name);
            name = name.strip();
        }
        var next = new java.util.HashMap<>(bodyNames);
        if (name == null) next.remove(bodyId);
        else {
            next.put(bodyId, name);
        }
        commit(features, printSetup, parameters, bodyStyles, next);
        log.debug("Updated display name for body {} in document {}", bodyId, id);
    }

    public synchronized void renameFeature(String featureId, String name) {
        if (features.stream().noneMatch(feature -> feature.id().equals(featureId))) {
            throw new IllegalArgumentException("Unknown feature: " + featureId);
        }
        if (name != null) {
            CadDocument.requireBodyName(name);
            name = name.strip();
        }
        var next = new java.util.HashMap<>(featureNames);
        if (name == null) next.remove(featureId);
        else {
            next.put(featureId, name);
        }
        if (next.equals(featureNames)) return;
        saveUndo();
        featureNames = java.util.Map.copyOf(next);
        advanceRevision();
    }

    private void commit(
            List<Feature> next,
            dev.voxelbrew.api.model.printing.PrintSetup setup,
            dev.voxelbrew.api.model.parameters.ParameterSet expressions,
            java.util.Map<String, BodyStyle> styles,
            java.util.Map<String, String> names) {
        commit(next, setup, expressions, styles, names, groups);
    }

    private void commit(
            List<Feature> next,
            dev.voxelbrew.api.model.printing.PrintSetup setup,
            dev.voxelbrew.api.model.parameters.ParameterSet expressions,
            Map<String, BodyStyle> styles,
            Map<String, String> names,
            List<TimelineGroup> nextGroups) {
        setup = dev.voxelbrew.engine.printing.NozzleTemperatureFormula.refresh(setup, expressions);
        var document = new CadDocument(
                id,
                next,
                Math.min(cursor, next.size()),
                setup,
                expressions,
                styles,
                names,
                featureNames,
                Map.of(),
                Map.of(),
                nextGroups);
        List<Feature> validated = document.features();
        if (validated.equals(features)
                && setup.equals(printSetup)
                && expressions.equals(parameters)
                && styles.equals(bodyStyles)
                && names.equals(bodyNames)) {
            return;
        }
        saveUndo();
        features = validated;
        groups = document.timelineGroups();
        invalidateGcode();
        printSetup = setup;
        parameters = document.parameters().withUuidGenerator(uuidGenerator);
        bodyStyles = java.util.Map.copyOf(styles);
        bodyNames = java.util.Map.copyOf(names);
        advanceRevision();
        log.debug("Committed document {} revision {} with {} features", id, revision, features.size());
    }
}
