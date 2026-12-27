package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.geometry.PlanarProfile.Segment;
import dev.voxelbrew.api.model.sketch.SketchCurves;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Entity;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

@UtilityClass
class SweepProfiles {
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
}
