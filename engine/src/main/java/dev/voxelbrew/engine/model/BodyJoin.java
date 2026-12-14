package dev.voxelbrew.engine.model;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;

/** Unions at least two active bodies into one solid. */
public record BodyJoin(List<Feature.BodyRef> bodies, boolean keepOriginals) {
    public static boolean matches(Feature feature) {
        return feature instanceof Feature.Custom custom
                && custom.providerId().equals("dev.voxelbrew")
                && custom.type().equals("body-join");
    }

    public static BodyJoin from(Feature feature) {
        if (!matches(feature) || ((Feature.Custom) feature).payloadVersion() != 1) {
            throw new IllegalArgumentException("Unsupported body join");
        }
        try {
            var data = DocumentProto.BodyJoin.parseFrom(((Feature.Custom) feature).payload());
            return new BodyJoin(
                    data.getBodiesList().stream()
                            .map(ref -> new Feature.BodyRef(ref.getFeatureId(), ref.getOutputName()))
                            .toList(),
                    data.getKeepOriginals());
        } catch (InvalidProtocolBufferException failure) {
            throw new IllegalArgumentException("Invalid body join", failure);
        }
    }

    public BodyJoin {
        bodies = List.copyOf(bodies);
        if (bodies.size() < 2) throw new IllegalArgumentException("Choose at least two bodies");
        CutTargets.validate(bodies);
    }

    public Feature feature(String id) {
        var data = DocumentProto.BodyJoin.newBuilder()
                .addAllBodies(bodies.stream().map(CutTargets::encode).toList())
                .setKeepOriginals(keepOriginals)
                .build();
        return new Feature.Custom(id, "dev.voxelbrew", "body-join", 1, data.toByteArray());
    }
}
