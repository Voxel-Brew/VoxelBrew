package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.geometry.PlanarProfile.Kind;
import dev.voxelbrew.api.model.geometry.PlanarProfile.Segment;
import dev.voxelbrew.api.model.sketch.SketchCurves;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Entity;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

@UtilityClass
class SweepProfiles {
    static List<PlanarProfile> sections(Feature.Sketch sketch, String profile) {
        return switch (sketch.profile()) {
            case Feature.Rectangle rectangle -> {
                double x = rectangle.x(), y = rectangle.y();
                double right = x + rectangle.width(), top = y + rectangle.height();
                yield List.of(new PlanarProfile(List.of(List.of(
                        line(x, y, right, y), line(right, y, right, top),
                        line(right, top, x, top), line(x, top, x, y)))));
            }
            case Feature.Circle circle ->
                List.of(new PlanarProfile(List.of(List.of(new Segment(
                        Kind.CIRCLE, List.of(circle.centerX(), circle.centerY(), circle.diameter() / 2), false)))));
            case Feature.Constrained ignored ->
                SketchProfiles.referencedRegions(sketch, profile).stream()
                        .map(SketchProfiles.Region::profile)
                        .toList();
        };
    }

    static PlanarProfile path(Feature.Sketch sketch, String seed, boolean chain) {
        if (!(sketch.profile() instanceof Feature.Constrained constrained)) {
            throw new IllegalArgumentException("Select a curve from an editable sketch");
        }
        var geometry = constrained.geometry();
        var entity = geometry.entities().stream()
                .filter(e -> e.id().equals(seed) && isPath(e))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Sweep curve no longer exists"));
        var groups = new ArrayList<List<Segment>>();
        groups.add(SketchCurves.segments(entity, false));
        if (chain && !entity.loop()) {
            for (var candidate : geometry.entities()) {
                if (!candidate.id().equals(seed) && isPath(candidate) && !candidate.loop()) {
                    groups.add(SketchCurves.segments(candidate, false));
                }
            }
        }
        return new PlanarProfile(groups);
    }

    private static boolean isPath(Entity entity) {
        return !entity.construction()
                && switch (entity.kind()) {
                    case POINT, TEXT -> false;
                    default -> true;
                };
    }

    private static Segment line(double x, double y, double a, double b) {
        return new Segment(Kind.LINE, List.of(x, y, a, b), false);
    }
}
