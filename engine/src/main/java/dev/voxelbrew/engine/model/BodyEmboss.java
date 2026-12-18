package dev.voxelbrew.engine.model;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;
import lombok.NonNull;

/** A signed surface relief. Positive depth adds material and negative depth removes it. */
public record BodyEmboss(
        @NonNull Feature.ProfileRef profile,
        @NonNull Feature.BodyRef target,
        List<EmbossFace> faces,
        double depth,
        double horizontal,
        double vertical,
        double angle,
        boolean flipNormal,
        boolean tangentChain) {
    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("body-emboss");
    }

    public static BodyEmboss from(Feature feature) {
        if (!(feature instanceof Feature.Custom custom)
                || !matches(custom)
                || custom.payloadVersion() < 1
                || custom.payloadVersion() > 2) {
            throw new IllegalArgumentException("Expected a supported emboss feature");
        }
        try {
            var data = DocumentProto.BodyEmboss.parseFrom(custom.payload());
            if (!data.hasProfile() || !data.hasTarget()) throw new IllegalArgumentException("Missing emboss inputs");
            return new BodyEmboss(
                    new Feature.ProfileRef(
                            data.getProfile().getSketchId(), data.getProfile().getProfileId()),
                    new Feature.BodyRef(
                            data.getTarget().getFeatureId(), data.getTarget().getOutputName()),
                    decodeFaces(data, custom.payloadVersion()),
                    data.getDepth(),
                    data.getHorizontal(),
                    data.getVertical(),
                    data.getAngle(),
                    data.getFlipNormal(),
                    data.getTangentChain());
        } catch (InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid emboss feature", failure);
        }
    }

    private static List<EmbossFace> decodeFaces(DocumentProto.BodyEmboss data, int version) {
        if (version == 1) {
            return data.getFacesList().stream()
                    .<EmbossFace>map(EmbossFace.Legacy::new)
                    .toList();
        }
        return data.getSupportsList().stream().map(EmbossFace::decode).toList();
    }

    public BodyEmboss {
        faces = List.copyOf(faces.stream().distinct().toList());
        if (faces.isEmpty()) throw new IllegalArgumentException("Select at least one face");
        boolean legacy = faces.getFirst() instanceof EmbossFace.Legacy;
        if (faces.stream().anyMatch(face -> legacy != (face instanceof EmbossFace.Legacy))) {
            throw new IllegalArgumentException("Cannot mix legacy indices and emboss face supports");
        }
        if (!Double.isFinite(depth) || Math.abs(depth) < 1e-6) {
            throw new IllegalArgumentException("Emboss depth must have magnitude >= 0.000001 mm");
        }
        if (!Double.isFinite(horizontal) || !Double.isFinite(vertical) || !Double.isFinite(angle)) {
            throw new IllegalArgumentException("Emboss alignment must be finite");
        }
    }

    public Feature feature(String id) {
        var data = DocumentProto.BodyEmboss.newBuilder()
                .setProfile(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId(profile.sketchId())
                        .setProfileId(profile.profileId()))
                .setTarget(CutTargets.encode(target))
                .setDepth(depth)
                .setHorizontal(horizontal)
                .setVertical(vertical)
                .setAngle(angle)
                .setFlipNormal(flipNormal)
                .setTangentChain(tangentChain);
        boolean legacy = faces.getFirst() instanceof EmbossFace.Legacy;
        if (legacy) {
            faces.forEach(face -> data.addFaces(((EmbossFace.Legacy) face).index()));
        } else {
            faces.forEach(face -> data.addSupports(face.encode()));
        }
        return new Feature.Custom(
                id, "dev.voxelbrew", "body-emboss", legacy ? 1 : 2, data.build().toByteArray());
    }

    int[] resolveFaces(Solid input) {
        var planar = input.planarFaces();
        var cylindrical = input.cylindricalFaces();
        return faces.stream()
                .mapToInt(face -> face.resolve(planar, cylindrical))
                .toArray();
    }
}
