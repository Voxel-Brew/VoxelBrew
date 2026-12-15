package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionTools;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.sketch.Sketches;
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
    void endPlaneFollowsEditsAcrossAnOffsetStart() throws Exception {
        var session = sketchOn(new Feature.Plane("elevated", 3));
        session.add(new ConstructionFeature(
                "end",
                ConstructionTools.Tool.OFFSET_PLANE,
                List.of(ConstructionFeature.Input.originPlane(2)),
                12,
                false));
        var end = new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.CONSTRUCTION, "end");
        session.add(new BodyExtrusion(
                        new Feature.Extrude("extrusion", PROFILE, 7),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        new ExtrusionStart.Offset(2),
                        end)
                .feature());
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        reopened.editDimension("end", "value", 1);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var bounds = result.bodies().getFirst().solid().bounds();
            assertThat(bounds.minZ()).isCloseTo(1, offset(1e-6));
            assertThat(bounds.maxZ()).isCloseTo(5, offset(1e-6));
        }
    }

    @Test
    void endFaceTracksTheSourceBodyAfterReload() throws Exception {
        var session = sketchOn(XY);
        session.add(new Feature.Extrude("base", PROFILE, 12));
        ExtrusionStart.BodyFace end;
        try (var result = session.evaluate()) {
            var body = result.bodies().getFirst();
            var faces = body.solid().planarFaces();
            var top = faces.stream().filter(face -> face.nz() > .99).findFirst().orElseThrow();
            end = ExtrusionStart.BodyFace.attach(body.output(), faces, top.faceIndex());
        }
        session.add(new BodyExtrusion(
                        new Feature.Extrude("extrusion", PROFILE, 12),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        ExtrusionStart.Sketch.PLANE,
                        end)
                .feature());
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        reopened.editDimension("base", "distance", 16);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies().getLast().solid().bounds().maxZ()).isCloseTo(16, offset(1e-6));
        }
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
    void followsABodyFaceWithALongGeneratedOutputAfterSavingAndEditingTheSource() throws Exception {
        var session = sketchOn(XY);
        var first = Sketches.entity("a".repeat(126), SketchGeometry.Kind.CIRCLE, false, 5, 5, 4);
        var second = Sketches.entity("b".repeat(126), SketchGeometry.Kind.CIRCLE, false, 20, 5, 4);
        var geometry = new SketchGeometry(List.of(first, second), List.of(), List.of(first.id(), second.id()));
        session.add(new Feature.Sketch("base-profile", "base", XY, new Feature.Constrained(geometry)));
        session.add(new Feature.Extrude("base", new Feature.ProfileRef("base-profile", "base"), 12));
        ExtrusionStart.BodyFace start;
        try (var result = session.evaluate()) {
            var body = result.bodies().stream()
                    .filter(candidate -> candidate.output().outputName().length() > 128)
                    .findFirst()
                    .orElseThrow();
            var faces = body.solid().planarFaces();
            var top = faces.stream().filter(face -> face.nz() > .99).findFirst().orElseThrow();
            start = ExtrusionStart.BodyFace.attach(body.output(), faces, top.faceIndex());
        }
        session.add(extrusion(start, 4));
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        assertThat(BodyExtrusion.from(reopened.document().features().getLast()).start())
                .isEqualTo(start);
        reopened.editDimension("base", "distance", 18);
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var bounds = result.bodies().getLast().solid().bounds();
            assertThat(bounds.minZ()).isCloseTo(18, offset(1e-6));
            assertThat(bounds.maxZ()).isCloseTo(22, offset(1e-6));
        }
    }

    @Test
    void trimsToAngledSketchAndUsesItsSlopedCapForAReverseExtrusion() throws Exception {
        var session = sketchOn(XY);
        var slope = new Feature.Plane("slope", 0, Transform.rotation(0, -45, 0), null);
        session.add(new Feature.Sketch("datum", "outline", slope, new Feature.Circle(0, 0, 2)));
        session.add(new BodyExtrusion(
                        new Feature.Extrude("wedge", PROFILE, 5),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        ExtrusionStart.Sketch.PLANE,
                        new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.SKETCH, "datum"))
                .feature());
        ExtrusionStart.BodyFace cap;
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var body = result.bodies().getFirst();
            var solid = body.solid();
            assertThat(solid.volume()).isCloseTo(560, offset(1e-5));
            assertThat(solid.contains(3, 5, 6)).isFalse();
            assertThat(solid.contains(11, 5, 6)).isTrue();
            var faces = solid.planarFaces();
            var top = faces.stream()
                    .filter(face -> face.nz() > .7 && face.nx() < -.7)
                    .findFirst()
                    .orElseThrow();
            cap = ExtrusionStart.BodyFace.attach(body.output(), faces, top.faceIndex());
        }
        session.add(new BodyExtrusion(
                        new Feature.Extrude("reverse", PROFILE, -5),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        new ExtrusionStart.Offset(20),
                        cap)
                .feature());
        var reopened = new ModelSession(DocumentCodec.decode(DocumentCodec.encode(session.document())));
        try (var result = reopened.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getLast().solid();
            assertThat(solid.volume()).isCloseTo(1040, offset(1e-5));
            assertThat(solid.contains(3, 5, 6)).isTrue();
            assertThat(solid.contains(11, 5, 6)).isFalse();
        }
    }

    @Test
    void cutsACircularProfileToAnAngledPlaneAndInvalidatesThePreviousCut() {
        var session = sketchOn(XY);
        session.add(extrusion(ExtrusionStart.Sketch.PLANE, 15));
        session.add(new Feature.Sketch("hole", "circle", XY, new Feature.Circle(7, 6, 4)));
        var slope = new Feature.Plane("slope", 0, Transform.rotation(0, -45, 0), null);
        session.add(new Feature.Sketch("datum", "outline", slope, new Feature.Circle(0, 0, 2)));
        session.add(new BodyExtrusion(
                        new Feature.Extrude("cut", new Feature.ProfileRef("hole", "circle"), 7),
                        BodyExtrusion.Operation.CUT,
                        new Feature.BodyRef("extrusion", "body"),
                        List.of(),
                        ExtrusionStart.Sketch.PLANE,
                        new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.SKETCH, "datum"))
                .feature());
        var previous = session.document().features();
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.contains(6, 6, 7)).isTrue();
            assertThat(solid.contains(8, 6, 7)).isFalse();
            assertThat(solid.volume()).isCloseTo(1200 - 28 * Math.PI, offset(1e-4));
        }
        session.replace(new Feature.Sketch(
                "datum",
                "outline",
                new Feature.Plane("slope", 0, Transform.rotation(0, -30, 0), null),
                new Feature.Circle(0, 0, 2)));
        assertThat(UnchangedGeometry.between(previous, session.document().features())
                        .test(new Feature.BodyRef("cut", "body")))
                .isFalse();
    }

    @Test
    void rejectsAnEndPlaneCrossingTheProfile() {
        var session = sketchOn(XY);
        var slope = new Feature.Plane(
                "slope", 0, Transform.translation(0, 0, -7).compose(Transform.rotation(0, -45, 0)), null);
        session.add(new Feature.Sketch("datum", "outline", slope, new Feature.Circle(0, 0, 2)));
        session.add(new BodyExtrusion(
                        new Feature.Extrude("wedge", PROFILE, 5),
                        BodyExtrusion.Operation.NEW_BODY,
                        null,
                        List.of(),
                        ExtrusionStart.Sketch.PLANE,
                        new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.SKETCH, "datum"))
                .feature());
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().message()).contains("crosses");
        }
    }

    @Test
    void rejectsCoincidentAndPerpendicularEndPlanes() {
        for (String origin : List.of("XY", "XZ")) {
            var session = sketchOn(XY);
            session.add(new BodyExtrusion(
                            new Feature.Extrude("extrusion", PROFILE, 5),
                            BodyExtrusion.Operation.NEW_BODY,
                            null,
                            List.of(),
                            ExtrusionStart.Sketch.PLANE,
                            new ExtrusionStart.Plane(ExtrusionStart.Plane.Source.ORIGIN, origin))
                    .feature());
            try (var result = session.evaluate()) {
                assertThat(result.valid()).isFalse();
                assertThat(result.diagnostics().getLast().message())
                        .contains(origin.equals("XY") ? "different" : "parallel");
            }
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
