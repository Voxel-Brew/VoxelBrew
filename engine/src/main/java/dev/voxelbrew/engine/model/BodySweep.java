package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.ArrayList;
import java.util.List;
import lombok.NonNull;

/** Persistent section, spine and optional guide of a sweep. Distances are fractions of arc length. */
public record BodySweep(
        @NonNull Section section,
        @NonNull Path path,
        Guide guide,
        @NonNull Settings settings,
        @NonNull Operation operation,
        List<Feature.BodyRef> targets) {
    public static final double TAPER_LIMIT = 90;
    public static final double TWIST_LIMIT = 3600;

    public enum Operation {
        NEW_BODY,
        JOIN,
        CUT,
        INTERSECT,
        NEW_COMPONENT;

        public boolean createsBody() {
            return this == NEW_BODY || this == NEW_COMPONENT;
        }
    }

    public enum Orientation {
        PERPENDICULAR,
        PARALLEL,
        ALIGNED
    }

    public sealed interface Axis permits OriginAxis, DatumAxis {}

    public enum OriginAxis implements Axis {
        X,
        Y,
        Z
    }

    public record DatumAxis(@NonNull String id) implements Axis {
        public DatumAxis {
            if (id.isBlank()) throw new IllegalArgumentException("Select a construction axis");
        }
    }

    public enum RailScaling {
        NONE,
        SCALE,
        STRETCH
    }

    public enum RailExtent {
        FULL,
        PERPENDICULAR
    }

    public sealed interface Section permits Profile, Face, Body {}

    public record Profile(@NonNull Feature.ProfileRef ref) implements Section {}

    public record Face(@NonNull Feature.BodyRef body, int index) implements Section, Guide {
        public Face {
            if (index < 0) throw new IllegalArgumentException("Invalid sweep face");
        }
    }

    public record Body(@NonNull Feature.BodyRef ref) implements Section {}

    public sealed interface Path permits SketchCurve, Edge {}

    public record SketchCurve(
            @NonNull String sketchId, @NonNull String entityId) implements Path {
        public SketchCurve {
            if (sketchId.isBlank() || entityId.isBlank()) throw new IllegalArgumentException("Select a sweep curve");
        }
    }

    public record Edge(@NonNull Feature.BodyRef body, int index) implements Path {
        public Edge {
            if (index < 1) throw new IllegalArgumentException("Invalid sweep edge");
        }
    }

    public sealed interface Guide permits Rail, Face {}

    public record Rail(
            @NonNull Path path,
            double distance,
            @NonNull RailScaling scaling,
            @NonNull RailExtent extent) implements Guide {
        public Rail {
            validateDistance(distance);
        }
    }

    public record Settings(
            double distance,
            boolean reversed,
            boolean tangentChain,
            @NonNull Orientation orientation,
            double taper,
            double twist,
            Axis axis) {
        public Settings(
                double distance,
                boolean reversed,
                boolean tangentChain,
                Orientation orientation,
                double taper,
                double twist) {
            this(distance, reversed, tangentChain, orientation, taper, twist, null);
        }

        public Settings {
            validateDistance(distance);
            if ((orientation == Orientation.ALIGNED) != (axis != null)) {
                throw new IllegalArgumentException("Select an axis for the aligned orientation");
            }
            if (!Double.isFinite(taper)
                    || Math.abs(taper) >= TAPER_LIMIT
                    || !Double.isFinite(twist)
                    || Math.abs(twist) > TWIST_LIMIT) {
                throw new IllegalArgumentException("Invalid sweep taper or twist angle");
            }
        }
    }

    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("body-sweep");
    }

    public static BodySweep from(Feature feature) {
        if (!matches(feature)) throw new IllegalArgumentException("Expected a sweep");
        var custom = (Feature.Custom) feature;
        if (custom.payloadVersion() < 1 || custom.payloadVersion() > 2) {
            throw new IllegalArgumentException("Unsupported sweep version");
        }
        try {
            var data = DocumentProto.Sweep.parseFrom(custom.payload());
            Section section = switch (data.getSectionCase()) {
                case PROFILE ->
                    new Profile(new Feature.ProfileRef(
                            data.getProfile().getSketchId(), data.getProfile().getProfileId()));
                case FACE -> decodeFace(data.getFace());
                case SOLID -> new Body(decodeBody(data.getSolid()));
                case SECTION_NOT_SET -> throw new IllegalArgumentException("Missing sweep section");
            };
            Guide guide = switch (data.getGuideCase()) {
                case RAIL ->
                    new Rail(
                            decodePath(data.getRail()),
                            data.getRailDistance(),
                            RailScaling.valueOf(data.getRailScaling().name()),
                            switch (data.getRailExtent()) {
                                case FULL -> RailExtent.FULL;
                                case RAIL_PERPENDICULAR -> RailExtent.PERPENDICULAR;
                                case UNRECOGNIZED -> throw new IllegalArgumentException("Invalid sweep rail extent");
                            });
                case SURFACE -> decodeFace(data.getSurface());
                case GUIDE_NOT_SET -> null;
            };
            return new BodySweep(
                    section,
                    decodePath(data.getPath()),
                    guide,
                    new Settings(
                            data.getDistance(),
                            data.getReversed(),
                            data.getTangentChain(),
                            Orientation.valueOf(data.getOrientation().name()),
                            data.getTaper(),
                            data.getTwist(),
                            switch (data.getAxisCase()) {
                                case ORIGIN_AXIS ->
                                    switch (data.getOriginAxis()) {
                                        case 1 -> OriginAxis.X;
                                        case 2 -> OriginAxis.Y;
                                        case 3 -> OriginAxis.Z;
                                        default -> throw new IllegalArgumentException("Invalid sweep origin axis");
                                    };
                                case DATUM_AXIS -> new DatumAxis(data.getDatumAxis());
                                case AXIS_NOT_SET -> null;
                            }),
                    Operation.valueOf(data.getOperation().name()),
                    data.getTargetsList().stream().map(BodySweep::decodeBody).toList());
        } catch (com.google.protobuf.InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid sweep definition", failure);
        }
    }

    private static Path decodePath(DocumentProto.Sweep.Path path) {
        return switch (path.getSourceCase()) {
            case CURVE ->
                new SketchCurve(path.getCurve().getSketchId(), path.getCurve().getEntityId());
            case EDGE ->
                new Edge(decodeBody(path.getEdge().getBody()), path.getEdge().getIndex());
            case SOURCE_NOT_SET -> throw new IllegalArgumentException("Missing sweep path");
        };
    }

    private static DocumentProto.Sweep.Path encodePath(Path path) {
        var builder = DocumentProto.Sweep.Path.newBuilder();
        return switch (path) {
            case SketchCurve curve ->
                builder.setCurve(DocumentProto.Sweep.SketchCurve.newBuilder()
                                .setSketchId(curve.sketchId())
                                .setEntityId(curve.entityId()))
                        .build();
            case Edge edge ->
                builder.setEdge(topology(edge.body(), edge.index())).build();
        };
    }

    private static Face decodeFace(DocumentProto.Sweep.Topology face) {
        return new Face(decodeBody(face.getBody()), face.getIndex());
    }

    private static Feature.BodyRef decodeBody(DocumentProto.BodyRef ref) {
        return new Feature.BodyRef(ref.getFeatureId(), ref.getOutputName());
    }

    private static DocumentProto.Sweep.Topology.Builder topology(Feature.BodyRef body, int index) {
        return DocumentProto.Sweep.Topology.newBuilder()
                .setBody(CutTargets.encode(body))
                .setIndex(index);
    }

    private static Feature.BodyRef pathInput(Path path) {
        return switch (path) {
            case SketchCurve curve -> new Feature.BodyRef(curve.sketchId(), "");
            case Edge edge -> edge.body();
        };
    }

    private static void validateDistance(double fraction) {
        if (!Double.isFinite(fraction) || fraction <= 0 || fraction > 1) {
            throw new IllegalArgumentException("Sweep distance must be greater than 0% and at most 100%");
        }
    }

    public BodySweep {
        targets = List.copyOf(targets);
        switch (operation) {
            case NEW_BODY, NEW_COMPONENT -> {
                if (!targets.isEmpty()) throw new IllegalArgumentException("New body sweep cannot have targets");
            }
            case JOIN -> {
                if (targets.size() != 1) throw new IllegalArgumentException("Select one body to join");
            }
            case CUT, INTERSECT -> CutTargets.validate(targets);
        }
        if (settings.axis() != null && !(section instanceof Body)) {
            throw new IllegalArgumentException("Axis alignment requires a solid section");
        }
        if (guide != null
                && (settings.orientation() != Orientation.PERPENDICULAR
                        || settings.taper() != 0
                        || settings.twist() != 0
                        || section instanceof Body)) {
            throw new IllegalArgumentException("Select a profile or face for a guided sweep");
        }
    }

    public Feature feature(String id) {
        var data = DocumentProto.Sweep.newBuilder()
                .setPath(encodePath(path))
                .setDistance(settings.distance())
                .setReversed(settings.reversed())
                .setTangentChain(settings.tangentChain())
                .setOrientation(DocumentProto.Sweep.Orientation.valueOf(
                        settings.orientation().name()))
                .setTaper(settings.taper())
                .setTwist(settings.twist())
                .setOperation(DocumentProto.Sweep.Operation.valueOf(operation.name()))
                .addAllTargets(targets.stream().map(CutTargets::encode).toList());
        switch (section) {
            case Profile p ->
                data.setProfile(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId(p.ref().sketchId())
                        .setProfileId(p.ref().profileId()));
            case Face f -> data.setFace(topology(f.body(), f.index()));
            case Body b -> data.setSolid(CutTargets.encode(b.ref()));
        }
        switch (guide) {
            case Rail rail ->
                data.setRail(encodePath(rail.path()))
                        .setRailDistance(rail.distance())
                        .setRailScaling(DocumentProto.Sweep.RailScaling.valueOf(
                                rail.scaling().name()))
                        .setRailExtent(
                                switch (rail.extent()) {
                                    case FULL -> DocumentProto.Sweep.RailExtent.FULL;
                                    case PERPENDICULAR -> DocumentProto.Sweep.RailExtent.RAIL_PERPENDICULAR;
                                });
            case Face surface -> data.setSurface(topology(surface.body(), surface.index()));
            case null -> {}
        }
        switch (settings.axis()) {
            case OriginAxis axis -> data.setOriginAxis(axis.ordinal() + 1);
            case DatumAxis axis -> data.setDatumAxis(axis.id());
            case null -> {}
        }
        int version = settings.axis() != null || operation == Operation.NEW_COMPONENT ? 2 : 1;
        return new Feature.Custom(
                id, "dev.voxelbrew", "body-sweep", version, data.build().toByteArray());
    }

    List<Feature.BodyRef> inputs() {
        var refs = new ArrayList<>(targets);
        refs.add(
                switch (section) {
                    case Profile profile -> new Feature.BodyRef(profile.ref().sketchId(), "");
                    case Face face -> face.body();
                    case Body body -> body.ref();
                });
        refs.add(pathInput(path));
        if (settings.axis() instanceof DatumAxis axis) refs.add(new Feature.BodyRef(axis.id(), ""));
        switch (guide) {
            case Rail rail -> refs.add(pathInput(rail.path()));
            case Face surface -> refs.add(surface.body());
            case null -> {}
        }
        return List.copyOf(refs);
    }
}
