package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Shared construction and editing operations; frontends never implement constraint equations. */
public final class Sketches {
    public static boolean projected(String id) {
        return FaceProjection.reference(id) || BodyProjection.reference(id) || SketchProjection.reference(id);
    }

    public static Entity entity(String id, Kind kind, boolean construction, double... values) {
        return new Entity(id, kind, java.util.Arrays.stream(values).boxed().toList(), construction);
    }

    public static SketchGeometry rectangle(
            String prefix, double x, double y, double width, double height, boolean dimensioned) {
        if (width < 1e-6 || height < 1e-6) {
            throw new IllegalArgumentException("Rectangle width and height must be positive");
        }
        var edges = List.of(
                entity(prefix + "-bottom", Kind.LINE, false, x, y, x + width, y),
                entity(prefix + "-right", Kind.LINE, false, x + width, y, x + width, y + height),
                entity(prefix + "-top", Kind.LINE, false, x + width, y + height, x, y + height),
                entity(prefix + "-left", Kind.LINE, false, x, y + height, x, y));
        var g = new SketchGeometry(
                edges, List.of(), edges.stream().map(Entity::id).toList());
        for (int i = 0; i < 4; i++) {
            g = g.add(SketchConstraints.create(
                    g,
                    prefix + "-join-" + i,
                    Type.COINCIDENT,
                    List.of(edges.get(i).ref(Part.END), edges.get((i + 1) % 4).ref(Part.START)),
                    0));
            g = g.add(SketchConstraints.create(
                    g,
                    prefix + "-axis-" + i,
                    i % 2 == 0 ? Type.HORIZONTAL : Type.VERTICAL,
                    List.of(edges.get(i).ref()),
                    0));
        }
        if (dimensioned) {
            g = g.add(SketchConstraints.create(
                    g, "width", Type.LENGTH, List.of(edges.get(0).ref()), width));
            g = g.add(SketchConstraints.create(
                    g, "height", Type.LENGTH, List.of(edges.get(1).ref()), height));
            g = g.add(SketchConstraints.create(
                    g, "anchor", Type.FIX, List.of(edges.get(0).ref(Part.START)), 0));
        }
        return g;
    }

    public static SketchGeometry fromProfile(Feature.Profile profile) {
        if (profile instanceof Feature.Rectangle r) {
            return rectangle("rectangle", r.x(), r.y(), r.width(), r.height(), true);
        }
        if (profile instanceof Feature.Circle c) {
            var circle = entity("circle", Kind.CIRCLE, false, c.centerX(), c.centerY(), c.diameter() / 2);
            var g = new SketchGeometry(List.of(circle), List.of(), List.of(circle.id()));
            g = g.add(SketchConstraints.create(g, "diameter", Type.DIAMETER, List.of(circle.ref()), c.diameter()));
            return g.add(SketchConstraints.create(g, "anchor", Type.FIX, List.of(circle.ref(Part.CENTER)), 0));
        }
        if (profile instanceof Feature.Constrained c) return c.geometry();
        throw new IllegalArgumentException("Unsupported sketch profile");
    }

    public static SketchGeometry polygon(String prefix, double cx, double cy, double radius, int sides) {
        if (sides < 3 || sides > 32 || radius < 1e-6) {
            throw new IllegalArgumentException("A regular polygon needs 3–32 sides and a positive radius");
        }
        var lines = new ArrayList<Entity>();
        for (int i = 0; i < sides; i++) {
            double a = Math.TAU * i / sides, b = Math.TAU * (i + 1) / sides;
            lines.add(entity(
                    prefix + "-" + (i + 1),
                    Kind.LINE,
                    false,
                    cx + radius * Math.cos(a),
                    cy + radius * Math.sin(a),
                    cx + radius * Math.cos(b),
                    cy + radius * Math.sin(b)));
        }
        var g = new SketchGeometry(
                lines, List.of(), lines.stream().map(Entity::id).toList());
        return g.add(SketchConstraints.create(
                g,
                prefix + "-regular",
                Type.POLYGON,
                lines.stream().map(Entity::ref).toList(),
                0));
    }

    public static SketchGeometry removeEntity(SketchGeometry g, String id) {
        g.entity(id);
        var removed = new java.util.HashSet<>(List.of(id));
        for (var link : g.constraints()) {
            if (!SketchCopies.linked(link)) continue;
            var refs = link.refs();
            if (removed.contains(refs.getFirst().entityId())
                    || (refs.size() == 3 && removed.contains(refs.get(2).entityId()))) {
                removed.add(refs.get(1).entityId());
            }
        }
        return new SketchGeometry(
                g.entities().stream().filter(e -> !removed.contains(e.id())).toList(),
                g.constraints().stream()
                        .filter(c -> c.refs().stream().noneMatch(r -> removed.contains(r.entityId())))
                        .toList(),
                g.boundary().stream().filter(e -> !removed.contains(e)).toList());
    }

    public static SketchGeometry editDimension(SketchGeometry g, String id, double value) {
        var constraint = g.constraints().stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Missing driving dimension: " + id));
        if (!SketchConstraints.drivingDimension(constraint)) {
            throw new IllegalArgumentException("Constraint is not a driving dimension: " + id);
        }
        var solved = SketchSolver.solve(g.withConstraints(g.constraints().stream()
                        .map(c -> c.id().equals(id) ? SketchConstraints.drivingValue(c, value) : c)
                        .toList()))
                .requireSolved();
        return SketchConstraints.resetMovedLabels(g, solved);
    }

    public static SketchSolver.Result reshape(SketchGeometry g, Entity entity) {
        if (projected(entity.id())) return SketchSolver.solve(g);
        var input = g.replace(entity);
        var target =
                SketchConstraints.create(input, temporaryId(g, "reshape-target"), Type.FIX, List.of(entity.ref()), 0);
        var result = SketchSolver.solve(input.add(target));
        return new SketchSolver.Result(
                result.geometry().withConstraints(g.constraints()),
                result.degreesOfFreedom(),
                result.redundantEquations(),
                result.problems());
    }

    public static SketchSolver.Result drag(SketchGeometry g, Ref point, Vec destination) {
        if (projected(point.entityId())) return SketchSolver.solve(g);
        var target = new Constraint(
                temporaryId(g, "drag-target"), Type.FIX, List.of(point), List.of(destination.x(), destination.y()));
        var result = SketchSolver.solve(g.add(target));
        return new SketchSolver.Result(
                result.geometry().withConstraints(g.constraints()),
                result.degreesOfFreedom(),
                result.redundantEquations(),
                result.problems());
    }

    /** Drags a line with its joined lines, or changes a circle's radius around its current center. */
    public static SketchSolver.Result dragCurve(SketchGeometry g, String id, Vec start, Vec destination) {
        if (projected(id)) return SketchSolver.solve(g);
        var entity = g.entity(id);
        if (entity.kind() == Kind.CIRCLE) {
            var center = entity.point(Part.CENTER);
            double change = center.distance(destination) - center.distance(start);
            double radius = Math.max(1e-6, entity.value(2) + change);
            if (Math.abs(radius - entity.value(2)) <= 1e-8) return SketchSolver.solve(g);
            var resized = reshape(g, entity.withValues(List.of(center.x(), center.y(), radius)));
            return SketchSolver.solve(resized.solved() ? resized.geometry() : g);
        }
        if (entity.kind() != Kind.LINE) throw new IllegalArgumentException("Expected a line or circle");
        var delta = destination.minus(start);
        if (delta.length() <= 1e-8) return SketchSolver.solve(g);
        // Move coincident line endpoints together before solving to preserve a free profile's shape.
        var joined = joinedLines(g, id);
        var moved = g.withEntities(g.entities().stream()
                .map(e -> joined.contains(e.id()) ? translateLine(e, delta) : e)
                .toList());
        var result = SketchSolver.solve(moved);
        var line = result.geometry().entity(id);
        if (result.solved()
                && (line.at(0).distance(entity.at(0)) > 1e-7 || line.at(1).distance(entity.at(1)) > 1e-7)) {
            return result;
        }
        return SketchSolver.solve(g);
    }

    private static Set<String> joinedLines(SketchGeometry g, String id) {
        var movable = g.entities().stream()
                .filter(entity -> entity.kind() == Kind.LINE && !projected(entity.id()))
                .map(Entity::id)
                .collect(java.util.stream.Collectors.toCollection(HashSet::new));
        for (var constraint : g.constraints()) {
            if (SketchCopies.linked(constraint)) {
                movable.remove(constraint.refs().get(1).entityId());
            }
        }
        var joined = new HashSet<String>();
        if (!movable.contains(id)) return joined;
        var neighbors = new HashMap<String, List<String>>();
        for (var constraint : g.constraints()) {
            if (constraint.type() != Type.COINCIDENT) continue;
            var a = constraint.refs().getFirst();
            var b = constraint.refs().getLast();
            if (a.part() == Part.OBJECT || b.part() == Part.OBJECT) continue;
            if (!movable.contains(a.entityId()) || !movable.contains(b.entityId())) continue;
            neighbors.computeIfAbsent(a.entityId(), key -> new ArrayList<>()).add(b.entityId());
            neighbors.computeIfAbsent(b.entityId(), key -> new ArrayList<>()).add(a.entityId());
        }
        var pending = new ArrayList<String>();
        pending.add(id);
        joined.add(id);
        for (int i = 0; i < pending.size(); i++) {
            for (var neighbor : neighbors.getOrDefault(pending.get(i), List.of())) {
                if (joined.add(neighbor)) pending.add(neighbor);
            }
        }
        return joined;
    }

    private static Entity translateLine(Entity line, Vec delta) {
        var start = line.point(Part.START).plus(delta);
        var end = line.point(Part.END).plus(delta);
        return line.withValues(List.of(start.x(), start.y(), end.x(), end.y()));
    }

    private static String temporaryId(SketchGeometry g, String prefix) {
        var ids = g.constraints().stream().map(Constraint::id).collect(java.util.stream.Collectors.toSet());
        for (int i = 0; ; i++) {
            if (!ids.contains(prefix + "-" + i)) {
                return prefix + "-" + i;
            }
        }
    }

    private Sketches() {}
}
