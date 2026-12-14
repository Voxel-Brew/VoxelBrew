package dev.voxelbrew.engine.sketch;

import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.UuidGenerator;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Entity;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import lombok.experimental.UtilityClass;

/** Captures body edges as fixed construction geometry in the sketch plane. */
@UtilityClass
public class BodyProjection {
    private static final String PREFIX = "body-projection-";

    public static boolean reference(String id) {
        return id.startsWith(PREFIX);
    }

    public static List<Entity> edges(
            Transform sketchFrame, double[] samples, Collection<Entity> existing, UuidGenerator ids) {
        var local = sketchFrame.inverse();
        var edges = new LinkedHashMap<Integer, List<Vec>>();
        for (int i = 0; i < samples.length; i += 4) {
            var point = local.apply(samples[i + 1], samples[i + 2], samples[i + 3]);
            edges.computeIfAbsent((int) samples[i], ignored -> new ArrayList<>())
                    .add(new Vec(point[0], point[1]));
        }
        var curves = edges.values().stream()
                .map(FaceProjection::curve)
                .filter(Objects::nonNull)
                .toList();
        return SketchProjection.fixed(curves, existing, ids, PREFIX);
    }
}
