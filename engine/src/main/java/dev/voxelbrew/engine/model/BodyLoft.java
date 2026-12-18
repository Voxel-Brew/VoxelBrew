package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarFace;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.HashSet;
import java.util.List;
import lombok.NonNull;

/** Persistent, ordered cross sections for a solid loft. */
public record BodyLoft(
        List<Section> sections, @NonNull Operation operation, List<Feature.BodyRef> targets, boolean mergeEdges) {
    public static final int MAX_SECTIONS = 64;

    public enum Operation {
        NEW_BODY,
        JOIN,
        CUT,
        INTERSECT
    }

    public sealed interface Section {}

    public record SketchSection(@NonNull Feature.ProfileRef profile) implements Section {}

    public record FaceSection(@NonNull ExtrusionStart.BodyFace face) implements Section {
        public static FaceSection attach(Feature.BodyRef body, List<PlanarFace> faces, int faceIndex) {
            var section = new FaceSection(ExtrusionStart.BodyFace.attach(body, faces, faceIndex));
            section.resolve(faces);
            return section;
        }

        int resolve(List<PlanarFace> faces) {
            var origin = face.resolve(faces).frame().apply(0, 0, 0);
            double offset = face.nx() * origin[0] + face.ny() * origin[1] + face.nz() * origin[2];
            var matches = faces.stream()
                    .filter(f ->
                            Math.abs(f.nx() - face.nx()) + Math.abs(f.ny() - face.ny()) + Math.abs(f.nz() - face.nz())
                                            < 1e-8
                                    && Math.abs(f.offset() - offset) <= 1e-6)
                    .toList();
            if (matches.size() != 1) {
                throw new IllegalArgumentException("The loft requires an unambiguous planar face");
            }
            return matches.getFirst().faceIndex();
        }
    }

    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("body-loft");
    }

    public static BodyLoft from(Feature feature) {
        if (!(feature instanceof Feature.Custom custom) || !matches(custom) || custom.payloadVersion() != 1) {
            throw new IllegalArgumentException("Unsupported body loft");
        }
        try {
            var data = DocumentProto.BodyLoft.parseFrom(custom.payload());
            List<Section> sections = data.getSectionsList().stream()
                    .map(section -> switch (section.getSourceCase()) {
                        case PROFILE ->
                            (Section) new SketchSection(new Feature.ProfileRef(
                                    section.getProfile().getSketchId(),
                                    section.getProfile().getProfileId()));
                        case FACE -> new FaceSection(BodyExtrusion.decodeFace(section.getFace()));
                        case SOURCE_NOT_SET -> throw new IllegalArgumentException("Missing loft section");
                    })
                    .toList();
            return new BodyLoft(
                    sections,
                    Operation.valueOf(data.getOperation()),
                    data.getTargetsList().stream()
                            .map(t -> new Feature.BodyRef(t.getFeatureId(), t.getOutputName()))
                            .toList(),
                    data.getMergeEdges());
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid body loft", failure);
        }
    }

    static PlanarProfile planarProfile(Feature.Sketch sketch, Feature.ProfileRef ref) {
        return switch (sketch.profile()) {
            case Feature.Rectangle r -> {
                double x = r.x(), y = r.y(), right = x + r.width(), top = y + r.height();
                yield new PlanarProfile(List.of(List.of(
                        line(x, y, right, y),
                        line(right, y, right, top),
                        line(right, top, x, top),
                        line(x, top, x, y))));
            }
            case Feature.Circle c ->
                new PlanarProfile(List.of(List.of(new PlanarProfile.Segment(
                        PlanarProfile.Kind.CIRCLE, List.of(c.centerX(), c.centerY(), c.diameter() / 2), false))));
            case Feature.Constrained ignored -> {
                var regions = SketchProfiles.referencedRegions(sketch, ref.profileId());
                if (regions.size() != 1) {
                    throw new IllegalArgumentException("Each loft section must contain one connected region");
                }
                yield regions.getFirst().profile();
            }
        };
    }

    private static PlanarProfile.Segment line(double x1, double y1, double x2, double y2) {
        return new PlanarProfile.Segment(PlanarProfile.Kind.LINE, List.of(x1, y1, x2, y2), false);
    }

    public BodyLoft {
        sections = List.copyOf(sections);
        targets = List.copyOf(targets);
        if (sections.size() < 2
                || sections.size() > MAX_SECTIONS
                || new HashSet<>(sections).size() != sections.size()) {
            throw new IllegalArgumentException("Choose between 2 and 64 different loft sections");
        }
        if ((operation == Operation.NEW_BODY) != targets.isEmpty()
                || new HashSet<>(targets).size() != targets.size()
                || (operation == Operation.JOIN && targets.size() != 1)) {
            throw new IllegalArgumentException("Choose valid target bodies for the loft operation");
        }
    }

    public Feature feature(String id) {
        var data = DocumentProto.BodyLoft.newBuilder()
                .setOperation(operation.name())
                .setMergeEdges(mergeEdges);
        for (var section : sections) {
            var input = DocumentProto.BodyLoft.Section.newBuilder();
            switch (section) {
                case SketchSection s ->
                    input.setProfile(DocumentProto.ProfileRef.newBuilder()
                            .setSketchId(s.profile().sketchId())
                            .setProfileId(s.profile().profileId()));
                case FaceSection f -> input.setFace(BodyExtrusion.encodeFace(f.face()));
            }
            data.addSections(input);
        }
        targets.forEach(target -> data.addTargets(CutTargets.encode(target)));
        return new Feature.Custom(
                id, "dev.voxelbrew", "body-loft", 1, data.build().toByteArray());
    }
}
