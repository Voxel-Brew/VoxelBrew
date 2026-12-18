package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarFace;
import dev.voxelbrew.engine.geometry.CylindricalFace;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmbossFaceTest {
    @Test
    void identifiesTheMovedPlaneByNormalAndRank() {
        var face = EmbossFace.attach(1, List.of(new PlanarFace(1, 0, 0, 1, 10)), List.of());
        var side = new PlanarFace(1, 1, 0, 0, 10);
        var top = new PlanarFace(5, 0, 0, 1, 15);
        assertThat(face.resolve(List.of(side, top), List.of())).isEqualTo(5);
        assertThatThrownBy(() -> face.resolve(List.of(side), List.of())).hasMessageContaining("Missing");
        assertThatThrownBy(() -> face.resolve(List.of(top, new PlanarFace(6, 0, 0, 1, 15)), List.of()))
                .hasMessageContaining("Ambiguous");
    }

    @Test
    void identifiesTheCylinderByItsAxisRadiusAndOrientation() {
        var surface = new CylindricalFace.Surface(1, 2, 0, 0, 0, 1, 10, false);
        var face = EmbossFace.attach(1, List.of(), List.of(new CylindricalFace(1, surface)));
        var reversedAxis = new CylindricalFace(5, new CylindricalFace.Surface(1, 2, 0, 0, 0, -1, 10, false));
        var bore = new CylindricalFace(1, new CylindricalFace.Surface(1, 2, 0, 0, 0, 1, 10, true));
        assertThat(EmbossFace.decode(face.encode())).isEqualTo(face);
        assertThat(face.resolve(List.of(), List.of(bore, reversedAxis))).isEqualTo(5);
        assertThatThrownBy(() -> face.resolve(List.of(), List.of(bore))).hasMessageContaining("Missing");
        assertThatThrownBy(() -> face.resolve(List.of(), List.of(reversedAxis, new CylindricalFace(6, surface))))
                .hasMessageContaining("Ambiguous");
    }

    @Test
    void retainsTheVersionOneOrdinalPayload() {
        var data = DocumentProto.BodyEmboss.newBuilder()
                .setProfile(DocumentProto.ProfileRef.newBuilder()
                        .setSketchId("sketch")
                        .setProfileId("profile"))
                .setTarget(DocumentProto.BodyRef.newBuilder()
                        .setFeatureId("extrusion")
                        .setOutputName("body"))
                .addFaces(1)
                .setDepth(1)
                .build();
        var legacy = new Feature.Custom("relief", "dev.voxelbrew", "body-emboss", 1, data.toByteArray());
        var definition = BodyEmboss.from(legacy);
        assertThat(definition.faces()).containsExactly(new EmbossFace.Legacy(1));
        assertThat(definition.feature("relief")).isEqualTo(legacy);
    }
}
