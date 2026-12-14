package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import lombok.NonNull;

/** The start of a sweep along the sketch normal. Offsets are signed millimeters. */
public sealed interface ExtrusionStart {
    enum Sketch implements ExtrusionStart {
        PLANE
    }

    record Offset(double millimeters) implements ExtrusionStart {
        public Offset {
            if (!Double.isFinite(millimeters)) throw new IllegalArgumentException("Start offset must be finite");
        }
    }

    record Plane(@NonNull Source source, @NonNull String id) implements ExtrusionStart {
        public enum Source {
            ORIGIN,
            CONSTRUCTION,
            SKETCH
        }

        public Plane {
            if (source == Source.ORIGIN) Feature.Plane.origin(id);
            else dev.voxelbrew.api.model.CadDocument.identifier(id, "start plane reference");
        }
    }

    static boolean parallel(Feature.Plane sketch, Feature.Plane target) {
        var a = sketch.frame().matrix();
        var b = target.frame().matrix();
        return Math.abs(a[0] * b[2] + a[4] * b[6] + a[8] * b[10]) <= 1e-8
                && Math.abs(a[1] * b[2] + a[5] * b[6] + a[9] * b[10]) <= 1e-8;
    }

    static double planeOffset(Feature.Plane sketch, Feature.Plane target) {
        if (!parallel(sketch, target)) {
            throw new IllegalArgumentException("The start plane must be parallel to the sketch plane");
        }
        var a = sketch.frame().matrix();
        var b = target.placement().matrix();
        return a[2] * (b[3] - a[3]) + a[6] * (b[7] - a[7]) + a[10] * (b[11] - a[11]);
    }
}
