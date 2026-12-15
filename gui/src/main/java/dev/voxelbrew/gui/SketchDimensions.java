package dev.voxelbrew.gui;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;

import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import java.util.List;

/** Infers a driving measurement from the selected references and annotation placement. */
final class SketchDimensions {
    record Measurement(Type type, double value) {}

    record AngleArc(Vec center, Vec start, Vec end, double radius) {
        double sweep() {
            return Math.atan2(start.cross(end), start.dot(end));
        }

        boolean hit(Vec point, double tolerance) {
            var delta = point.minus(center);
            if (Math.abs(delta.length() - radius) > tolerance) return false;
            double sign = Math.signum(start.cross(end));
            return (sign * start.cross(delta) >= 0 && sign * delta.cross(end) >= 0)
                    || delta.distance(start.times(radius)) <= tolerance
                    || delta.distance(end.times(radius)) <= tolerance;
        }
    }

    record Endpoints(Vec start, Vec end) {
        Vec midpoint() {
            return start.plus(end).times(0.5);
        }
    }

    static AngleArc angleArc(Entity first, Entity second, Vec label, double minimumRadius) {
        var u = first.at(1).minus(first.at(0)).unit();
        var v = second.at(1).minus(second.at(0)).unit();
        double cross = u.cross(v);
        if (Math.abs(cross) < 1e-6) return null;
        double along = second.at(0).minus(first.at(0)).cross(v) / cross;
        var center = first.at(0).plus(u.times(along));
        var offset = label.minus(center);
        // Opposite sectors have the same measured angle. At right angles all four do.
        if (Math.abs(u.dot(v)) < 1e-9) {
            if (offset.dot(u) < 0) u = u.times(-1);
            if (offset.dot(v) < 0) v = v.times(-1);
        } else if (offset.dot(u.plus(v)) < 0) {
            u = u.times(-1);
            v = v.times(-1);
        }
        return new AngleArc(center, u, v, Math.max(minimumRadius, offset.length()));
    }

    static List<Ref> references(SketchGeometry g, List<Ref> refs) {
        return refs.stream()
                .map(r -> r.part() == Part.OBJECT && g.entity(r.entityId()).kind() == Kind.POINT
                        ? g.entity(r.entityId()).ref(Part.POINT)
                        : r)
                .toList();
    }

    static List<Ref> drivingReferences(SketchGeometry g, List<Ref> selected, Type type) {
        var refs = references(g, selected);
        if (type == Type.RADIUS) return radiusReferences(g, refs);
        if (refs.size() == 2 && (type == Type.DISTANCE_X || type == Type.DISTANCE_Y)) {
            var delta = g.point(refs.getLast()).minus(g.point(refs.getFirst()));
            if ((type == Type.DISTANCE_X ? delta.x() : delta.y()) < 0) return refs.reversed();
        }
        return refs;
    }

    static Measurement measure(SketchGeometry g, List<Ref> refs, Vec position) {
        refs = radiusReferences(g, references(g, refs));
        var pointLine = SketchConstraints.pointLineDistance(g, refs);
        if (pointLine.isPresent()) {
            return new Measurement(Type.DISTANCE, pointLine.get().value());
        }
        if (refs.size() == 1 && refs.getFirst().part() == Part.OBJECT) {
            var e = g.entity(refs.getFirst().entityId());
            if (e.kind() == Kind.LINE) {
                return new Measurement(Type.LENGTH, e.at(0).distance(e.at(1)));
            }
            if (e.kind() == Kind.CIRCLE || e.kind() == Kind.ARC) return new Measurement(Type.RADIUS, e.value(2));
        }
        if (refs.size() == 2 && refs.stream().allMatch(r -> r.part() == Part.OBJECT)) {
            return measureCurves(
                    g.entity(refs.getFirst().entityId()),
                    g.entity(refs.getLast().entityId()));
        }
        if (refs.size() == 2 && refs.stream().allMatch(r -> r.part() != Part.OBJECT)) {
            return measurePoints(g.point(refs.get(0)), g.point(refs.get(1)), position);
        }
        throw new IllegalArgumentException("Unsupported dimension selection");
    }

    private static List<Ref> radiusReferences(SketchGeometry g, List<Ref> refs) {
        if (refs.size() != 2) return refs;
        var rim = refs.getFirst().part() == Part.OBJECT ? refs.getFirst() : refs.getLast();
        var center = rim == refs.getFirst() ? refs.getLast() : refs.getFirst();
        if (rim.part() == Part.OBJECT
                && center.part() == Part.CENTER
                && rim.entityId().equals(center.entityId())
                && g.entity(rim.entityId()).kind() == Kind.CIRCLE) {
            return List.of(rim);
        }
        return refs;
    }

    private static Measurement measureCurves(Entity a, Entity b) {
        if (a.kind() == Kind.CIRCLE && b.kind() == Kind.CIRCLE) {
            return new Measurement(Type.DISTANCE, SketchConstraints.concentricGap(a, b));
        }
        var circle = a.kind() == Kind.CIRCLE ? a : b;
        var line = circle == a ? b : a;
        if (circle.kind() == Kind.CIRCLE && line.kind() == Kind.LINE) {
            var direction = line.at(1).minus(line.at(0)).unit();
            double gap = Math.abs(direction.cross(circle.point(Part.CENTER).minus(line.at(0)))) - circle.value(2);
            if (gap >= 0) return new Measurement(Type.DISTANCE, gap);
        }
        if (a.kind() == Kind.LINE && b.kind() == Kind.LINE) {
            var u = a.at(1).minus(a.at(0));
            var v = b.at(1).minus(b.at(0));
            if (Math.abs(u.unit().cross(v.unit())) < 1e-6) {
                return new Measurement(
                        Type.DISTANCE, Math.abs(u.unit().cross(b.at(0).minus(a.at(0)))));
            }
            return new Measurement(Type.ANGLE, Math.toDegrees(Math.atan2(u.cross(v), u.dot(v))));
        }
        throw new IllegalArgumentException("Unsupported dimension selection");
    }

    private static Measurement measurePoints(Vec a, Vec b, Vec position) {
        if (Math.abs(b.x() - a.x()) > 1e-8
                && Math.abs(b.y() - a.y()) > 1e-8
                && position.x() >= Math.min(a.x(), b.x())
                && position.x() <= Math.max(a.x(), b.x())
                && position.y() >= Math.min(a.y(), b.y())
                && position.y() <= Math.max(a.y(), b.y())) {
            return new Measurement(Type.DISTANCE, a.distance(b));
        }
        boolean vertical = position.x() < Math.min(a.x(), b.x()) || position.x() > Math.max(a.x(), b.x());
        return vertical
                ? new Measurement(Type.DISTANCE_Y, Math.abs(b.y() - a.y()))
                : new Measurement(Type.DISTANCE_X, Math.abs(b.x() - a.x()));
    }

    static SketchGeometry moveLabels(SketchGeometry before, SketchGeometry after) {
        var annotations = after.constraints().stream()
                .map(c -> moveLabel(c, before, after))
                .toList();
        return annotations.equals(after.constraints()) ? after : after.withConstraints(annotations);
    }

    private static Constraint moveLabel(Constraint c, SketchGeometry before, SketchGeometry after) {
        var label = SketchConstraints.labelPosition(c);
        if (label.isEmpty()) return c;
        try {
            var delta =
                    endpoints(c, after).midpoint().minus(endpoints(c, before).midpoint());
            return delta.length() <= 1e-8
                    ? c
                    : SketchConstraints.positionLabel(c, label.get().plus(delta));
        } catch (IllegalArgumentException broken) {
            // An annotation that cannot be drawn should not prevent the sketch from moving.
            return c;
        }
    }

    static Endpoints endpoints(Constraint c, SketchGeometry g) {
        if (c.type() == Type.DISTANCE) {
            if (c.refs().stream().allMatch(r -> r.part() == Part.OBJECT)) {
                return curveDistanceEndpoints(
                        c,
                        g.entity(c.refs().getFirst().entityId()),
                        g.entity(c.refs().getLast().entityId()));
            }
            var pointLine = SketchConstraints.pointLineDistance(g, c.refs());
            if (pointLine.isPresent()) {
                var measurement = pointLine.get();
                return new Endpoints(measurement.point(), measurement.foot());
            }
        }
        return curveOrPointEndpoints(c, g);
    }

    private static Endpoints curveOrPointEndpoints(Constraint c, SketchGeometry g) {
        var ref = c.refs().getFirst();
        var entity = ref.part() == Part.OBJECT ? g.entity(ref.entityId()) : null;
        Vec a = entity == null ? g.point(ref) : entity.at(0);
        Vec b;
        if (c.refs().size() == 2) {
            b = (c.refs().get(1).part() == Part.OBJECT
                    ? g.entity(c.refs().get(1).entityId()).at(0.5)
                    : g.point(c.refs().get(1)));
        } else {
            if (entity == null) {
                b = a;
            } else {
                b = entity.at(1);
            }
        }
        if (c.type() == Type.RADIUS || c.type() == Type.DIAMETER) {
            a = entity.point(Part.CENTER);
            b = a.plus(new Vec(entity.value(2), 0));
            if (c.type() == Type.DIAMETER) a = a.minus(new Vec(entity.value(2), 0));
        }
        return new Endpoints(a, b);
    }

    private static Endpoints curveDistanceEndpoints(Constraint c, Entity entity, Entity other) {
        if (entity.kind() == Kind.CIRCLE && other.kind() == Kind.CIRCLE) {
            var center = entity.point(Part.CENTER);
            var radial = SketchConstraints.labelPosition(c)
                    .map(label -> label.minus(center))
                    .filter(offset -> offset.length() > TOLERANCE)
                    .map(Vec::unit)
                    .orElse(new Vec(1, 0));
            return new Endpoints(center.plus(radial.times(entity.value(2))), center.plus(radial.times(other.value(2))));
        }
        var line = entity.kind() == Kind.LINE ? entity : other;
        var target = line == entity ? other : entity;
        var direction = line.at(1).minus(line.at(0)).unit();
        var b = target.kind() == Kind.CIRCLE ? target.point(Part.CENTER) : target.at(0.5);
        var a = line.at(0).plus(direction.times(b.minus(line.at(0)).dot(direction)));
        if (target.kind() == Kind.CIRCLE) b = b.plus(a.minus(b).unit().times(target.value(2)));
        return new Endpoints(a, b);
    }

    private SketchDimensions() {}
}
