package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.FaceSupport;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.sketch.BodyProjection;
import dev.voxelbrew.engine.sketch.FaceProjection;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import dev.voxelbrew.engine.sketch.Sketches;
import dev.voxelbrew.exporter.DocumentWriter;
import dev.voxelbrew.importer.DocumentReader;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SketchPlaneTest {
    @TempDir
    Path directory;

    private static ModelSession plate(Feature.Plane plane, double distance) {
        var session = new ModelSession(CadDocument.empty());
        session.add(new Feature.Sketch("plate", "profile", plane, new Feature.Rectangle(0, 0, 60, 40)));
        session.add(new Feature.Extrude("thickness", new Feature.ProfileRef("plate", "profile"), distance));
        return session;
    }

    @Test
    void retainsAnUnambiguousProjectedEdgeWhenItsFamilyChangesSize() {
        var old = Sketches.entity("face-projection-line-0-2-1", SketchGeometry.Kind.LINE, true, 0, 0, 5, 0);
        var next = Sketches.entity("face-projection-line-0-3-1", SketchGeometry.Kind.LINE, true, 0, 0, 5, 0);
        var duplicate = Sketches.entity("face-projection-line-0-3-2", SketchGeometry.Kind.LINE, true, 0, 0, 5, 0);
        var geometry = new SketchGeometry(List.of(old), List.of(), List.of());
        assertThat(FaceProjection.retainReferenceIds(geometry, List.of(next))).containsExactly(old);
        var ambiguous = FaceProjection.retainReferenceIds(geometry, List.of(next, duplicate));
        assertThatThrownBy(() -> FaceProjection.refresh(geometry, ambiguous))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(old.id());
    }

    @Test
    void everyOriginPlaneSupportsSignedExtrusionThroughCutsAndPersistence() throws Exception {
        for (var plane : List.of(
                Feature.Plane.origin("XY"),
                Feature.Plane.origin("XZ"),
                Feature.Plane.origin("YZ"),
                new Feature.Plane(
                        "tilted", 4, Transform.translation(11, -5, 7).compose(Transform.rotation(17, 33, 47)), null))) {
            for (double distance : new double[] {5, -8}) {
                var session = plate(plane, distance);
                session.add(new Feature.Sketch("hole", "hole.profile", plane, new Feature.Circle(10, 10, 4)));
                session.add(new Feature.ThroughCut(
                        "cut",
                        new Feature.ProfileRef("hole", "hole.profile"),
                        new Feature.BodyRef("thickness", "body")));
                var file = directory.resolve(plane.id() + distance + ".vxb");
                DocumentWriter.save(session.document(), file, false);
                var reopened = new ModelSession(DocumentReader.load(file));
                assertThat(reopened.document()).isEqualTo(session.document());
                try (var result = reopened.evaluate()) {
                    assertThat(result.valid())
                            .as(result.diagnostics().toString())
                            .isTrue();
                    var solid = result.bodies().getFirst().solid();
                    assertThat(solid.volume())
                            .isCloseTo(
                                    (2400 - Math.PI * 4) * Math.abs(distance),
                                    org.assertj.core.data.Offset.offset(.01));
                    var inside = plane.placement().apply(30, 20, distance / 2);
                    var hole = plane.placement().apply(10, 10, distance / 2);
                    assertThat(solid.contains(inside[0], inside[1], inside[2])).isTrue();
                    assertThat(solid.contains(hole[0], hole[1], hole[2])).isFalse();
                    var bounds = solid.bounds();
                    double[] low = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
                    double[] high = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
                    for (double x : new double[] {0, 60}) {
                        for (double y : new double[] {0, 40}) {
                            for (double z : new double[] {0, distance}) {
                                var p = plane.placement().apply(x, y, z);
                                for (int a = 0; a < 3; a++) {
                                    low[a] = Math.min(low[a], p[a]);
                                    high[a] = Math.max(high[a], p[a]);
                                }
                            }
                        }
                    }
                    assertThat(new double[] {bounds.minX(), bounds.minY(), bounds.minZ()})
                            .usingComparatorWithPrecision(.001)
                            .containsExactly(low);
                    assertThat(new double[] {bounds.maxX(), bounds.maxY(), bounds.maxZ()})
                            .usingComparatorWithPrecision(.001)
                            .containsExactly(high);
                }
            }
        }
    }

    @Test
    void attachmentFollowsThicknessAfterReopenAndCanBeRepairedWithOneUndo() throws Exception {
        var session = plate(Feature.Plane.origin("XY"), 5);
        Feature.Plane attachment;
        try (var result = session.evaluate()) {
            var body = result.bodies().getFirst();
            var faces = body.solid().planarFaces();
            int top = faces.stream()
                    .filter(f -> f.nz() > .99)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
            attachment = FaceSupport.attach(body.output(), faces, top);
        }
        session.add(new Feature.Sketch("attached", "attached.profile", attachment, new Feature.Rectangle(5, 5, 10, 8)));
        session.add(new Feature.Extrude("boss", new Feature.ProfileRef("attached", "attached.profile"), 3));
        var file = directory.resolve("attached sketch.vxb");
        DocumentWriter.save(session.document(), file, false);
        session = new ModelSession(DocumentReader.load(file));
        session.editDimension("thickness", "distance", 8);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var boss = result.bodies().stream()
                    .filter(b -> b.id().equals("boss.body"))
                    .findFirst()
                    .orElseThrow()
                    .solid();
            assertThat(boss.bounds().minZ()).isCloseTo(8, org.assertj.core.data.Offset.offset(.001));
            assertThat(boss.bounds().maxZ()).isCloseTo(11, org.assertj.core.data.Offset.offset(.001));
            assertThat(boss.volume()).isCloseTo(240, org.assertj.core.data.Offset.offset(.001));
        }
        var old = (Feature.Sketch) session.document().features().get(2);
        var broken = new FaceSupport(new Feature.BodyRef("missing", "body"), 0, 0, 1, 0, 1);
        session.replace(new Feature.Sketch(
                old.id(),
                old.profileId(),
                new Feature.Plane(attachment.id(), 0, attachment.frame(), broken),
                old.profile()));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
        }
        var invalid = session.document();
        session.replace(old);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isTrue();
        }
        session.undo();
        assertThat(session.document()).isEqualTo(invalid);
        session.redo();
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isTrue();
        }
    }

    @Test
    void dimensionToProjectedEdgeFollowsUpstreamWidthAfterReopen() throws Exception {
        var session = plate(Feature.Plane.origin("XY"), 5);
        Feature.Plane plane;
        SketchGeometry.Entity right;
        try (var result = session.evaluate()) {
            var body = result.bodies().getFirst();
            var faces = body.solid().planarFaces();
            var top = faces.stream().filter(f -> f.nz() > .99).findFirst().orElseThrow();
            plane = FaceSupport.attach(body.output(), faces, top.faceIndex());
            var edges = FaceProjection.edges(
                    plane, faces, body.solid().faceEdges(), body.solid().edgeSamples());
            assertThat(edges).hasSize(4);
            right = edges.stream()
                    .filter(e -> Math.abs(e.at(.5).x() - 60) < .001)
                    .findFirst()
                    .orElseThrow();
        }
        var circle = Sketches.entity("circle", SketchGeometry.Kind.CIRCLE, false, 50, 15, 3);
        var geometry = new SketchGeometry(List.of(circle, right), List.of(), List.of(circle.id()));
        geometry = geometry.add(SketchConstraints.create(
                geometry,
                "margin",
                SketchGeometry.Type.DISTANCE,
                List.of(circle.ref(SketchGeometry.Part.CENTER), right.ref()),
                10));
        session.add(new Feature.Sketch("attached", "bossProfile", plane, new Feature.Constrained(geometry)));
        session.add(new Feature.Extrude("boss", new Feature.ProfileRef("attached", "bossProfile"), 3));
        var file = directory.resolve("projected-edge.vxb");
        DocumentWriter.save(session.document(), file, false);
        session = new ModelSession(DocumentReader.load(file));
        session.editDimension("plate", "width", 70);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var sketch = (Feature.Sketch) result.resolvedFeatures().get(2);
            var resolved = ((Feature.Constrained) sketch.profile()).geometry();
            assertThat(resolved.entity(right.id()).at(.5).x()).isCloseTo(70, within(.001));
            assertThat(resolved.entity("circle").value(0)).isCloseTo(60, within(.001));
            assertThat(result.bodies().getLast().solid().volume()).isCloseTo(Math.PI * 27, within(.001));
        }
    }

    @Test
    void bodyProjectionAndItsConstraintsFollowSketchAndExtrusionEditsAfterReopen() throws Exception {
        var session = plate(Feature.Plane.origin("XY"), 5);
        var plane = Feature.Plane.origin("XZ");
        SketchGeometry.Entity right;
        try (var result = session.evaluate()) {
            var body = result.bodies().getFirst();
            right = BodyProjection.edges(
                            body.output(), plane.frame(), body.solid().edgeSamples(), List.of())
                    .stream()
                    .filter(edge -> edge.at(0).x() > 59 && edge.at(1).x() > 59)
                    .findFirst()
                    .orElseThrow();
        }
        var point = Sketches.entity("point", SketchGeometry.Kind.POINT, true, 60, 5);
        var geometry = new SketchGeometry(List.of(point, right), List.of(), List.of());
        geometry = geometry.add(SketchConstraints.create(
                geometry,
                "attach",
                SketchGeometry.Type.COINCIDENT,
                List.of(point.ref(SketchGeometry.Part.POINT), right.ref(SketchGeometry.Part.END)),
                0));
        var measured = SketchConstraints.referenceDimension(
                geometry, "edgeLength", SketchGeometry.Type.LENGTH, List.of(right.ref()));
        geometry = geometry.add(SketchConstraints.positionLabel(measured, new SketchGeometry.Vec(56, 2)));
        session.add(new Feature.Sketch("side", "sideProfile", plane, new Feature.Constrained(geometry)));
        var file = directory.resolve("projected-body.vxb");
        DocumentWriter.save(session.document(), file, false);
        session = new ModelSession(DocumentReader.load(file));
        session.bindExpression("plate", "width", "=70 mm");
        session.editDimension("thickness", "distance", 8);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var sketch = (Feature.Sketch) result.resolvedFeatures().get(2);
            var resolved = ((Feature.Constrained) sketch.profile()).geometry();
            assertThat(resolved.entity(right.id()).at(1).x()).isCloseTo(70, within(.001));
            assertThat(resolved.entity(right.id()).at(1).y()).isCloseTo(8, within(.001));
            assertThat(resolved.entity(point.id()).value(0)).isCloseTo(70, within(.001));
            assertThat(resolved.entity(point.id()).value(1)).isCloseTo(8, within(.001));
            var dimension = resolved.constraints().getLast();
            assertThat(SketchConstraints.labelPosition(dimension)).isEmpty();
            assertThat(SketchConstraints.measuredValue(resolved, dimension)).isCloseTo(8, within(.001));
        }
    }

    @Test
    void exactPlanarFacesMatchMeshFacesAndTransformsKeepSourceImmutable() {
        var frame = Transform.translation(3, -7, 11).compose(Transform.rotation(21, 33, 47));
        try (var source = Solid.circlePrism(0, 0, 0, 20, 7);
                var moved = source.transformed(frame)) {
            assertThat(source.bounds().minZ()).isCloseTo(0, org.assertj.core.data.Offset.offset(.001));
            assertThat(source.bounds().maxZ()).isCloseTo(7, org.assertj.core.data.Offset.offset(.001));
            assertThat(moved.volume()).isCloseTo(source.volume(), org.assertj.core.data.Offset.offset(.001));
            var faces = moved.planarFaces();
            assertThat(faces.size())
                    .as("A cylinder side must not be offered as a sketch plane")
                    .isEqualTo(2);
            var mesh = moved.tessellate(MeshOptions.DEFAULT);
            for (var face : faces) {
                var support = FaceSupport.attach(new Feature.BodyRef("base", "body"), faces, face.faceIndex());
                var outline = FaceProjection.edges(support, faces, moved.faceEdges(), moved.edgeSamples());
                assertThat(outline).singleElement().satisfies(edge -> {
                    assertThat(edge.kind()).isEqualTo(SketchGeometry.Kind.CIRCLE);
                    assertThat(edge.value(2)).isCloseTo(10, within(1e-6));
                });
                int triangles = 0;
                for (int t = 0; t < mesh.triangleCount(); t++) {
                    if (mesh.faceIndex(t) == face.faceIndex()) {
                        triangles++;
                        for (int c = 0; c < 3; c++) {
                            int v = mesh.vertexIndex(t, c);
                            assertThat(face.nx() * mesh.coordinate(v, 0)
                                            + face.ny() * mesh.coordinate(v, 1)
                                            + face.nz() * mesh.coordinate(v, 2))
                                    .isCloseTo(face.offset(), org.assertj.core.data.Offset.offset(1e-7));
                        }
                    }
                }
                assertThat(triangles > 0).isTrue();
                var p = face.frame().apply(2, 3, 0);
                assertThat(face.nx() * p[0] + face.ny() * p[1] + face.nz() * p[2])
                        .isCloseTo(face.offset(), org.assertj.core.data.Offset.offset(1e-9));
            }
            try (var restored = moved.transformed(frame.inverse())) {
                assertThat(restored.volume()).isCloseTo(source.volume(), org.assertj.core.data.Offset.offset(.001));
                assertThat(restored.bounds().maxX())
                        .isCloseTo(source.bounds().maxX(), org.assertj.core.data.Offset.offset(.001));
                assertThat(restored.bounds().maxZ())
                        .isCloseTo(source.bounds().maxZ(), org.assertj.core.data.Offset.offset(.001));
            }
        }
    }
}
