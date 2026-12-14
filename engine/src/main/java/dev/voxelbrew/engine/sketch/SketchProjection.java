package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.UuidGenerator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.IntStream;
import lombok.experimental.UtilityClass;

/** Captures the current geometry of another sketch in the destination plane. */
@UtilityClass
public class SketchProjection {
    private static final String PREFIX = "sketch-projection-";
    private static final int CURVE_SEGMENTS = 24;

    static boolean reference(String id) {
        return id.startsWith(PREFIX);
    }

    public static List<Entity> entities(
            Feature.Sketch source, Feature.Plane destination, Collection<Entity> existing, UuidGenerator ids) {
        var transform = destination
                .placement()
                .inverse()
                .compose(source.plane().placement())
                .matrix();
        var x = new Vec(transform[0], transform[4]);
        var y = new Vec(transform[1], transform[5]);
        var placement = new SketchCopies.Placement(new Vec(transform[3], transform[7]), x, y);
        double areaScale = Math.abs(x.cross(y));
        var geometry = Sketches.fromProfile(source.profile());
        var projected = geometry.entities().stream()
                .flatMap(entity -> geometry.curves(entity).stream())
                .map(entity -> project(entity, placement, areaScale))
                .toList();
        return fixed(projected, existing, ids, PREFIX);
    }

    private static Entity project(Entity entity, SketchCopies.Placement placement, double areaScale) {
        boolean exact = switch (entity.kind()) {
            case POINT -> true;
            case SPLINE, CONTROL_SPLINE, CONIC -> areaScale > 1e-10;
            case LINE -> false;
            default -> Math.abs(areaScale - 1) < 1e-10;
        };
        if (exact) return placement.copy(entity, entity.id());
        if (entity.kind() == Kind.CIRCLE || entity.kind() == Kind.ELLIPSE) return ellipse(entity, placement);
        int segments = entity.kind() == Kind.LINE ? 2 : CURVE_SEGMENTS;
        var points = IntStream.rangeClosed(0, segments)
                .mapToObj(i -> entity.at((double) i / segments))
                .map(point -> placement.origin().plus(placement.vector(point.x(), point.y())))
                .toList();
        var curve = FaceProjection.curve(points);
        if (curve != null) return curve;
        var position = points.getFirst();
        return Sketches.entity(entity.id(), Kind.POINT, true, position.x(), position.y());
    }

    private static Entity ellipse(Entity entity, SketchCopies.Placement placement) {
        var center = placement.origin().plus(placement.vector(entity.value(0), entity.value(1)));
        double radius = entity.value(2);
        double minorRadius = entity.kind() == Kind.CIRCLE ? radius : entity.value(3);
        double rotation = entity.kind() == Kind.CIRCLE ? 0 : entity.value(4);
        var u = placement.vector(radius * Math.cos(rotation), radius * Math.sin(rotation));
        var v = placement.vector(-minorRadius * Math.sin(rotation), minorRadius * Math.cos(rotation));
        // The major direction is the principal eigenvector of the two projected radius vectors.
        double angle = .5
                * Math.atan2(
                        2 * (u.x() * u.y() + v.x() * v.y()),
                        u.x() * u.x() + v.x() * v.x() - u.y() * u.y() - v.y() * v.y());
        var axis = new Vec(Math.cos(angle), Math.sin(angle));
        double major = Math.hypot(u.dot(axis), v.dot(axis));
        if (major < TOLERANCE) return Sketches.entity(entity.id(), Kind.POINT, true, center.x(), center.y());
        double minor = Math.abs(u.cross(v)) / major;
        if (minor >= TOLERANCE) {
            return Sketches.entity(entity.id(), Kind.ELLIPSE, true, center.x(), center.y(), major, minor, angle);
        }
        var reach = axis.times(Math.abs(axis.x()) < TOLERANCE && axis.y() < 0 ? -major : major);
        var start = center.minus(reach);
        var end = center.plus(reach);
        return Sketches.entity(entity.id(), Kind.LINE, true, start.x(), start.y(), end.x(), end.y());
    }

    static List<Entity> fixed(
            Collection<Entity> projected, Collection<Entity> existing, UuidGenerator ids, String prefix) {
        var known = new ArrayList<>(existing);
        var result = new ArrayList<Entity>();
        for (var entity : projected) {
            if (known.stream().noneMatch(edge -> FaceProjection.sameCurve(edge, entity))) {
                known.add(entity);
                result.add(new Entity(
                        prefix + ids.next(),
                        entity.kind(),
                        entity.values(),
                        true,
                        entity.degree(),
                        entity.closed(),
                        null));
            }
        }
        return List.copyOf(result);
    }
}
