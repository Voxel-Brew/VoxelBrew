package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Axis;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.geometry.PlanarProfile.Kind;
import dev.voxelbrew.api.model.geometry.PlanarProfile.Segment;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.geometry.GeometryException;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.List;
import lombok.experimental.UtilityClass;

/** Converts resolved profile and axis references into exact kernel sweeps. */
@UtilityClass
class RevolutionGeometry {
    static Axis sketchAxis(Feature.Sketch sketch, String entityId) {
        if (sketch == null || !(sketch.profile() instanceof Feature.Constrained constrained)) {
            throw new IllegalArgumentException("Missing sketch for revolution axis");
        }
        var line = constrained.geometry().entity(entityId);
        if (line.kind() != SketchGeometry.Kind.LINE) {
            throw new GeometryException("geometry.revolve.title", "geometry.revolve.axis");
        }
        var frame = sketch.plane().placement();
        var p = vector(frame.apply(line.at(0).x(), line.at(0).y(), 0), 0);
        var q = vector(frame.apply(line.at(1).x(), line.at(1).y(), 0), 0);
        return new Axis(p, q.minus(p));
    }

    static List<SketchProfiles.Region> profiles(Feature.Sketch sketch, String profileId) {
        return switch (sketch.profile()) {
            case Feature.Constrained ignored -> SketchProfiles.referencedRegions(sketch, profileId);
            case Feature.Circle c ->
                List.of(new SketchProfiles.Region(
                        "circle",
                        new PlanarProfile(List.of(List.of(new Segment(
                                Kind.CIRCLE, List.of(c.centerX(), c.centerY(), c.diameter() / 2), false))))));
            case Feature.Rectangle r ->
                List.of(new SketchProfiles.Region(
                        "rectangle", rectangle(r.x(), r.y(), r.x() + r.width(), r.y() + r.height())));
        };
    }

    static Axis localAxis(Axis axis, Transform placement, boolean project) {
        var frame = placement.inverse();
        var o = axis.origin();
        var d = axis.direction();
        var m = frame.matrix();
        var local = new Axis(
                vector(frame.apply(o.x(), o.y(), o.z()), 0),
                new Vector(
                        m[0] * d.x() + m[1] * d.y() + m[2] * d.z(),
                        m[4] * d.x() + m[5] * d.y() + m[6] * d.z(),
                        m[8] * d.x() + m[9] * d.y() + m[10] * d.z()));
        return project ? project(local, new Vector(0, 0, 0), new Vector(0, 0, 1)) : local;
    }

    static Solid revolveFace(Solid faceBody, Input face, Axis axis, BodyRevolution revolution) {
        if (revolution.projectAxis()) {
            double[] data = faceBody.constructionInput(0, face.index(), .5);
            if (data[0] != 1) throw new GeometryException("geometry.revolve.title", "geometry.revolve.planarFace");
            axis = project(axis, vector(data, 1), vector(data, 4));
        }
        return faceBody.revolveFace(face.index(), axis, revolution.startAngle(), revolution.sweepAngle());
    }

    private static Axis project(Axis axis, Vector planeOrigin, Vector normal) {
        var direction = axis.direction().minus(normal.times(axis.direction().dot(normal)));
        if (direction.length() < 1e-9) {
            throw new GeometryException("geometry.revolve.title", GeometryException.REVOLUTION_ZERO_VOLUME);
        }
        var origin = axis.origin()
                .minus(normal.times(axis.origin().minus(planeOrigin).dot(normal)));
        return new Axis(origin, direction);
    }

    private static PlanarProfile rectangle(double x0, double y0, double x1, double y1) {
        return new PlanarProfile(List.of(List.of(
                segment(x0, y0, x1, y0), segment(x1, y0, x1, y1), segment(x1, y1, x0, y1), segment(x0, y1, x0, y0))));
    }

    private static Segment segment(double x0, double y0, double x1, double y1) {
        return new Segment(Kind.LINE, List.of(x0, y0, x1, y1), false);
    }

    private static Vector vector(double[] coordinates, int offset) {
        return new Vector(coordinates[offset], coordinates[offset + 1], coordinates[offset + 2]);
    }
}
