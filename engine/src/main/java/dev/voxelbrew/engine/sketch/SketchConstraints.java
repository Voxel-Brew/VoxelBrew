package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;

import dev.voxelbrew.api.model.sketch.SketchCurves;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Geometric equations shared by the solver, persistence validation, CLI, and desktop editor. */
public final class SketchConstraints {
    /** A point and its perpendicular projection onto the selected line's supporting axis. */
    public record PointLineDistance(Vec point, Vec foot) {
        public double value() {
            return point.distance(foot);
        }
    }

    /** Reference dimensions carry no driving value, only an optional pair of label coordinates. */
    public static boolean referenceDimension(Constraint c) {
        return c.type().dimension() && (c.values().isEmpty() || c.values().size() == 2);
    }

    public static boolean drivingDimension(Constraint c) {
        return c.type().dimension() && !referenceDimension(c);
    }

    public static Constraint referenceDimension(SketchGeometry g, String id, Type type, List<Ref> refs) {
        validateCircleDistance(g, type, refs);
        var c = new Constraint(id, type, refs, List.of());
        measuredValue(g, c);
        return c;
    }

    /** Optional sketch-space annotation coordinates follow the driving value in the model. */
    public static java.util.Optional<Vec> labelPosition(Constraint c) {
        int offset = referenceDimension(c) ? 0 : 1;
        return c.type().dimension() && c.values().size() == offset + 2
                ? java.util.Optional.of(
                        new Vec(c.values().get(offset), c.values().get(offset + 1)))
                : java.util.Optional.empty();
    }

    public static Constraint positionLabel(Constraint c, Vec position) {
        var values = referenceDimension(c)
                ? List.of(position.x(), position.y())
                : List.of(c.values().getFirst(), position.x(), position.y());
        return new Constraint(c.id(), c.type(), c.refs(), values);
    }

    public static Constraint drivingValue(Constraint c, double value) {
        if (referenceDimension(c)) throw new IllegalArgumentException("Reference dimensions are read-only");
        var updated = c.withValue(value);
        return labelPosition(c)
                .map(position -> positionLabel(updated, position))
                .orElse(updated);
    }

    /** Return affected annotations to automatic placement after a dimension or its geometry changes. */
    public static SketchGeometry resetMovedLabels(SketchGeometry before, SketchGeometry after) {
        if (before == after
                || after.constraints().stream().noneMatch(c -> labelPosition(c).isPresent())) return after;
        var previous = new HashMap<String, Constraint>();
        before.constraints().forEach(c -> previous.put(c.id(), c));
        var annotations = after.constraints().stream()
                .map(c -> resetMovedLabel(previous.get(c.id()), c, before, after))
                .toList();
        return annotations.equals(after.constraints()) ? after : after.withConstraints(annotations);
    }

    private static Constraint resetMovedLabel(
            Constraint old, Constraint next, SketchGeometry before, SketchGeometry after) {
        var label = labelPosition(next);
        if (label.isEmpty()
                || old == null
                || old.type() != next.type()
                || !old.refs().equals(next.refs())
                || !label.equals(labelPosition(old))) return next;
        boolean reference = referenceDimension(next);
        boolean valueChanged = !reference
                && (referenceDimension(old)
                        || Math.abs(old.values().getFirst() - next.values().getFirst()) > TOLERANCE);
        if (!valueChanged && next.refs().stream().noneMatch(ref -> geometryMoved(ref, before, after))) return next;
        return new Constraint(
                next.id(),
                next.type(),
                next.refs(),
                reference ? List.of() : List.of(next.values().getFirst()));
    }

    private static boolean geometryMoved(Ref ref, SketchGeometry before, SketchGeometry after) {
        if (ref.equals(ORIGIN)) return false;
        var old = before.entity(ref.entityId());
        var next = after.entity(ref.entityId());
        if (old.kind() != next.kind()) return true;
        if (ref.part() != Part.OBJECT) {
            return before.point(ref).distance(after.point(ref)) > TOLERANCE;
        }
        if (old.values().size() != next.values().size()) return true;
        for (int i = 0; i < old.values().size(); i++) {
            if (Math.abs(old.value(i) - next.value(i)) > TOLERANCE) return true;
        }
        return false;
    }

    public static java.util.Optional<PointLineDistance> pointLineDistance(SketchGeometry geometry, List<Ref> refs) {
        if (refs.size() != 2) return java.util.Optional.empty();
        var first = refs.getFirst();
        var last = refs.getLast();
        if ((first.part() == Part.OBJECT) == (last.part() == Part.OBJECT)) return java.util.Optional.empty();
        var lineRef = first.part() == Part.OBJECT ? first : last;
        var edge = geometry.entity(lineRef.entityId());
        if (edge.kind() != Kind.LINE) return java.util.Optional.empty();
        var point = geometry.point(lineRef == first ? last : first);
        var start = edge.at(0);
        var axis = direction(edge).unit();
        return java.util.Optional.of(new PointLineDistance(
                point, start.plus(axis.times(point.minus(start).dot(axis)))));
    }

    private static void validateCircleDistance(SketchGeometry g, Type type, List<Ref> refs) {
        if (type != Type.DISTANCE || refs.size() != 2 || refs.stream().anyMatch(r -> r.part() != Part.OBJECT)) return;
        var a = object(g, refs.getFirst());
        var b = object(g, refs.getLast());
        if (a.kind() == Kind.CIRCLE && b.kind() == Kind.CIRCLE) concentricGap(a, b);
    }

    /** Validate the initial selection only. Solver iterations can temporarily move the centers apart. */
    public static double concentricGap(Entity a, Entity b) {
        if (a.kind() != Kind.CIRCLE
                || b.kind() != Kind.CIRCLE
                || a.id().equals(b.id())
                || a.point(Part.CENTER).distance(b.point(Part.CENTER)) > TOLERANCE) {
            throw new IllegalArgumentException("Select two concentric circles");
        }
        return Math.abs(a.value(2) - b.value(2));
    }

    public static Constraint create(SketchGeometry g, String id, Type type, List<Ref> refs, double value) {
        validateCircleDistance(g, type, refs);
        List<Double> values = List.of();
        if (type.dimension()) values = List.of(value);
        else if (type == Type.FIX && refs.size() == 1) {
            var ref = refs.getFirst();
            if (ref.part() == Part.OBJECT) values = g.entity(ref.entityId()).values();
            else {
                var p = g.point(ref);
                values = List.of(p.x(), p.y());
            }
        } else if (type == Type.TANGENT && refs.size() == 2 && refs.stream().allMatch(r -> r.part() == Part.OBJECT)) {
            values = tangentValues(g, refs);
        } else if (type == Type.POLYGON && refs.size() >= 3) {
            var a = direction(g.entity(refs.get(0).entityId()));
            var b = direction(g.entity(refs.get(1).entityId()));
            values = List.of(Math.copySign(Math.TAU / refs.size(), a.cross(b)));
        }
        var constraint = new Constraint(id, type, refs, values);
        residuals(g, constraint); // Validate kinds and reference arity before exposing an edit.
        return constraint;
    }

    /** Choose the nearer sketch axis at creation time so later solves keep the same direction. */
    public static Constraint createAxisAlignment(SketchGeometry geometry, String id, List<Ref> refs) {
        var delta = alignmentDelta(geometry, refs);
        var type = Math.abs(delta.x()) >= Math.abs(delta.y()) ? Type.HORIZONTAL : Type.VERTICAL;
        return new Constraint(id, type, refs, List.of());
    }

    private static Vec alignmentDelta(SketchGeometry geometry, List<Ref> refs) {
        if (refs.size() == 1) return direction(line(geometry, refs.getFirst()));
        if (refs.size() != 2) throw new IllegalArgumentException(selectionHint(Type.HORIZONTAL));
        return geometry.point(refs.getLast()).minus(geometry.point(refs.getFirst()));
    }

    private static List<Double> tangentValues(SketchGeometry g, List<Ref> refs) {
        var a = g.entity(refs.get(0).entityId());
        var b = g.entity(refs.get(1).entityId());
        if (a.kind() == Kind.CIRCLE && b.kind() == Kind.CIRCLE) {
            double d = a.point(Part.CENTER).distance(b.point(Part.CENTER));
            return List.of(
                    Math.abs(d - a.value(2) - b.value(2)) <= Math.abs(d - Math.abs(a.value(2) - b.value(2)))
                            ? 1.0
                            : -1.0);
        } else if (a.kind() == Kind.LINE || b.kind() == Kind.LINE) {
            var line = a.kind() == Kind.LINE ? a : b;
            var circle = a.kind() == Kind.LINE ? b : a;
            if (circle.kind() == Kind.CIRCLE) {
                return List.of(Math.copySign(
                        1, direction(line).cross(circle.point(Part.CENTER).minus(line.at(0)))));
            }
        }
        return List.of();
    }

    public static String selectionHint(Type type) {
        return switch (type) {
            case HORIZONTAL, VERTICAL -> "Select a line, or two points.";
            case COINCIDENT -> "Select two points, or a point and a line/circle/arc/spline.";
            case TANGENT -> "Select a line and circle, two circles, or two curve endpoints.";
            case EQUAL -> "Select two lines, two circles/arcs, or two ellipses.";
            case PARALLEL, PERPENDICULAR, COLLINEAR -> "Select two lines.";
            case FIX -> "Select one entity or point. Select its Fix constraint to unfix.";
            case MIDPOINT -> "Select a point, then a line or arc.";
            case CONCENTRIC -> "Select two circles, arcs or ellipses.";
            case SYMMETRY -> "Select two points/entities, then the symmetry-axis line.";
            case CURVATURE -> "Select two curve endpoints; at least one must be a spline.";
            case POLYGON -> "Select at least three connected lines in boundary order.";
            case LENGTH -> "Select one line.";
            case DISTANCE ->
                "Select two points, two parallel lines, two concentric circles, or a point or circle and a line.";
            case DISTANCE_X, DISTANCE_Y -> "Select two points (the origin is selectable).";
            case RADIUS, DIAMETER -> "Select a circle or arc.";
            case ANGLE -> "Select one line (from X), or two lines. Enter degrees.";
            case MAJOR_RADIUS, MINOR_RADIUS -> "Select an ellipse.";
            case RHO -> "Select a conic curve; enter a ratio between 0 and 1.";
            case TEXT_HEIGHT, TEXT_SPACING -> "Select a text entity.";
        };
    }

    public static double[] residuals(SketchGeometry g, Constraint c) {
        if (SketchCopies.linked(c) || referenceDimension(c)) {
            return new double[0];
        }
        try {
            return equations(g, c);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(
                    "Constraint " + c.id() + " (" + c.type() + "): " + failure.getMessage(), failure);
        }
    }

    private static double[] equations(SketchGeometry g, Constraint c) {
        var refs = c.refs();
        var values = c.values();
        int n = refs.size();
        if (c.type().dimension() && values.size() != 1 && values.size() != 3) {
            throw new IllegalArgumentException("One driving value is required");
        }
        switch (c.type()) {
            case HORIZONTAL, VERTICAL -> {
                var delta = alignmentDelta(g, refs);
                return new double[] {c.type() == Type.HORIZONTAL ? delta.y() : delta.x()};
            }
            case COINCIDENT -> {
                count(c, 2);
                var a = refs.get(0);
                var b = refs.get(1);
                if (a.part() == Part.OBJECT) {
                    var temp = a;
                    a = b;
                    b = temp;
                }
                var point = g.point(a);
                if (b.part() != Part.OBJECT) return xy(point.minus(g.point(b)));
                var curve = object(g, b);
                return switch (curve.kind()) {
                    case LINE -> new double[] {direction(curve).unit().cross(point.minus(curve.at(0)))};
                    case CIRCLE -> new double[] {point.distance(curve.point(Part.CENTER)) - curve.value(2)};
                    case ARC, SPLINE, ELLIPSE, CONIC, FIT_SPLINE, CONTROL_SPLINE ->
                        xy(point.minus(curve.at(nearest(curve, point))));
                    case POINT, TEXT -> xy(point.minus(curve.at(0)));
                };
            }
            case PARALLEL, PERPENDICULAR, COLLINEAR -> {
                count(c, 2);
                var a = line(g, refs.get(0));
                var b = line(g, refs.get(1));
                var u = direction(a).unit();
                var v = direction(b).unit();
                if (c.type() == Type.PERPENDICULAR) return new double[] {10 * u.dot(v)};
                if (c.type() == Type.PARALLEL) return new double[] {10 * u.cross(v)};
                return new double[] {10 * u.cross(v), u.cross(b.at(0).minus(a.at(0)))};
            }
            case EQUAL -> {
                count(c, 2);
                var a = object(g, refs.get(0));
                var b = object(g, refs.get(1));
                if (a.kind() == Kind.LINE && b.kind() == Kind.LINE) {
                    return new double[] {direction(a).length() - direction(b).length()};
                }
                if (a.kind() == Kind.ELLIPSE && b.kind() == Kind.ELLIPSE) {
                    return new double[] {a.value(2) - b.value(2), a.value(3) - b.value(3)};
                }
                circular(a);
                circular(b);
                return new double[] {a.value(2) - b.value(2)};
            }
            case FIX -> {
                count(c, 1);
                var ref = refs.getFirst();
                List<Double> pose;
                if (ref.part() == Part.OBJECT) pose = object(g, ref).values();
                else {
                    var p = g.point(ref);
                    pose = List.of(p.x(), p.y());
                }
                if (pose.size() != values.size()) {
                    throw new IllegalArgumentException("Fixed pose is missing or has the wrong size");
                }
                double[] residual = new double[pose.size()];
                for (int i = 0; i < residual.length; i++) residual[i] = pose.get(i) - values.get(i);
                return residual;
            }
            case MIDPOINT -> {
                count(c, 2);
                var curve = object(g, refs.get(1));
                if (curve.kind() != Kind.LINE && curve.kind() != Kind.ARC) {
                    throw new IllegalArgumentException("Midpoint needs a line or arc");
                }
                return xy(g.point(refs.get(0)).minus(curve.at(0.5)));
            }
            case CONCENTRIC -> {
                count(c, 2);
                var a = object(g, refs.get(0));
                var b = object(g, refs.get(1));
                if (a.kind() != Kind.ELLIPSE) circular(a);
                if (b.kind() != Kind.ELLIPSE) circular(b);
                return xy(a.point(Part.CENTER).minus(b.point(Part.CENTER)));
            }
            case SYMMETRY -> {
                count(c, 3);
                var axis = line(g, refs.get(2));
                var a = refs.get(0);
                var b = refs.get(1);
                if (a.part() != Part.OBJECT && b.part() != Part.OBJECT) {
                    return xy(reflect(g.point(a), axis).minus(g.point(b)));
                }
                var ea = object(g, a);
                var eb = object(g, b);
                if (ea.kind() != eb.kind()) {
                    throw new IllegalArgumentException("Symmetric objects must have the same type");
                }
                var residual = new ArrayList<Double>();
                if (ea.values().size() != eb.values().size()) {
                    throw new IllegalArgumentException("Symmetric splines need matching point counts");
                }
                for (var ref : ea.pointRefs()) {
                    // Reflection reverses the handedness of an ellipse's local axes.
                    if (ea.kind() == Kind.ELLIPSE && ref.part() == Part.MINOR) continue;
                    var delta = reflect(ea.point(ref), axis).minus(eb.point(new Ref(eb.id(), ref.part(), ref.index())));
                    residual.add(delta.x());
                    residual.add(delta.y());
                }
                if (ea.kind() == Kind.CIRCLE || ea.kind() == Kind.ARC) residual.add(ea.value(2) - eb.value(2));
                if (ea.kind() == Kind.ELLIPSE) residual.add(ea.value(3) - eb.value(3));
                return array(residual);
            }
            case TANGENT, CURVATURE -> {
                count(c, 2);
                var ra = refs.get(0);
                var rb = refs.get(1);
                var a = g.entity(ra.entityId());
                var b = g.entity(rb.entityId());
                if (c.type() == Type.TANGENT && ra.part() == Part.OBJECT && rb.part() == Part.OBJECT) {
                    if (values.size() != 1 || Math.abs(values.getFirst()) != 1) {
                        throw new IllegalArgumentException("Tangency branch must be +1 or -1");
                    }
                    if (a.kind() == Kind.CIRCLE && b.kind() == Kind.CIRCLE) {
                        return new double[] {
                            a.point(Part.CENTER).distance(b.point(Part.CENTER))
                                    - Math.abs(a.value(2) + values.getFirst() * b.value(2))
                        };
                    }
                    var line = a.kind() == Kind.LINE ? a : b;
                    var circle = a.kind() == Kind.LINE ? b : a;
                    if (line.kind() != Kind.LINE || circle.kind() != Kind.CIRCLE) {
                        throw new IllegalArgumentException(selectionHint(c.type()));
                    }
                    return new double[] {
                        direction(line).unit().cross(circle.point(Part.CENTER).minus(line.at(0)))
                                - values.getFirst() * circle.value(2)
                    };
                }
                if (!endpoint(ra)
                        || !endpoint(rb)
                        || a.loop()
                        || b.loop()
                        || a.kind() == Kind.TEXT
                        || b.kind() == Kind.TEXT) {
                    throw new IllegalArgumentException(selectionHint(c.type()));
                }
                double ta = ra.part() == Part.START ? 0 : 1, tb = rb.part() == Part.START ? 0 : 1;
                var delta = a.at(ta).minus(b.at(tb));
                var u = a.derivative(ta).unit().times(ta == 0 ? 1 : -1);
                var v = b.derivative(tb).unit().times(tb == 0 ? 1 : -1);
                double angle = 10 * Math.atan2(u.cross(v), -u.dot(v));
                if (c.type() == Type.TANGENT) return new double[] {delta.x(), delta.y(), angle};
                if (!spline(a) && !spline(b)) {
                    throw new IllegalArgumentException("Curvature requires at least one spline");
                }
                return new double[] {
                    delta.x(),
                    delta.y(),
                    angle,
                    100 * (a.curvature(ta) * (ta == 0 ? 1 : -1) + b.curvature(tb) * (tb == 0 ? 1 : -1))
                };
            }
            case POLYGON -> {
                if (n < 3 || values.size() != 1 || Math.abs(Math.abs(values.getFirst()) - Math.TAU / n) > 1e-12) {
                    throw new IllegalArgumentException(
                            "A regular polygon needs at least three lines and its signed turn angle");
                }
                var residual = new ArrayList<Double>();
                double length = direction(line(g, refs.getFirst())).length();
                double angle = values.getFirst();
                for (int i = 0; i < n; i++) {
                    var a = line(g, refs.get(i));
                    var b = line(g, refs.get((i + 1) % n));
                    var gap = a.at(1).minus(b.at(0));
                    residual.add(gap.x());
                    residual.add(gap.y());
                    var d = direction(a);
                    var next = direction(b);
                    var rotated = new Vec(
                            d.x() * Math.cos(angle) - d.y() * Math.sin(angle),
                            d.x() * Math.sin(angle) + d.y() * Math.cos(angle));
                    residual.add(next.x() - rotated.x());
                    residual.add(next.y() - rotated.y());
                    if (i > 0) residual.add(d.length() - length);
                }
                return array(residual);
            }
            default -> {
                return dimensionResiduals(g, c);
            }
        }
    }

    private static double[] dimensionResiduals(SketchGeometry g, Constraint c) {
        double target = c.values().getFirst();
        switch (c.type()) {
            case LENGTH, RADIUS, DIAMETER, MAJOR_RADIUS, MINOR_RADIUS, TEXT_HEIGHT -> positive(target);
            case DISTANCE -> {
                if (target < 0) throw new IllegalArgumentException("Distance cannot be negative");
            }
            case RHO -> {
                if (target <= .000001 || target >= .999999) {
                    throw new IllegalArgumentException("Rho must be between 0 and 1");
                }
            }
            case TEXT_SPACING -> {
                if (target < -.5) throw new IllegalArgumentException("Spacing must be at least -0.5 em");
            }
            default -> {}
        }
        double delta = measuredValue(g, c) - target;
        if (c.type() == Type.ANGLE) {
            double radians = Math.toRadians(delta);
            return new double[] {10 * Math.atan2(Math.sin(radians), Math.cos(radians))};
        }
        if (c.type() == Type.DISTANCE && c.refs().stream().allMatch(r -> r.part() == Part.OBJECT)) {
            var a = object(g, c.refs().getFirst());
            var b = object(g, c.refs().getLast());
            if (a.kind() == Kind.LINE && b.kind() == Kind.LINE) {
                return new double[] {10 * direction(a).unit().cross(direction(b).unit()), delta};
            }
            if (a.kind() == Kind.CIRCLE && b.kind() == Kind.CIRCLE) {
                var offset = a.point(Part.CENTER).minus(b.point(Part.CENTER));
                return new double[] {offset.x(), offset.y(), delta};
            }
        }
        return new double[] {delta};
    }

    public static double measuredValue(SketchGeometry g, Constraint c) {
        var refs = c.refs();
        int n = refs.size();
        switch (c.type()) {
            case LENGTH -> {
                count(c, 1);
                return direction(line(g, refs.getFirst())).length();
            }
            case RADIUS, DIAMETER -> {
                count(c, 1);
                var curve = object(g, refs.getFirst());
                circular(curve);
                return curve.value(2) * (c.type() == Type.DIAMETER ? 2 : 1);
            }
            case DISTANCE, DISTANCE_X, DISTANCE_Y -> {
                count(c, 2);
                if (c.type() == Type.DISTANCE && refs.stream().allMatch(r -> r.part() == Part.OBJECT)) {
                    var first = object(g, refs.getFirst());
                    var second = object(g, refs.getLast());
                    if (first.kind() == Kind.CIRCLE && second.kind() == Kind.CIRCLE) {
                        return Math.abs(first.value(2) - second.value(2));
                    }
                    if (first.kind() == Kind.CIRCLE || second.kind() == Kind.CIRCLE) {
                        var circle = first.kind() == Kind.CIRCLE ? first : second;
                        var edge = line(g, circle == first ? refs.getLast() : refs.getFirst());
                        double distance = Math.abs(direction(edge)
                                .unit()
                                .cross(circle.point(Part.CENTER).minus(edge.at(0))));
                        return distance - circle.value(2);
                    }
                    var a = line(g, refs.get(0));
                    var b = line(g, refs.get(1));
                    var u = direction(a).unit();
                    return Math.abs(u.cross(b.at(0).minus(a.at(0))));
                }
                if (c.type() == Type.DISTANCE) {
                    var measurement = pointLineDistance(g, refs);
                    if (measurement.isPresent()) {
                        return measurement.get().value();
                    }
                }
                var d = g.point(refs.get(1)).minus(g.point(refs.get(0)));
                return switch (c.type()) {
                    case DISTANCE -> d.length();
                    case DISTANCE_X -> referenceDimension(c) ? Math.abs(d.x()) : d.x();
                    default -> referenceDimension(c) ? Math.abs(d.y()) : d.y();
                };
            }
            case ANGLE -> {
                if (n != 1 && n != 2) throw new IllegalArgumentException(selectionHint(c.type()));
                if (n == 1) {
                    var entity = object(g, refs.getFirst());
                    if (entity.kind() == Kind.ELLIPSE || entity.kind() == Kind.TEXT) {
                        return Math.toDegrees(entity.value(entity.kind() == Kind.ELLIPSE ? 4 : 3));
                    }
                }
                var a = n == 1 ? new Vec(1, 0) : direction(line(g, refs.get(0)));
                var b = direction(line(g, refs.getLast()));
                return Math.toDegrees(Math.atan2(a.cross(b), a.dot(b)));
            }
            case MAJOR_RADIUS, MINOR_RADIUS, RHO, TEXT_HEIGHT, TEXT_SPACING -> {
                count(c, 1);
                var entity = object(g, refs.getFirst());
                Kind expected;
                if (c.type() == Type.RHO) {
                    expected = Kind.CONIC;
                } else {
                    if (c.type() == Type.MAJOR_RADIUS || c.type() == Type.MINOR_RADIUS) {
                        expected = Kind.ELLIPSE;
                    } else {
                        expected = Kind.TEXT;
                    }
                }
                if (entity.kind() != expected) throw new IllegalArgumentException(selectionHint(c.type()));
                int index = switch (c.type()) {
                    case MAJOR_RADIUS, TEXT_HEIGHT -> 2;
                    case MINOR_RADIUS -> 3;
                    case TEXT_SPACING -> 4;
                    default -> 6;
                };
                return entity.value(index);
            }
        }
        throw new IllegalArgumentException("Unsupported constraint");
    }

    public static void validateGeometry(SketchGeometry g) {
        for (var e : g.entities()) {
            validateConicSections(e);
            validateSplineAndText(g, e);
            validatePrimitive(e);
        }
        for (var c : g.constraints()) {
            if (referenceDimension(c)) measuredValue(g, c);
        }
        for (String id : g.boundary()) {
            var e = g.entity(id);
            if (e.construction() || e.kind() == Kind.POINT) {
                throw new IllegalArgumentException(
                        "Profile boundary cannot contain construction geometry or points: " + id);
            }
        }
    }

    private static void validateConicSections(Entity e) {
        if (e.kind() == Kind.ELLIPSE && (e.value(2) < 1e-6 || e.value(3) < 1e-6)) {
            throw new IllegalArgumentException("Entity " + e.id() + ": ellipse radii must be positive");
        }
        if (e.kind() == Kind.CONIC
                && (e.value(6) <= 0.000001
                        || e.value(6) >= 0.999999
                        || e.at(0).distance(e.at(1)) < 1e-6
                        || e.derivative(0).length() < 1e-6
                        || e.derivative(1).length() < 1e-6)) {
            throw new IllegalArgumentException(
                    "Entity " + e.id() + ": conic needs distinct endpoints/vertex and 0 < rho < 1");
        }
    }

    private static void validateSplineAndText(SketchGeometry g, Entity e) {
        if (e.kind() == Kind.FIT_SPLINE) SketchCurves.fitSegments(e);
        if (e.kind() == Kind.CONTROL_SPLINE
                && (e.derivative(0).length() < 1e-6 || e.derivative(1).length() < 1e-6)) {
            throw new IllegalArgumentException("Entity " + e.id() + ": spline endpoint controls must not collapse");
        }
        if (e.kind() == Kind.TEXT) {
            if (e.value(2) < 1e-6 || e.value(4) < -0.5) {
                throw new IllegalArgumentException("Text needs positive height and spacing >= -0.5 em");
            }
            g.curves(e);
        }
        if (e.kind() == Kind.SPLINE
                && (e.derivative(0).length() < 1e-6 || e.derivative(1).length() < 1e-6)) {
            throw new IllegalArgumentException("Entity " + e.id() + ": spline endpoint handles must not collapse");
        }
    }

    private static void validatePrimitive(Entity e) {
        if (e.kind() == Kind.LINE && direction(e).length() < 1e-6) {
            throw new IllegalArgumentException("Entity " + e.id() + ": line must not collapse");
        }
        if ((e.kind() == Kind.CIRCLE || e.kind() == Kind.ARC) && e.value(2) < 1e-6) {
            throw new IllegalArgumentException("Entity " + e.id() + ": radius must be at least 0.000001 mm");
        }
        if (e.kind() == Kind.ARC && (Math.abs(e.value(4)) < 1e-6 || Math.abs(e.value(4)) >= Math.TAU)) {
            throw new IllegalArgumentException(
                    "Entity " + e.id() + ": arc sweep must be nonzero and less than a full circle");
        }
    }

    public static void requireSatisfied(SketchGeometry g) {
        validateGeometry(g);
        for (var c : g.constraints()) {
            for (double r : residuals(g, c)) {
                if (!Double.isFinite(r) || Math.abs(r) > TOLERANCE) {
                    throw new IllegalArgumentException(
                            "Constraint " + c.id() + " is not satisfied; edit the sketch to resolve it");
                }
            }
        }
    }

    private static boolean endpoint(Ref r) {
        return r.part() == Part.START || r.part() == Part.END;
    }

    private static boolean spline(Entity e) {
        return e.kind() == Kind.SPLINE || e.kind() == Kind.FIT_SPLINE || e.kind() == Kind.CONTROL_SPLINE;
    }

    private static Vec direction(Entity e) {
        return e.at(1).minus(e.at(0));
    }

    private static Entity object(SketchGeometry g, Ref r) {
        if (r.part() != Part.OBJECT) throw new IllegalArgumentException("Select an entity, not its point: " + r);
        return g.entity(r.entityId());
    }

    private static Entity line(SketchGeometry g, Ref r) {
        var e = object(g, r);
        if (e.kind() != Kind.LINE) throw new IllegalArgumentException("Select a line: " + r);
        return e;
    }

    private static void circular(Entity e) {
        if (e.kind() != Kind.CIRCLE && e.kind() != Kind.ARC) {
            throw new IllegalArgumentException("Select a circle or arc: " + e.id());
        }
    }

    private static void count(Constraint c, int count) {
        if (c.refs().size() != count) throw new IllegalArgumentException(selectionHint(c.type()));
    }

    private static void positive(double value) {
        if (value < 1e-6) throw new IllegalArgumentException("Dimension must be at least 0.000001 mm");
    }

    private static Vec reflect(Vec p, Entity axis) {
        var u = direction(axis).unit();
        var d = p.minus(axis.at(0));
        return axis.at(0).plus(u.times(2 * d.dot(u))).minus(d);
    }

    private static double[] xy(Vec v) {
        return new double[] {v.x(), v.y()};
    }

    private static double[] array(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static double nearest(Entity curve, Vec point) {
        // Bracket the closest interval, then refine without introducing persisted auxiliary points.
        double t = 0, distance = Double.POSITIVE_INFINITY;
        for (int i = 0; i <= 64; i++) {
            double next = (double) i / 64, d = curve.at(next).distance(point);
            if (d < distance) {
                distance = d;
                t = next;
            }
        }
        double lo = Math.max(0, t - 1.0 / 64), hi = Math.min(1, t + 1.0 / 64);
        for (int i = 0; i < 45; i++) {
            double a = lo + (hi - lo) / 3, b = hi - (hi - lo) / 3;
            if (curve.at(a).distance(point) < curve.at(b).distance(point)) hi = b;
            else {
                lo = a;
            }
        }
        return (lo + hi) / 2;
    }

    private SketchConstraints() {}
}
