package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.engine.geometry.GeometryException;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;
import lombok.NonNull;

/** Persistent references and angular limits of a solid revolution, in degrees. */
public record BodyRevolution(
        @NonNull Source source,
        @NonNull Axis axis,
        boolean projectAxis,
        @NonNull Extent extent,
        double angle,
        double oppositeAngle,
        @NonNull Operation operation,
        List<Feature.BodyRef> targets) {
    private static final String PROVIDER = "dev.voxelbrew";
    private static final String TYPE = "body-revolution";

    public sealed interface Source permits SketchProfile, PlanarFace {}

    public record SketchProfile(@NonNull Feature.ProfileRef profile) implements Source {
        public SketchProfile {}
    }

    public record PlanarFace(@NonNull Input input) implements Source {
        public PlanarFace {
            if (input.selection() != Selection.FACE) throw new IllegalArgumentException("Select a planar face");
        }
    }

    public sealed interface Axis permits SketchLine, AxisReference {}

    public record SketchLine(
            @NonNull String sketchId, @NonNull String entityId) implements Axis {
        public SketchLine {}
    }

    public record AxisReference(@NonNull Input input) implements Axis {
        public AxisReference {
            switch (input.selection()) {
                case ORIGIN_AXIS, DATUM, EDGE, FACE -> {}
                default -> throw new IllegalArgumentException("Select an axis, straight edge or cylindrical face");
            }
        }
    }

    public enum Extent {
        FULL,
        ONE_SIDE,
        TWO_SIDES,
        SYMMETRIC
    }

    public enum Operation {
        NEW_BODY,
        JOIN,
        CUT,
        INTERSECT
    }

    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && PROVIDER.equals(custom.providerId())
                && TYPE.equals(custom.type());
    }

    public static BodyRevolution from(Feature feature) {
        if (!matches(feature) || ((Feature.Custom) feature).payloadVersion() != 1) {
            throw new IllegalArgumentException("Unsupported body revolution");
        }
        try {
            var data = DocumentProto.BodyRevolution.parseFrom(((Feature.Custom) feature).payload());
            Source source = switch (data.getSourceCase()) {
                case PROFILE ->
                    new SketchProfile(new Feature.ProfileRef(
                            data.getProfile().getSketchId(), data.getProfile().getProfileId()));
                case FACE -> new PlanarFace(input(data.getFace()));
                case SOURCE_NOT_SET -> throw new IllegalArgumentException("Missing revolution profile");
            };
            Axis axis = switch (data.getAxisCase()) {
                case AXIS_REFERENCE -> new AxisReference(input(data.getAxisReference()));
                case SKETCH_LINE ->
                    new SketchLine(
                            data.getSketchLine().getSketchId(),
                            data.getSketchLine().getProfileId());
                case AXIS_NOT_SET -> throw new IllegalArgumentException("Missing revolution axis");
            };
            return new BodyRevolution(
                    source,
                    axis,
                    data.getProjectAxis(),
                    Extent.valueOf(data.getExtent()),
                    data.getAngle(),
                    data.getOppositeAngle(),
                    Operation.valueOf(data.getOperation()),
                    data.getTargetsList().stream()
                            .map(ref -> new Feature.BodyRef(ref.getFeatureId(), ref.getOutputName()))
                            .toList());
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid body revolution", failure);
        }
    }

    private static Input input(DocumentProto.ConstructionInput input) {
        return new Input(
                Selection.valueOf(input.getSelection()),
                input.getSource(),
                input.getOutput(),
                input.getIndex(),
                new Vector(input.getX(), input.getY(), input.getZ()));
    }

    private static DocumentProto.ConstructionInput.Builder input(Input input) {
        return DocumentProto.ConstructionInput.newBuilder()
                .setSelection(input.selection().name())
                .setSource(input.source())
                .setOutput(input.output())
                .setIndex(input.index())
                .setX(input.position().x())
                .setY(input.position().y())
                .setZ(input.position().z());
    }

    public BodyRevolution {
        targets = List.copyOf(targets);
        if (targets.stream().distinct().count() != targets.size()
                || switch (operation) {
                    case NEW_BODY -> !targets.isEmpty();
                    case JOIN -> targets.size() != 1;
                    case CUT, INTERSECT -> targets.isEmpty();
                }) {
            throw new IllegalArgumentException("Select the target bodies for this revolution operation");
        }
        if (!Double.isFinite(angle)
                || !Double.isFinite(oppositeAngle)
                || switch (extent) {
                    case FULL -> angle != 0 || oppositeAngle != 0;
                    case ONE_SIDE -> angle == 0 || Math.abs(angle) > 360 || oppositeAngle != 0;
                    case TWO_SIDES -> angle <= 0 || oppositeAngle <= 0 || angle + oppositeAngle > 360;
                    case SYMMETRIC -> angle <= 0 || angle > 360 || oppositeAngle != 0;
                }) {
            throw new GeometryException("geometry.revolve.title", "geometry.revolve.angle");
        }
    }

    public Feature feature(String id) {
        var data = DocumentProto.BodyRevolution.newBuilder()
                .setProjectAxis(projectAxis)
                .setExtent(extent.name())
                .setAngle(angle)
                .setOppositeAngle(oppositeAngle)
                .setOperation(operation.name());
        switch (source) {
            case SketchProfile sketch ->
                data.setProfile(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId(sketch.profile().sketchId())
                        .setProfileId(sketch.profile().profileId()));
            case PlanarFace face -> data.setFace(input(face.input()));
        }
        switch (axis) {
            case SketchLine line ->
                data.setSketchLine(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId(line.sketchId())
                        .setProfileId(line.entityId()));
            case AxisReference reference -> data.setAxisReference(input(reference.input()));
        }
        targets.forEach(ref -> data.addTargets(
                DocumentProto.BodyRef.newBuilder().setFeatureId(ref.featureId()).setOutputName(ref.outputName())));
        return new Feature.Custom(id, PROVIDER, TYPE, 1, data.build().toByteArray());
    }

    double startAngle() {
        return switch (extent) {
            case TWO_SIDES -> -oppositeAngle;
            case SYMMETRIC -> -angle / 2;
            default -> 0;
        };
    }

    double sweepAngle() {
        return switch (extent) {
            case FULL -> 360;
            case TWO_SIDES -> angle + oppositeAngle;
            default -> angle;
        };
    }
}
