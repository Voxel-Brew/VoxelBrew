package dev.voxelbrew.engine.model;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;
import lombok.NonNull;

/** Adds material from an open sketch profile to an existing solid. */
public record Rib(
        @NonNull Feature.ProfileRef profile,
        @NonNull Feature.BodyRef target,
        double thickness,
        @NonNull ThicknessDirection thicknessDirection,
        boolean reversed,
        Double depth) {
    public enum ThicknessDirection {
        SYMMETRIC,
        FROM_TOP,
        FROM_BOTTOM
    }

    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("rib");
    }

    public static Rib from(Feature feature) {
        if (!(feature instanceof Feature.Custom custom) || !matches(custom) || custom.payloadVersion() != 1) {
            throw new IllegalArgumentException("Unsupported rib");
        }
        try {
            var data = DocumentProto.Rib.parseFrom(custom.payload());
            var direction = switch (data.getThicknessDirection()) {
                case SYMMETRIC -> ThicknessDirection.SYMMETRIC;
                case FROM_TOP -> ThicknessDirection.FROM_TOP;
                case FROM_BOTTOM -> ThicknessDirection.FROM_BOTTOM;
                case UNRECOGNIZED -> throw new IllegalArgumentException("Unknown rib thickness direction");
            };
            return new Rib(
                    new Feature.ProfileRef(
                            data.getProfile().getSketchId(), data.getProfile().getProfileId()),
                    new Feature.BodyRef(
                            data.getTarget().getFeatureId(), data.getTarget().getOutputName()),
                    data.getThickness(),
                    direction,
                    data.getReversed(),
                    data.hasDepth() ? data.getDepth() : null);
        } catch (InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid rib", failure);
        }
    }

    private static void positive(String name, double value) {
        if (!Double.isFinite(value) || value < 1e-6) {
            throw new IllegalArgumentException("Rib " + name + " must be finite and at least 0.000001 mm");
        }
    }

    public Rib {
        CadDocument.identifier(profile.sketchId(), "rib sketch ID");
        CadDocument.identifier(profile.profileId(), "rib profile ID");
        CutTargets.validate(List.of(target));
        positive("thickness", thickness);
        if (depth != null) positive("depth", depth);
    }

    public double thicknessOffset() {
        return switch (thicknessDirection) {
            case SYMMETRIC -> -thickness / 2;
            case FROM_TOP -> -thickness;
            case FROM_BOTTOM -> 0;
        };
    }

    public Feature feature(String id) {
        var data = DocumentProto.Rib.newBuilder()
                .setProfile(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId(profile.sketchId())
                        .setProfileId(profile.profileId()))
                .setTarget(CutTargets.encode(target))
                .setThickness(thickness)
                .setThicknessDirection(DocumentProto.Rib.ThicknessDirection.valueOf(thicknessDirection.name()))
                .setReversed(reversed);
        if (depth != null) data.setDepth(depth);
        return new Feature.Custom(id, "dev.voxelbrew", "rib", 1, data.build().toByteArray());
    }
}
