package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.ModelException;

/** Shared edit-time and replay-time validation. Broken references are diagnosed by replay. */
final class FeatureValidation {
    static void validate(Feature feature) {
        if (feature instanceof Feature.Sketch sketch) {
            validateSketch(sketch);
        } else if (CutTargets.through(feature)) {
            CutTargets.throughTargets(feature);
        } else if (feature instanceof Feature.Custom custom) {
            validateCustom(custom);
        } else if (feature instanceof Feature.Extrude extrusion) {
            validateExtrusion(extrusion);
        } else if (feature instanceof Feature.EdgeFinish finish) {
            validateFinish(finish);
        } else if (feature instanceof Feature.Shell shell) {
            validateShell(shell);
        } else if (feature instanceof Feature.SplitBody split) {
            validateSplit(split);
        }
    }

    private static void validateCustom(Feature.Custom feature) {
        if (BodyExtrusion.matches(feature)) {
            validateExtrusion(BodyExtrusion.from(feature).extrusion());
        } else if (BodyRevolution.matches(feature)) {
            BodyRevolution.from(feature);
        } else if (BodyEmboss.matches(feature)) {
            BodyEmboss.from(feature);
        } else if (BodyLoft.matches(feature)) {
            BodyLoft.from(feature);
        } else if (BodyPattern.matches(feature)) {
            BodyPattern.from(feature);
        } else if (BodySweep.matches(feature)) {
            BodySweep.from(feature);
        } else if (BodyJoin.matches(feature)) {
            BodyJoin.from(feature);
        } else if (Rib.matches(feature)) {
            Rib.from(feature);
        }
    }

    private static void validateShell(Feature.Shell shell) {
        positive(shell.id(), "thickness", shell.thickness());
        if (shell.removedFace() < 0) throw new ModelException(shell.id(), "removed face must be nonnegative");
    }

    private static void validateExtrusion(Feature.Extrude extrusion) {
        finite(extrusion.id(), "distance", extrusion.distance());
        if (Math.abs(extrusion.distance()) < 1e-6) {
            throw new ModelException(extrusion.id(), "distance must have magnitude >= 0.000001 mm");
        }
    }

    private static void validateSplit(Feature.SplitBody split) {
        var plane = split.plane();
        finite(split.id(), "normalX", plane.normalX());
        finite(split.id(), "normalY", plane.normalY());
        finite(split.id(), "normalZ", plane.normalZ());
        finite(split.id(), "offset", plane.offset());
        if (Math.abs(Math.hypot(Math.hypot(plane.normalX(), plane.normalY()), plane.normalZ()) - 1) > 1e-9) {
            throw new ModelException(split.id(), "split plane normal must have unit length");
        }
    }

    private static void validateFinish(Feature.EdgeFinish finish) {
        positive(finish.id(), "size", finish.size());
        if (finish.kind() == null) throw new ModelException(finish.id(), "edge finish kind is missing");
        if (finish.edges().isEmpty()) throw new ModelException(finish.id(), "select at least one edge");
        if (finish.edges().stream().anyMatch(index -> index == null || index < 1)) {
            throw new ModelException(finish.id(), "edge indices must be positive");
        }
    }

    private static void validateSketch(Feature.Sketch sketch) {
        CadDocument.identifier(sketch.profileId(), "profile ID");
        CadDocument.identifier(sketch.plane().id(), "plane ID");
        finite(sketch.id(), "plane.offsetZ", sketch.plane().offsetZ());
        if (sketch.plane().isOrigin()
                && (sketch.plane().offsetZ() != 0
                        || sketch.plane().support() != null
                        || !sketch.plane().constructionSupport().isEmpty()
                        || !sketch.plane()
                                .frame()
                                .equals(Feature.Plane.origin(
                                                sketch.plane().id().substring(7).toUpperCase(java.util.Locale.ROOT))
                                        .frame()))) {
            throw new ModelException(sketch.id(), "Origin planes are fixed; use an offset plane ID");
        }
        if (sketch.profile() instanceof Feature.Rectangle r) {
            finite(sketch.id(), "x", r.x());
            finite(sketch.id(), "y", r.y());
            positive(sketch.id(), "width", r.width());
            positive(sketch.id(), "height", r.height());
            finite(sketch.id(), "x + width", r.x() + r.width());
            finite(sketch.id(), "y + height", r.y() + r.height());
        } else if (sketch.profile() instanceof Feature.Circle c) {
            finite(sketch.id(), "centerX", c.centerX());
            finite(sketch.id(), "centerY", c.centerY());
            positive(sketch.id(), "diameter", c.diameter());
        } else if (sketch.profile() instanceof Feature.Constrained c) {
            try {
                dev.voxelbrew.engine.sketch.SketchConstraints.requireSatisfied(c.geometry());
            } catch (IllegalArgumentException failure) {
                throw new ModelException(sketch.id(), failure.getMessage(), failure);
            }
        } else {
            throw new ModelException(sketch.id(), "profile is missing or unsupported");
        }
    }

    private static void finite(String id, String field, double value) {
        if (!Double.isFinite(value)) {
            throw new ModelException(id, field + " must be finite");
        }
    }

    private static void positive(String id, String field, double value) {
        finite(id, field, value);
        if (value < 1e-6) {
            throw new ModelException(id, field + " must be >= 0.000001 mm");
        }
    }

    private FeatureValidation() {}
}
