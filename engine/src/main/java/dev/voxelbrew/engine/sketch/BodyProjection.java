package dev.voxelbrew.engine.sketch;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Entity;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import lombok.experimental.UtilityClass;

/** Projects earlier body outputs as fixed construction geometry in the sketch plane. */
@UtilityClass
public class BodyProjection {
    private static final String PREFIX = "body-projection-";
    private static final String LINKED = PREFIX + "linked-";

    public static boolean reference(String id) {
        return id.startsWith(PREFIX);
    }

    public static List<Entity> edges(
            Feature.BodyRef source, Transform sketchFrame, double[] samples, Collection<Entity> existing) {
        var known = new ArrayList<>(existing);
        var result = new ArrayList<Entity>();
        for (var edge : projected(sourceKey(source), sketchFrame, samples).values()) {
            if (known.stream()
                    .noneMatch(other -> other.id().equals(edge.id()) || FaceProjection.sameCurve(other, edge))) {
                known.add(edge);
                result.add(edge);
            }
        }
        return List.copyOf(result);
    }

    public static SketchGeometry refresh(
            SketchGeometry geometry,
            Transform sketchFrame,
            Collection<Feature.BodyRef> outputs,
            Function<Feature.BodyRef, double[]> samples) {
        if (geometry.entities().stream().noneMatch(edge -> edge.id().startsWith(LINKED))) return geometry;
        var sources = new HashMap<String, Feature.BodyRef>();
        outputs.forEach(output -> sources.put(sourceKey(output), output));
        var projections = new HashMap<String, Map<String, Entity>>();
        var entities = new ArrayList<Entity>();
        for (var saved : geometry.entities()) {
            if (!saved.id().startsWith(LINKED)) {
                entities.add(saved);
                continue;
            }
            String key = saved.id().split("\\.", 2)[0];
            var source = sources.get(key);
            if (source == null) throw new IllegalArgumentException("Projected body output is missing: " + saved.id());
            var replacement = projections
                    .computeIfAbsent(key, id -> projected(id, sketchFrame, samples.apply(source)))
                    .get(saved.id());
            if (replacement == null || replacement.kind() != saved.kind()) {
                throw new IllegalArgumentException("Projected body edge has changed or is missing: " + source);
            }
            entities.add(replacement);
        }
        return entities.equals(geometry.entities()) ? geometry : geometry.withEntities(entities);
    }

    private static String sourceKey(Feature.BodyRef source) {
        // Encode the whole output reference within the persisted entity ID length limit.
        var key = source.featureId() + "\0" + source.outputName();
        return LINKED + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, Entity> projected(String key, Transform sketchFrame, double[] samples) {
        var local = sketchFrame.inverse();
        var edges = new LinkedHashMap<Integer, List<Vec>>();
        for (int i = 0; i < samples.length; i += 4) {
            var point = local.apply(samples[i + 1], samples[i + 2], samples[i + 3]);
            edges.computeIfAbsent((int) samples[i], ignored -> new ArrayList<>())
                    .add(new Vec(point[0], point[1]));
        }
        // Keep the native edge ordinal before coalescing overlaps. Include the number of sampled
        // edges so a changed count cannot silently retarget an ordinal.
        var projected = new LinkedHashMap<String, Entity>();
        edges.forEach((index, points) -> {
            var curve = FaceProjection.curve(points);
            if (curve != null) {
                String id = key + "." + edges.size() + "." + index;
                projected.put(
                        id, new Entity(id, curve.kind(), curve.values(), true, curve.degree(), curve.closed(), null));
            }
        });
        return projected;
    }
}
