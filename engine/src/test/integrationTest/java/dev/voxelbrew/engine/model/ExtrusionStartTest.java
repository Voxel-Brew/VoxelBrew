package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.construction.ConstructionTools;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExtrusionStartTest {
    private static final Feature.Plane XY = Feature.Plane.origin("XY");
    private static final Feature.ProfileRef PROFILE = new Feature.ProfileRef("sketch", "profile");

    private static ModelSession sketchOn(Feature.Plane plane) {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("sketch", "profile", plane, new Feature.Rectangle(2, 3, 10, 8)));
        return session;
    }

    private static Feature extrusion(ExtrusionStart start, double distance) {
        return new BodyExtrusion(
                        new Feature.Extrude("extrusion", PROFILE, distance),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        start)
                .feature();
    }

    @Test
    void offsetUsesLengthUnitsAndSurvivesRoundTripAndDistanceEditing() throws Exception {
        var session = sketchOn(new Feature.Plane("elevated", 30));
        session.add(extrusion(new ExtrusionStart.Offset(0), -5));
        session.bindExpression("extrusion", "startOffset", "-2 cm");
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        reopened.editDimension("extrusion", "distance", -3);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var bounds = result.bodies().getFirst().solid().bounds();
            assertThat(bounds.minZ()).isCloseTo(7, offset(1e-6));
            assertThat(bounds.maxZ()).isCloseTo(10, offset(1e-6));
            assertThat(reopened.document()
                            .parameters()
                            .binding(new dev.voxelbrew.api.model.parameters.ParameterSet.Target(
                                    "extrusion", "startOffset")))
                    .isEqualTo("-2 cm");
        }
    }

    @Test
    void followsConstructionPlaneAndLeavesTheProfileInPlaceAcrossThePlane() throws Exception {
        var session = sketchOn(new Feature.Plane("elevated", 3));
        session.add(new ConstructionFeature(
                "start",
                ConstructionTools.Tool.OFFSET_PLANE,
                List.of(ConstructionFeature.Input.originPlane(2)),
                12,
                false));
        session.add(extrusion(new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, "start"), 4));
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        reopened.editDimension("start", "value", 18);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var bounds = result.bodies().getFirst().solid().bounds();
            assertThat(bounds.minZ()).isCloseTo(18, offset(1e-6));
            assertThat(bounds.maxZ()).isCloseTo(22, offset(1e-6));
            assertThat(bounds.minX()).isCloseTo(2, offset(1e-6));
            assertThat(bounds.minY()).isCloseTo(3, offset(1e-6));
        }
    }

    @Test
    void rejectsNonparallelStartPlanes() {
        var session = sketchOn(XY);
        session.add(extrusion(new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.ORIGIN, "XZ"), 4));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().message()).contains("parallel");
            assertThatThrownBy(result::requireCompleteDocument).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void blindCutStartsAtTheRequestedOffset() {
        var session = sketchOn(XY);
        session.add(extrusion(ExtrusionStart.Sketch.PLANE, 10));
        session.add(new Feature.Sketch("hole", "circle", XY, new Feature.Circle(5, 6, 2)));
        var cut = new BodyExtrusion(
                new Feature.Extrude("cut", new Feature.ProfileRef("hole", "circle"), 3),
                BodyExtrusion.Operation.CUT,
                new Feature.BodyRef("extrusion", "body"),
                List.of(),
                new ExtrusionStart.Offset(4));
        session.add(cut.feature());
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.contains(5, 6, 2)).isTrue();
            assertThat(solid.contains(5, 6, 5)).isFalse();
            assertThat(solid.contains(5, 6, 8)).isTrue();
        }
    }
}
