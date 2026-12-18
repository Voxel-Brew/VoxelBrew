package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BodyEmbossTest {
    private static final Feature.Plane XY = Feature.Plane.origin("XY");
    private static final Feature.ProfileRef RELIEF = new Feature.ProfileRef("relief", "profile");
    private static final Feature.BodyRef BASE = new Feature.BodyRef("base", "body");

    private static EmbossFace topSupport(ModelSession session) {
        try (var before = session.evaluate()) {
            var solid = before.bodies().getFirst().solid();
            var planes = solid.planarFaces();
            int top = planes.stream()
                    .filter(face -> face.nz() > .99)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
            return EmbossFace.attach(top, planes, solid.cylindricalFaces());
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {2, -2})
    void planarReliefPersistsAndFollowsTheSketch(double depth) throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("stock", "stock-profile", XY, new Feature.Rectangle(0, 0, 30, 20)));
        session.add(new Feature.Extrude("base", new Feature.ProfileRef("stock", "stock-profile"), 10));
        session.add(new Feature.Sketch("relief", "profile", XY, new Feature.Rectangle(2, 3, 4, 3)));
        var top = topSupport(session);
        var definition = new BodyEmboss(RELIEF, BASE, List.of(top), depth, 5, 2, 15, false, true);
        session.add(definition.feature("emboss"));
        assertThat(session.undo()).isTrue();
        assertThat(session.redo()).isTrue();
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        assertThat(BodyEmboss.from(reopened.document().features().getLast())).isEqualTo(definition);
        reopened.editDimension("relief", "width", 6);
        reopened.editDimension("emboss", "depth", depth / 2);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies()).hasSize(1);
            var body = result.bodies().getFirst();
            assertThat(body.id()).isEqualTo("base.body");
            assertThat(body.output()).isEqualTo(new Feature.BodyRef("emboss", "body"));
            assertThat(body.solid().volume()).isCloseTo(6000 + 18 * depth / 2, offset(1e-5));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {2, -2})
    void wrapsAcrossTheCylinderSeamAtConstantRadialDepth(double depth) throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("stock", "stock-profile", XY, new Feature.Circle(0, 0, 20)));
        session.add(new Feature.Extrude("base", new Feature.ProfileRef("stock", "stock-profile"), 20));
        var frame = new Transform(0, 0, 1, 10, 1, 0, 0, 0, 0, 1, 0, 8);
        var tangent = new Feature.Plane("tangent", 0, frame, null);
        session.add(new Feature.Sketch("relief", "profile", tangent, new Feature.Rectangle(-2, 0, 4, 3)));
        EmbossFace side;
        try (var before = session.evaluate()) {
            var solid = before.bodies().getFirst().solid();
            var cylinders = solid.cylindricalFaces();
            side = EmbossFace.attach(cylinders.getFirst().faceIndex(), solid.planarFaces(), cylinders);
        }
        session.add(new BodyEmboss(RELIEF, BASE, List.of(side), depth, 0, 0, 0, false, true).feature("emboss"));
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        try (var result = Evaluator.evaluate(reopened)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            double radius = 10 + depth;
            double delta = (radius * radius - 100) * .4 * 3 / 2;
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(2000 * Math.PI + delta, offset(1e-4));
        }
    }

    @Test
    void reopensAndRetainsTheTopSupportWhenTheStockBecomesSquare() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("stock", "stock-profile", XY, new Feature.Circle(0, 0, 20)));
        session.add(new Feature.Extrude("base", new Feature.ProfileRef("stock", "stock-profile"), 10));
        session.add(new Feature.Sketch("relief", "profile", XY, new Feature.Rectangle(-2, -2, 4, 4)));
        session.add(
                new BodyEmboss(RELIEF, BASE, List.of(topSupport(session)), 1, 0, 0, 0, false, false).feature("emboss"));
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        reopened.replace(new Feature.Sketch("stock", "stock-profile", XY, new Feature.Rectangle(-10, -10, 20, 20)));
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.bounds().maxZ()).isCloseTo(11, offset(1e-6));
            assertThat(solid.bounds().maxX()).isCloseTo(10, offset(1e-6));
            assertThat(solid.volume()).isCloseTo(4016, offset(1e-6));
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0005, -0.0005})
    void acceptsSmallSignedVolumeChangesAndRejectsADisjointProfile(double depth) {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("stock", "stock-profile", XY, new Feature.Rectangle(0, 0, 1, 1)));
        session.add(new Feature.Extrude("base", new Feature.ProfileRef("stock", "stock-profile"), 1));
        session.add(new Feature.Sketch("relief", "profile", XY, new Feature.Rectangle(.4, .4, .01, .01)));
        var top = topSupport(session);
        session.add(new BodyEmboss(RELIEF, BASE, List.of(top), depth, 0, 0, 0, false, false).feature("emboss"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(1 + .0001 * depth, offset(1e-10));
        }
        session.editDimension("emboss", "horizontal", 2);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().message()).contains("do not overlap");
            assertThatThrownBy(result::requireCompleteDocument).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void preservesHolesAndUsesTheOutwardNormalOfTheBottomFace() {
        var ring = new PlanarProfile(List.of(
                List.of(new PlanarProfile.Segment(PlanarProfile.Kind.CIRCLE, List.of(10., 10., 5.), false)),
                List.of(new PlanarProfile.Segment(PlanarProfile.Kind.CIRCLE, List.of(10., 10., 2.), true))));
        try (var source = Solid.rectanglePrism(0, 0, 0, 20, 20, 10)) {
            int bottom = source.planarFaces().stream()
                    .filter(face -> face.nz() < -.99)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
            try (var result =
                    source.emboss(List.of(ring), new int[] {bottom}, Transform.IDENTITY, 1, 0, 0, 0, false, false)) {
                assertThat(result.bounds().minZ()).isCloseTo(-1, offset(1e-6));
                assertThat(result.volume()).isCloseTo(4000 + 21 * Math.PI, offset(1e-4));
            }
        }
    }
}
