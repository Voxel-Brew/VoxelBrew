package dev.voxelbrew.gui;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;

import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import dev.voxelbrew.engine.sketch.SketchTools.Tool;
import dev.voxelbrew.engine.sketch.Sketches;
import java.util.List;

/** Screen-sized drawing snaps, evaluated on the actual curves rather than display chords. */
final class SketchSnapping {
    private static final double POINT_TOLERANCE = 1e-7;

    record Snap(Ref ref, Vec position) {}

    static SketchGeometry constrain(
            SketchGeometry geometry, List<Entity> added, String id, Tool tool, List<Snap> snaps) {
        for (int i = 0; i < snaps.size(); i++) {
            var snap = snaps.get(i);
            if (snap == null) continue;
            String constraintId = id + "-snap-" + i;
            if (i == 0 && (tool == Tool.POLYGON_INSCRIBED || tool == Tool.POLYGON_CIRCUMSCRIBED)) {
                geometry = constrainPolygonCenter(geometry, added, constraintId, snap);
            } else if (i == 0 && tool == Tool.RECTANGLE_CENTER) {
                geometry = constrainMidpoint(
                        geometry,
                        constraintId,
                        snap,
                        added.get(0).ref(Part.START),
                        added.get(2).ref(Part.START));
            } else if (i == 0 && tool == Tool.SLOT_CENTER_POINT) {
                geometry = constrainMidpoint(
                        geometry,
                        constraintId,
                        snap,
                        added.get(1).ref(Part.CENTER),
                        added.get(3).ref(Part.CENTER));
            } else if (i == 2 && tool == Tool.SLOT_ARC_THREE_POINT) {
                geometry = constrainArcSlotCenterline(geometry, added, constraintId, snap);
            } else {
                geometry = constrainPlacement(geometry, added, constraintId, tool, i, snap);
            }
        }
        return geometry;
    }

    private static SketchGeometry constrainPlacement(
            SketchGeometry geometry, List<Entity> added, String id, Tool tool, int index, Snap snap) {
        var ref = placedPoint(added, tool, index, snap.position());
        if (ref != null) return constrain(geometry, id, Type.COINCIDENT, ref, snap.ref());
        if (snap.ref().part() == Part.OBJECT) return geometry;
        for (var entity : added) {
            if (entity.kind() == Kind.POINT || entity.kind() == Kind.TEXT) continue;
            if (nearest(entity, snap.position()).distance(snap.position()) < POINT_TOLERANCE) {
                return constrain(geometry, id, Type.COINCIDENT, snap.ref(), entity.ref());
            }
        }
        return geometry;
    }

    private static Ref placedPoint(List<Entity> entities, Tool tool, int index, Vec position) {
        var first = entities.getFirst();
        if (tool == Tool.ARC_CENTER) {
            // The final click defines the angle even when its radius differs from the start radius.
            return first.ref(
                    switch (index) {
                        case 0 -> Part.CENTER;
                        case 1 -> Part.START;
                        default -> Part.END;
                    });
        }
        if (tool == Tool.FIT_SPLINE || tool == Tool.CONTROL_SPLINE) {
            return new Ref(first.id(), tool == Tool.FIT_SPLINE ? Part.FIT : Part.CONTROL, index);
        }
        for (var entity : entities) {
            for (var ref : entity.pointRefs()) {
                if (entity.point(ref).distance(position) < POINT_TOLERANCE) return ref;
            }
        }
        return null;
    }

    private static SketchGeometry constrainPolygonCenter(
            SketchGeometry geometry, List<Entity> edges, String id, Snap snap) {
        var center = snap.position();
        var guide = Sketches.entity(
                id + "-circle",
                Kind.CIRCLE,
                true,
                center.x(),
                center.y(),
                center.distance(edges.getFirst().at(0)));
        geometry = geometry.add(guide);
        // Use three well-separated vertices to determine the circumcircle.
        for (int i = 0; i < 3; i++) {
            var vertex = edges.get(i * edges.size() / 3).ref(Part.START);
            geometry = constrain(geometry, id + "-vertex-" + i, Type.COINCIDENT, vertex, guide.ref());
        }
        return constrain(geometry, id, Type.COINCIDENT, guide.ref(Part.CENTER), snap.ref());
    }

    private static SketchGeometry constrainMidpoint(SketchGeometry geometry, String id, Snap snap, Ref start, Ref end) {
        var a = geometry.point(start);
        var b = geometry.point(end);
        var line = Sketches.entity(id + "-line", Kind.LINE, true, a.x(), a.y(), b.x(), b.y());
        geometry = geometry.add(line);
        geometry = constrain(geometry, id + "-start", Type.COINCIDENT, line.ref(Part.START), start);
        geometry = constrain(geometry, id + "-end", Type.COINCIDENT, line.ref(Part.END), end);
        if (snap.ref().part() != Part.OBJECT) {
            return constrain(geometry, id, Type.MIDPOINT, snap.ref(), line.ref());
        }
        var point = Sketches.entity(
                id + "-point",
                Kind.POINT,
                true,
                snap.position().x(),
                snap.position().y());
        geometry = geometry.add(point);
        geometry = constrain(geometry, id + "-midpoint", Type.MIDPOINT, point.ref(Part.POINT), line.ref());
        return constrain(geometry, id, Type.COINCIDENT, point.ref(Part.POINT), snap.ref());
    }

    private static SketchGeometry constrainArcSlotCenterline(
            SketchGeometry geometry, List<Entity> added, String id, Snap snap) {
        if (snap.ref().part() == Part.OBJECT) return geometry;
        var center = added.getFirst().point(Part.CENTER);
        var capCenter = added.get(1).ref(Part.CENTER);
        var guide = Sketches.entity(
                id + "-circle", Kind.CIRCLE, true, center.x(), center.y(), center.distance(geometry.point(capCenter)));
        geometry = geometry.add(guide);
        geometry = constrain(
                geometry,
                id + "-center",
                Type.CONCENTRIC,
                guide.ref(),
                added.getFirst().ref());
        geometry = constrain(geometry, id + "-cap", Type.COINCIDENT, capCenter, guide.ref());
        return constrain(geometry, id, Type.COINCIDENT, snap.ref(), guide.ref());
    }

    private static SketchGeometry constrain(SketchGeometry geometry, String id, Type type, Ref a, Ref b) {
        return geometry.add(SketchConstraints.create(geometry, id, type, List.of(a, b), 0));
    }

    static Vec axis(Vec center, Vec pointer, double scale, boolean force) {
        var delta = pointer.minus(center);
        if (!force && Math.min(Math.abs(delta.x()), Math.abs(delta.y())) >= 5 / scale) return pointer;
        return Math.abs(delta.x()) >= Math.abs(delta.y())
                ? new Vec(pointer.x(), center.y())
                : new Vec(center.x(), pointer.y());
    }

    static Snap find(SketchGeometry geometry, Vec pointer, double scale) {
        return find(geometry.entities(), pointer, scale);
    }

    static Snap findWithCircleRim(List<Entity> entities, Vec pointer, double scale) {
        var snap = find(entities, pointer, scale);
        return snap == null || snap.ref().part() == Part.OBJECT ? snap : preferCircleRim(entities, pointer, snap);
    }

    static Snap find(List<Entity> entities, Vec pointer, double scale) {
        double best = 8 / scale;
        Snap result = null;
        for (var entity : entities) {
            for (var ref : entity.pointRefs()) {
                var point = entity.point(ref);
                double distance = pointer.distance(point);
                if (distance < best) {
                    best = distance;
                    result = new Snap(ref, point);
                }
            }
        }
        double originDistance = pointer.length();
        if (originDistance < 8 / scale && originDistance <= best) result = new Snap(ORIGIN, new Vec(0, 0));
        if (result != null) return result;
        for (var entity : entities) {
            if (entity.kind() == Kind.POINT || entity.kind() == Kind.TEXT) continue;
            var point = nearest(entity, pointer);
            double distance = pointer.distance(point);
            if (distance < best) {
                best = distance;
                result = new Snap(entity.ref(), point);
            }
        }
        return result;
    }

    private static Snap preferCircleRim(List<Entity> entities, Vec pointer, Snap point) {
        var offset = pointer.minus(point.position());
        double centerDistance = offset.length();
        double best = centerDistance;
        var result = point;
        for (var entity : entities) {
            if (entity.kind() != Kind.CIRCLE || !entity.point(Part.CENTER).equals(point.position())) continue;
            double radius = entity.value(2);
            double rimDistance = Math.abs(centerDistance - radius);
            if (rimDistance < best) {
                best = rimDistance;
                result = new Snap(entity.ref(), point.position().plus(offset.times(radius / centerDistance)));
            }
        }
        return result;
    }

    static Vec nearest(Entity curve, Vec pointer) {
        if (curve.kind() == Kind.LINE) {
            var start = curve.at(0);
            var direction = curve.at(1).minus(start);
            return start.plus(direction.times(
                    Math.clamp(pointer.minus(start).dot(direction) / Math.max(1e-20, direction.dot(direction)), 0, 1)));
        }
        // Refine each sampled local minimum, including both ends of closed curves.
        int steps = 128;
        var distances = new double[steps + 1];
        Vec best = curve.at(0);
        double distance = best.distance(pointer);
        for (int i = 0; i <= steps; i++) {
            var point = curve.at((double) i / steps);
            distances[i] = point.distance(pointer);
            if (distances[i] < distance) {
                best = point;
                distance = distances[i];
            }
        }
        for (int i = 0; i <= steps; i++) {
            if (i > 0 && distances[i] > distances[i - 1] || i < steps && distances[i] > distances[i + 1]) continue;
            double lo = Math.max(0, (double) (i - 1) / steps);
            double hi = Math.min(1, (double) (i + 1) / steps);
            for (int iteration = 0; iteration < 45; iteration++) {
                double left = lo + (hi - lo) / 3, right = hi - (hi - lo) / 3;
                if (curve.at(left).distance(pointer) < curve.at(right).distance(pointer)) hi = right;
                else {
                    lo = left;
                }
            }
            var point = curve.at((lo + hi) / 2);
            if (point.distance(pointer) < distance) {
                best = point;
                distance = point.distance(pointer);
            }
        }
        return best;
    }

    private SketchSnapping() {}
}
