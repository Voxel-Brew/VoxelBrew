package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.model.BodyRevolution.*;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BodyRevolutionTest {
    private static final Vector ORIGIN = new Vector(0, 0, 0);
    private static final AxisReference Y = new AxisReference(new Input(Selection.ORIGIN_AXIS, "", "", 1, ORIGIN));
    private static final SketchProfile PROFILE = new SketchProfile(new Feature.ProfileRef("profile", "section"));

    private static ModelSession rectangle(double x, double width) {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch(
                "profile", "section", Feature.Plane.origin("XY"), new Feature.Rectangle(x, 0, width, 3)));
        return session;
    }

    private static void assertVolume(ModelSession session, double volume) {
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies()).hasSize(1);
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(volume, offset(1e-6));
        }
    }

    @Test
    void fullRevolutionProducesAnAnnulusAndReplaysAfterSaving() throws Exception {
        var session = rectangle(2, 2);
        var definition = new BodyRevolution(PROFILE, Y, false, Extent.FULL, 0, 0, Operation.NEW_BODY, List.of());
        session.add(definition.feature("revolution"));
        assertVolume(session, 36 * Math.PI);
        assertThat(session.undo()).isTrue();
        try (var evaluation = session.evaluate()) {
            assertThat(evaluation.bodies()).isEmpty();
        }
        assertThat(session.redo()).isTrue();
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(BodyRevolution.from(reopened.features().getLast())).isEqualTo(definition);
        assertVolume(new ModelSession(reopened), 36 * Math.PI);
    }

    @Test
    void twoSidesUseOneContinuousSweepAboutASketchConstructionLine() {
        var session = rectangle(0, 2);
        var axis = new SketchGeometry.Entity("line", SketchGeometry.Kind.LINE, List.of(0d, 0d, 0d, 5d), true);
        session.add(new Feature.Sketch(
                "axis",
                "axis",
                Feature.Plane.origin("XY"),
                new Feature.Constrained(new SketchGeometry(List.of(axis), List.of(), List.of()))));
        session.add(new BodyRevolution(
                        PROFILE,
                        new SketchLine("axis", "line"),
                        false,
                        Extent.TWO_SIDES,
                        75,
                        15,
                        Operation.NEW_BODY,
                        List.of())
                .feature("revolution"));
        assertVolume(session, 3 * Math.PI);
        try (var result = session.evaluate()) {
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.contains(1, 1, -.5)).isTrue();
            assertThat(solid.contains(1, 1, .6)).isFalse();
        }
    }

    @Test
    void revolvesAnExactBodyFaceAndIntersectsTheSourceBody() {
        var session = rectangle(2, 2);
        session.add(new Feature.Extrude("block", PROFILE.profile(), 5));
        var block = new Feature.BodyRef("block", "body");
        int bottom;
        try (var evaluation = session.evaluate()) {
            assertThat(evaluation.valid())
                    .as(evaluation.diagnostics().toString())
                    .isTrue();
            bottom = evaluation.bodies().getFirst().solid().planarFaces().stream()
                    .filter(face -> face.nz() < -.99)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
        }
        var face = new PlanarFace(new Input(Selection.FACE, "block", "body", bottom, ORIGIN));
        session.add(new BodyRevolution(face, Y, false, Extent.ONE_SIDE, -90, 0, Operation.INTERSECT, List.of(block))
                .feature("revolution"));
        try (var evaluation = session.evaluate()) {
            assertThat(evaluation.valid())
                    .as(evaluation.diagnostics().toString())
                    .isTrue();
            assertThat(evaluation.bodies()).hasSize(1);
            assertThat(evaluation.bodies().getFirst().solid().volume()).isBetween(0d, 30d);
        }
    }

    @Test
    void anAxisThroughTheProfileIsDiagnosedAndBlocksExport() {
        var session = rectangle(-1, 2);
        session.add(new BodyRevolution(PROFILE, Y, false, Extent.FULL, 0, 0, Operation.NEW_BODY, List.of())
                .feature("revolution"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().messageKey()).isEqualTo("geometry.revolve.crossesProfile");
            assertThatThrownBy(result::bodies).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void perpendicularAxisReportsZeroVolumeRegardlessOfProjection() {
        var session = rectangle(2, 2);
        var z = new AxisReference(new Input(Selection.ORIGIN_AXIS, "", "", 2, ORIGIN));
        for (boolean project : List.of(false, true)) {
            var feature = new BodyRevolution(PROFILE, z, project, Extent.FULL, 0, 0, Operation.NEW_BODY, List.of())
                    .feature("revolution");
            if (project) session.replace(feature);
            else session.add(feature);
            try (var result = session.evaluate()) {
                assertThat(result.valid()).isFalse();
                assertThat(result.diagnostics().getLast().messageKey())
                        .isEqualTo(dev.voxelbrew.engine.geometry.GeometryException.REVOLUTION_ZERO_VOLUME);
            }
        }
    }

    @Test
    void symmetricSweepProjectsTheAxisOntoAnOffsetSketchPlane() {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch(
                "profile", "section", new Feature.Plane("elevated", 2), new Feature.Rectangle(0, 0, 2, 3)));
        session.add(new BodyRevolution(PROFILE, Y, true, Extent.SYMMETRIC, 90, 0, Operation.NEW_BODY, List.of())
                .feature("revolution"));
        assertVolume(session, 3 * Math.PI);
        try (var result = session.evaluate()) {
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.contains(1, 1, 1.5)).isTrue();
            assertThat(solid.contains(1, 1, 2.5)).isTrue();
            assertThat(solid.contains(1, 1, .9)).isFalse();
        }
    }

    @Test
    void cuttingTwoTargetsKeepsTheirIdentitiesAndPublishesBothOutputs() {
        var session = rectangle(0, 2);
        var targets = new ArrayList<Feature.BodyRef>();
        for (String id : List.of("first", "second")) {
            String profileId = id + "-sketch";
            session.add(new Feature.Sketch(
                    profileId, "base", Feature.Plane.origin("XZ"), new Feature.Rectangle(-3, -3, 6, 6)));
            session.add(new Feature.Extrude(id, new Feature.ProfileRef(profileId, "base"), -3));
            targets.add(new Feature.BodyRef(id, "body"));
        }
        session.add(
                new BodyRevolution(PROFILE, Y, false, Extent.FULL, 0, 0, Operation.CUT, targets).feature("revolution"));
        try (var evaluation = session.evaluate()) {
            assertThat(evaluation.valid())
                    .as(evaluation.diagnostics().toString())
                    .isTrue();
            assertThat(evaluation.bodies())
                    .extracting(Evaluation.Body::id)
                    .containsExactly("first.body", "second.body");
            assertThat(evaluation.bodies())
                    .allSatisfy(body -> assertThat(body.solid().volume()).isCloseTo(108 - 12 * Math.PI, offset(1e-6)));
        }
    }
}
