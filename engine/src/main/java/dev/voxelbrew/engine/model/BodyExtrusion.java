package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;

/** Editable extrusion and optional boolean target, using the released model API's feature envelope. */
public record BodyExtrusion(
        Feature.Extrude extrusion,
        Operation operation,
        Feature.BodyRef target,
        java.util.List<Feature.BodyRef> additionalTargets,
        @lombok.NonNull ExtrusionStart start,
        ExtrusionStart.Reference end) {
    public enum Operation {
        NEW_BODY,
        JOIN,
        CUT
    }

    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Extrude || encoded(feature);
    }

    public static boolean modifiesBody(Feature feature) {
        return encoded(feature) && from(feature).operation() != Operation.NEW_BODY;
    }

    private static boolean encoded(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("body-extrusion");
    }

    public static BodyExtrusion from(Feature feature) {
        if (feature instanceof Feature.Extrude e) return new BodyExtrusion(e, Operation.NEW_BODY, null);
        if (!encoded(feature)) throw new IllegalArgumentException("Expected an extrusion");
        var custom = (Feature.Custom) feature;
        if (custom.payloadVersion() < 1 || custom.payloadVersion() > 5) {
            throw new IllegalArgumentException("Unsupported body extrusion version");
        }
        try {
            var data = DocumentProto.BodyExtrusion.parseFrom(custom.payload());
            var profile = data.getExtrusion().getProfile();
            var start = switch (data.getStartCase()) {
                case START_OFFSET -> new ExtrusionStart.Offset(data.getStartOffset());
                case ORIGIN_PLANE ->
                    new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.ORIGIN, data.getOriginPlane());
                case CONSTRUCTION_PLANE ->
                    new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, data.getConstructionPlane());
                case SKETCH_PLANE ->
                    new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.SKETCH, data.getSketchPlane());
                case BODY_FACE -> decodeFace(data.getBodyFace());
                case START_NOT_SET -> ExtrusionStart.Sketch.PLANE;
            };
            ExtrusionStart.Reference end = switch (data.getEndCase()) {
                case END_ORIGIN -> new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.ORIGIN, data.getEndOrigin());
                case END_CONSTRUCTION ->
                    new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, data.getEndConstruction());
                case END_SKETCH -> new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.SKETCH, data.getEndSketch());
                case END_FACE -> decodeFace(data.getEndFace());
                case END_NOT_SET -> null;
            };
            boolean newBody = custom.payloadVersion() >= 3 && !data.hasTarget();
            Operation operation = data.getSubtract() ? Operation.CUT : Operation.JOIN;
            return new BodyExtrusion(
                    new Feature.Extrude(
                            feature.id(),
                            new Feature.ProfileRef(profile.getSketchId(), profile.getProfileId()),
                            data.getExtrusion().getDistance()),
                    newBody ? Operation.NEW_BODY : operation,
                    newBody
                            ? null
                            : new Feature.BodyRef(
                                    data.getTarget().getFeatureId(),
                                    data.getTarget().getOutputName()),
                    data.getAdditionalTargetsList().stream()
                            .map(ref -> new Feature.BodyRef(ref.getFeatureId(), ref.getOutputName()))
                            .toList(),
                    start,
                    end);
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid body extrusion", failure);
        }
    }

    private static ExtrusionStart.BodyFace decodeFace(DocumentProto.FaceSupport face) {
        return new ExtrusionStart.BodyFace(
                new Feature.BodyRef(
                        face.getBody().getFeatureId(), face.getBody().getOutputName()),
                face.getNormalX(),
                face.getNormalY(),
                face.getNormalZ(),
                face.getRank(),
                face.getCount());
    }

    private static DocumentProto.FaceSupport encodeFace(ExtrusionStart.BodyFace face) {
        return DocumentProto.FaceSupport.newBuilder()
                .setBody(CutTargets.encode(face.body()))
                .setNormalX(face.nx())
                .setNormalY(face.ny())
                .setNormalZ(face.nz())
                .setRank(face.rank())
                .setCount(face.count())
                .build();
    }

    public BodyExtrusion(Feature.Extrude extrusion, Operation operation, Feature.BodyRef target) {
        this(extrusion, operation, target, java.util.List.of());
    }

    public BodyExtrusion(
            Feature.Extrude extrusion,
            Operation operation,
            Feature.BodyRef target,
            java.util.List<Feature.BodyRef> additionalTargets) {
        this(extrusion, operation, target, additionalTargets, ExtrusionStart.Sketch.PLANE);
    }

    public BodyExtrusion(
            Feature.Extrude extrusion,
            Operation operation,
            Feature.BodyRef target,
            java.util.List<Feature.BodyRef> additionalTargets,
            ExtrusionStart start) {
        this(extrusion, operation, target, additionalTargets, start, null);
    }

    public BodyExtrusion {
        additionalTargets = java.util.List.copyOf(additionalTargets);
        if (!additionalTargets.isEmpty() && operation != Operation.CUT) {
            throw new IllegalArgumentException("Only cuts accept multiple target bodies");
        }
        java.util.Objects.requireNonNull(extrusion);
        java.util.Objects.requireNonNull(operation);
        if (operation == Operation.NEW_BODY) {
            if (target != null) throw new IllegalArgumentException("New body extrusion cannot have a target");
        } else {
            if (target == null) throw new IllegalArgumentException("Select a target body");
            CutTargets.validate(
                    java.util.stream.Stream.concat(java.util.stream.Stream.of(target), additionalTargets.stream())
                            .toList());
        }
    }

    public Feature feature() {
        if (end == null && operation == Operation.NEW_BODY && start == ExtrusionStart.Sketch.PLANE) return extrusion;
        var ref = extrusion.profile();
        var data = DocumentProto.BodyExtrusion.newBuilder()
                .setExtrusion(DocumentProto.Extrude.newBuilder()
                        .setProfile(DocumentProto.ProfileRef.newBuilder()
                                .setSketchId(ref.sketchId())
                                .setProfileId(ref.profileId()))
                        .setDistance(extrusion.distance()))
                .setSubtract(operation == Operation.CUT)
                .addAllAdditionalTargets(
                        additionalTargets.stream().map(CutTargets::encode).toList());
        if (target != null) data.setTarget(CutTargets.encode(target));
        switch (start) {
            case ExtrusionStart.Sketch ignored -> {}
            case ExtrusionStart.Offset offset -> data.setStartOffset(offset.millimeters());
            case ExtrusionStart.BodyFace face -> data.setBodyFace(encodeFace(face));
            case ExtrusionStart.Plane plane -> {
                switch (plane.source()) {
                    case ORIGIN -> data.setOriginPlane(plane.id());
                    case CONSTRUCTION -> data.setConstructionPlane(plane.id());
                    case SKETCH -> data.setSketchPlane(plane.id());
                }
            }
        }
        int version = switch (start) {
            case ExtrusionStart.Sketch ignored -> additionalTargets.isEmpty() ? 1 : 2;
            case ExtrusionStart.BodyFace ignored -> 4;
            case ExtrusionStart.Offset ignored -> 3;
            case ExtrusionStart.Plane ignored -> 3;
        };
        if (end != null) {
            version = 5;
            switch (end) {
                case ExtrusionStart.BodyFace face -> data.setEndFace(encodeFace(face));
                case ExtrusionStart.Plane plane -> {
                    switch (plane.source()) {
                        case ORIGIN -> data.setEndOrigin(plane.id());
                        case CONSTRUCTION -> data.setEndConstruction(plane.id());
                        case SKETCH -> data.setEndSketch(plane.id());
                    }
                }
            }
        }
        return new Feature.Custom(
                extrusion.id(),
                "dev.voxelbrew",
                "body-extrusion",
                version,
                data.build().toByteArray());
    }

    public Feature withDistance(double value) {
        return new BodyExtrusion(
                        new Feature.Extrude(extrusion.id(), extrusion.profile(), value),
                        operation,
                        target,
                        additionalTargets,
                        start)
                .feature();
    }

    public Feature withStart(ExtrusionStart value) {
        return new BodyExtrusion(extrusion, operation, target, additionalTargets, value, end).feature();
    }

    public java.util.List<Feature.BodyRef> targets() {
        if (target == null) return java.util.List.of();
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(target), additionalTargets.stream())
                .toList();
    }
}
