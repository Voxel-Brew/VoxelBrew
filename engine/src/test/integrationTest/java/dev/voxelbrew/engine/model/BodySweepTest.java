package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.construction.ConstructionTools.Tool;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Kind;
import dev.voxelbrew.engine.geometry.SurfaceAnalysis;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.sketch.Sketches;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BodySweepTest {
    private static final Feature.Plane PATH_PLANE =
            new Feature.Plane("path-plane", 0, Transform.rotation(90, 0, 0), null);
    private static final Feature.ProfileRef PROFILE = new Feature.ProfileRef("section", "circle");
    private static final Feature.BodyRef BOX = new Feature.BodyRef("box", "body");
    private static final BodySweep.Path PATH = new BodySweep.SketchCurve("path", "start");

    private static ModelSession session(Kind kind, double... values) {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("section", "circle", Feature.Plane.origin("XY"), new Feature.Circle(0, 0, 2)));
        var entities = List.of(Sketches.entity("start", kind, false, values));
        session.add(new Feature.Sketch(
                "path",
                "path-profile",
                PATH_PLANE,
                new Feature.Constrained(new SketchGeometry(entities, List.of(), List.of()))));
        return session;
    }

    private static BodySweep.Settings settings(double distance, boolean reverse, boolean chain) {
        return new BodySweep.Settings(distance, reverse, chain, BodySweep.Orientation.PERPENDICULAR, 0, 0);
    }

    private static double volume(ModelSession session, String operation) {
        try (var evaluation = session.evaluate()) {
            assertThat(evaluation.valid())
                    .as(evaluation.diagnostics().toString())
                    .isTrue();
            return evaluation.bodies().stream()
                    .filter(body -> body.output().featureId().equals(operation))
                    .findFirst()
                    .orElseThrow()
                    .solid()
                    .volume();
        }
    }

    private static void addBox(ModelSession session) {
        session.add(new Feature.Sketch(
                "box-section", "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(-5, -5, 10, 10)));
        session.add(new Feature.Extrude(BOX.featureId(), new Feature.ProfileRef("box-section", "rectangle"), 10));
    }

    @Test
    void trimsAnExactCircularSpineByArcLengthAndReplaysAfterSaving() throws Exception {
        var session = session(Kind.ARC, 10, 0, 10, Math.PI, -Math.PI / 2);
        var definition = new BodySweep(
                new BodySweep.Profile(PROFILE),
                PATH,
                null,
                settings(0.5, false, false),
                BodySweep.Operation.NEW_BODY,
                List.of());
        session.add(definition.feature("sweep"));
        double expected = Math.PI * Math.PI * 10 / 4;
        assertThat(volume(session, "sweep")).isCloseTo(expected, offset(1e-4));
        var decoded = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(BodySweep.from(decoded.features().getLast())).isEqualTo(definition);
        assertThat(volume(new ModelSession(decoded), "sweep")).isCloseTo(expected, offset(1e-4));
        session.undo();
        assertThat(session.document().features()).hasSize(2);
        session.redo();
        assertThat(volume(session, "sweep")).isCloseTo(expected, offset(1e-4));
    }

    @Test
    void extendsTangentEdgesBeforeMeasuringDistanceAndRespectsReversal() {
        var session = session(Kind.LINE, 0, 5, 0, 0);
        session.replace(new Feature.Sketch(
                "path",
                "path-profile",
                PATH_PLANE,
                new Feature.Constrained(new SketchGeometry(
                        List.of(
                                Sketches.entity("start", Kind.LINE, false, 0, 5, 0, 0),
                                Sketches.entity("next", Kind.LINE, false, 0, 5, 0, 20)),
                        List.of(),
                        List.of()))));
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE),
                        PATH,
                        null,
                        settings(0.5, true, true),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("sweep"));
        assertThat(volume(session, "sweep")).isCloseTo(10 * Math.PI, offset(1e-5));
    }

    @Test
    void intersectsAnExistingBodyAndKeepsItsIdentity() {
        var session = session(Kind.LINE, 0, 0, 0, 20);
        addBox(session);
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE),
                        PATH,
                        null,
                        settings(1, false, false),
                        BodySweep.Operation.INTERSECT,
                        List.of(BOX))
                .feature("intersection"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies()).singleElement().satisfies(body -> {
                assertThat(body.id()).isEqualTo("box.body");
                assertThat(body.solid().volume()).isCloseTo(10 * Math.PI, offset(1e-5));
            });
        }
    }

    @Test
    void translatesAnEntirePlanarFacedSolidAlongAStraightPath() {
        var session = session(Kind.LINE, 0, 0, 0, 20);
        addBox(session);
        session.add(new BodySweep(
                        new BodySweep.Body(BOX),
                        PATH,
                        null,
                        settings(1, false, false),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("swept-box"));
        assertThat(volume(session, "swept-box")).isCloseTo(3000, offset(1e-5));
    }

    @Test
    void taperedCircleProducesTheExpectedFrustum() {
        var session = session(Kind.LINE, 0, 0, 0, 10);
        var settings = new BodySweep.Settings(
                1, false, false, BodySweep.Orientation.PERPENDICULAR, Math.toDegrees(Math.atan(0.05)), 0);
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE), PATH, null, settings, BodySweep.Operation.NEW_BODY, List.of())
                .feature("taper"));
        assertThat(volume(session, "taper")).isCloseTo(10 * Math.PI * 1.75 / 3, offset(1e-5));
    }

    @Test
    void guideRailStretchesAlongOnlyOneAxisAndLimitsThePath() {
        var session = session(Kind.LINE, 0, 0, 0, 20);
        var guide = Sketches.entity("guide", Kind.LINE, false, 1, 0, 2, 10);
        session.add(new Feature.Sketch(
                "rail",
                "rail-profile",
                PATH_PLANE,
                new Feature.Constrained(new SketchGeometry(List.of(guide), List.of(), List.of()))));
        var rail = new BodySweep.Rail(
                new BodySweep.SketchCurve("rail", "guide"),
                1,
                BodySweep.RailScaling.STRETCH,
                BodySweep.RailExtent.PERPENDICULAR);
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE),
                        PATH,
                        rail,
                        settings(1, false, false),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("stretch"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getFirst().solid();
            // OCCT integrates the loft's spline surfaces numerically.
            assertThat(solid.volume()).isCloseTo(15 * Math.PI, offset(0.02));
            assertThat(solid.contains(1.45, 0, 5)).isTrue();
            assertThat(solid.contains(1.55, 0, 5)).isFalse();
            assertThat(solid.contains(0, 1.05, 5)).isFalse();
            assertThat(solid.contains(0, 0, 10.1)).isFalse();
        }
    }

    @Test
    void usesABodyFaceToGuideAnIndependentSketchPathOnThatSurface() {
        var session = session(Kind.LINE, -5, 0, -5, 10);
        session.replace(
                new Feature.Sketch("section", "circle", Feature.Plane.origin("XY"), new Feature.Circle(-5, 0, 2)));
        addBox(session);
        int side;
        try (var result = session.evaluate()) {
            side = result.bodies().getFirst().solid().planarFaces().stream()
                    .filter(face -> face.nx() < -0.9)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
        }
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE),
                        PATH,
                        new BodySweep.Face(BOX, side),
                        settings(1, false, false),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("guided"));
        assertThat(volume(session, "guided")).isCloseTo(10 * Math.PI, offset(1e-5));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void followsACurvedPathWithTheWholeBodyAndPersistsTheAlignedAxis(boolean datum) throws Exception {
        var session = session(Kind.ARC, 6, 0, 6, Math.PI, -Math.PI / 3);
        session.replace(
                new Feature.Sketch("section", "circle", Feature.Plane.origin("XY"), new Feature.Circle(0, 0, 2)));
        session.add(new Feature.Extrude("source", PROFILE, 3));
        var source = new Feature.BodyRef("source", "body");
        BodySweep.Axis axis = BodySweep.OriginAxis.Y;
        if (datum) {
            var input = new ConstructionFeature.Input(
                    ConstructionFeature.Selection.ORIGIN_AXIS, "", "", 1, new Vector(0, 0, 0));
            session.add(new ConstructionFeature("alignment", Tool.AXIS_EDGE, List.of(input), 0, false));
            axis = new BodySweep.DatumAxis("alignment");
        }
        var aligned = new BodySweep.Settings(1, false, false, BodySweep.Orientation.ALIGNED, 0, 0, axis);
        var definition =
                new BodySweep(new BodySweep.Body(source), PATH, null, aligned, BodySweep.Operation.NEW_BODY, List.of());
        session.add(definition.feature("curved"));
        var saved = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(BodySweep.from(saved.features().getLast())).isEqualTo(definition);
        try (var result = Evaluator.evaluate(saved)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getLast().solid();
            assertThat(solid.contains(0, 0, 1)).isTrue();
            assertThat(solid.contains(4.7, 0, 6.2)).isTrue();
            assertThat(solid.contains(0, 0, 7)).isFalse();
            assertThat(solid.volume()).isGreaterThan(3 * Math.PI);
        }
    }

    @Test
    void createsAPersistentComponentAndKeepsSplitBodiesInIt() throws Exception {
        var session = session(Kind.LINE, 0, 0, 0, 10);
        var sweep = new BodySweep(
                new BodySweep.Profile(PROFILE),
                PATH,
                null,
                settings(1, false, false),
                BodySweep.Operation.NEW_COMPONENT,
                List.of());
        session.add(sweep.feature("component"));
        session.add(new Feature.SplitBody(
                "split", new Feature.BodyRef("component", "body"), new Feature.SplitPlane(0, 0, 1, 5)));
        var saved = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        try (var result = Evaluator.evaluate(saved)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies())
                    .hasSize(2)
                    .allSatisfy(body -> assertThat(result.bodyComponents()).containsEntry(body.id(), "component"));
        }
        assertThat(session.undo()).isTrue();
        try (var result = session.evaluate()) {
            assertThat(result.bodyComponents()).containsOnlyKeys("component.body");
        }
    }

    @Test
    void treatsTangentCollinearSegmentsAsOneExactSolidSweep() {
        var session = session(Kind.LINE, 0, 0, 0, 50);
        session.add(new Feature.Sketch(
                "box-section", "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(-.5, -.5, 1, 1)));
        session.add(new Feature.Extrude(BOX.featureId(), new Feature.ProfileRef("box-section", "rectangle"), 10));
        session.add(new BodySweep(
                        new BodySweep.Body(BOX),
                        PATH,
                        null,
                        settings(1, false, true),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("sweep"));
        double single = volume(session, "sweep");
        var variable = new BodySweep.Settings(1, false, true, BodySweep.Orientation.PERPENDICULAR, .5, 15);
        session.add(new BodySweep(
                        new BodySweep.Profile(new Feature.ProfileRef("box-section", "rectangle")),
                        PATH,
                        null,
                        variable,
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("variable-sweep"));
        double variableSingle = volume(session, "variable-sweep");
        session.replace(new Feature.Sketch(
                "path",
                "path-profile",
                PATH_PLANE,
                new Feature.Constrained(new SketchGeometry(
                        List.of(
                                Sketches.entity("start", Kind.LINE, false, 0, 0, 0, 25),
                                Sketches.entity("next", Kind.LINE, false, 0, 25, 0, 50)),
                        List.of(),
                        List.of()))));
        assertThat(single).isCloseTo(60, offset(1e-6));
        assertThat(volume(session, "sweep")).isCloseTo(single, offset(1e-6));
        assertThat(variableSingle).isPositive();
        assertThat(volume(session, "variable-sweep")).isCloseTo(variableSingle, offset(1e-6));
    }

    @Test
    void samplesSurfaceCurvatureAndUvFromTheSweepBrep() {
        var session = session(Kind.LINE, 0, 0, 0, 10);
        session.add(new BodySweep(
                        new BodySweep.Profile(PROFILE),
                        PATH,
                        null,
                        settings(1, false, false),
                        BodySweep.Operation.NEW_BODY,
                        List.of())
                .feature("analysis"));
        try (var result = session.evaluate()) {
            var solid = result.bodies().getFirst().solid();
            var samples = solid.surfaceAnalysis(true);
            assertThat(samples.triangles()).isNotEmpty();
            assertThat(samples.comb()).isNotEmpty();
            assertThat(solid.surfaceAnalysis(false).comb()).isEmpty();
            var vertices = samples.vertices();
            var curvature = new java.util.ArrayList<Double>();
            for (int i = SurfaceAnalysis.CURVATURE; i < vertices.length; i += SurfaceAnalysis.VERTEX_STRIDE) {
                curvature.add(vertices[i]);
                double norm = Math.hypot(vertices[i - 3], Math.hypot(vertices[i - 2], vertices[i - 1]));
                assertThat(norm).isCloseTo(1, offset(1e-8));
                assertThat(vertices[i + 1]).isBetween(-1e-6, 1.000001);
                assertThat(vertices[i + 2]).isBetween(-1e-6, 1.000001);
            }
            assertThat(curvature).anySatisfy(value -> assertThat(value).isCloseTo(1, offset(1e-6)));
            assertThat(curvature).anySatisfy(value -> assertThat(value).isCloseTo(0, offset(1e-8)));
        }
    }
}
