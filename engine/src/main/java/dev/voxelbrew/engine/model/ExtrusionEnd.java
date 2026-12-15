package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.engine.geometry.Solid;
import java.util.function.DoubleFunction;

/** End plane in sketch coordinates, oriented so the normal points towards positive local Z. */
public record ExtrusionEnd(double nx, double ny, double nz, double offset) {
    public static boolean reachable(Feature.Plane sketch, Feature.Plane target) {
        return Math.abs(sketch.frame().inverse().compose(target.frame()).matrix()[10]) > 1e-8;
    }

    public static ExtrusionEnd relativeTo(Feature.Plane sketch, Feature.Plane target) {
        var m = sketch.frame().inverse().compose(target.placement()).matrix();
        if (Math.abs(m[10]) <= 1e-8) {
            throw new IllegalArgumentException("The end plane is parallel to the extrusion direction");
        }
        double sign = Math.copySign(1, m[10]);
        return new ExtrusionEnd(
                sign * m[2], sign * m[6], sign * m[10], sign * (m[2] * m[3] + m[6] * m[7] + m[10] * m[11]));
    }

    public double distanceAt(double x, double y, double start) {
        return (offset - nx * x - ny * y) / nz - start;
    }

    Solid sweep(double start, DoubleFunction<Solid> prism) {
        double slope = Math.hypot(nx, ny);
        if (slope < 1e-12) {
            double distance = distanceAt(0, 0, start);
            if (Math.abs(distance) < 1e-8) {
                throw new IllegalArgumentException("Extrusion start and end must be different");
            }
            return prism.apply(distance);
        }

        // Align X with the projected normal. Exact OCCT bounds then include curve extrema
        // without relying on tessellation or on the corners of a loose bounding box.
        double x = nx / slope, y = ny / slope;
        var rotation = new Transform(x, y, 0, 0, -y, x, 0, 0, 0, 0, 1, 0);
        double low;
        double high;
        try (var probe = prism.apply(1);
                var aligned = probe.transformed(rotation)) {
            var bounds = aligned.bounds();
            low = (offset - slope * bounds.maxX()) / nz - start;
            high = (offset - slope * bounds.minX()) / nz - start;
        }
        if (low < -1e-7 && high > 1e-7) {
            throw new IllegalArgumentException("The end plane crosses the starting profile");
        }
        boolean forward = high > -low;
        // Extend beyond the farthest intersection so no part of the tool cap survives.
        try (var tool = prism.apply(forward ? high + 1 : low - 1)) {
            var parts = tool.split(nx, ny, nz, offset);
            if (forward) {
                parts.positive().close();
                return parts.negative();
            }
            parts.negative().close();
            return parts.positive();
        }
    }
}
