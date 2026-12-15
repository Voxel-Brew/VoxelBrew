package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BodyProjectionTest {
    private static final Feature.BodyRef SOURCE = new Feature.BodyRef("extrude", "body");

    @Test
    void projectsThroughTheSketchFrameAndMergesCoincidentEdges() {
        var plane = Feature.Plane.origin("YZ");
        double[] samples = {
            1, 0, 10, 4, 1, 0, 15, 4, 1, 0, 20, 4,
            2, 8, 20, 4, 2, 8, 15, 4, 2, 8, 10, 4,
            3, 0, 10, 4, 3, 4, 10, 4, 3, 8, 10, 4
        };
        var edges = BodyProjection.edges(SOURCE, plane.frame(), samples, List.of());
        assertThat(edges).hasSize(1);
        var edge = edges.getFirst();
        assertThat(edge.kind()).isEqualTo(Kind.LINE);
        assertThat(edge.construction()).isTrue();
        assertThat(edge.at(0)).isEqualTo(new Vec(10, 4));
        assertThat(edge.at(1)).isEqualTo(new Vec(20, 4));
        assertThat(BodyProjection.edges(SOURCE, plane.frame(), samples, edges)).isEmpty();
    }

    @Test
    void projectedCircleStaysFixedWhenConstrainedOrDragged() throws IOException {
        var samples = new ArrayList<Double>();
        for (int i = 0; i <= 8; i++) {
            double angle = i * Math.PI / 4;
            samples.addAll(List.of(1.0, 10 + 3 * Math.cos(angle), 5 + 3 * Math.sin(angle), 12.0));
        }
        var circle = BodyProjection.edges(
                        SOURCE,
                        Transform.IDENTITY,
                        samples.stream().mapToDouble(Double::doubleValue).toArray(),
                        List.of())
                .getFirst();
        assertThat(circle.kind()).isEqualTo(Kind.CIRCLE);
        var point = Sketches.entity("point", Kind.POINT, true, 12, 9);
        var g = new SketchGeometry(List.of(circle, point), List.of(), List.of());
        var center = circle.ref(Part.CENTER);
        var constrained = g.add(
                SketchConstraints.create(g, "attach", Type.COINCIDENT, List.of(point.ref(Part.POINT), center), 0));
        var sketch = new Feature.Sketch(
                "sketch", "profile", Feature.Plane.origin("XY"), new Feature.Constrained(constrained));
        var document = new CadDocument("document", List.of(sketch), 1);
        var reopened = (Feature.Sketch)
                DocumentCodec.decode(DocumentCodec.encode(document)).features().getFirst();
        assertThat(reopened).isEqualTo(sketch);
        var geometry = ((Feature.Constrained) reopened.profile()).geometry();
        var solved = SketchSolver.solve(geometry).requireSolved();
        assertThat(solved.entity(circle.id())).isEqualTo(circle);
        assertThat(solved.entity(point.id()).point(Part.POINT).distance(circle.point(center)))
                .isLessThan(1e-6);
        assertThat(Sketches.drag(solved, center, new Vec(20, 20)).requireSolved())
                .isEqualTo(solved);
        assertThat(Sketches.dragCurve(solved, circle.id(), new Vec(13, 5), new Vec(18, 5))
                        .requireSolved())
                .isEqualTo(solved);
    }

    @Test
    void preservesSnapshotProjectionsAndReportsMissingLinkedOutputs() {
        var snapshot = Sketches.entity("body-projection-123", Kind.LINE, true, 0, 0, 12, 0);
        var legacy = new SketchGeometry(List.of(snapshot), List.of(), List.of());
        assertThat(BodyProjection.refresh(legacy, Transform.IDENTITY, List.of(), source -> new double[0]))
                .isSameAs(legacy);

        double[] samples = {1, 0, 0, 0, 1, 6, 0, 0, 1, 12, 0, 0};
        var linked = new SketchGeometry(
                BodyProjection.edges(SOURCE, Transform.IDENTITY, samples, List.of()), List.of(), List.of());
        var another = new Feature.BodyRef(SOURCE.featureId(), "another");
        assertThatThrownBy(
                        () -> BodyProjection.refresh(linked, Transform.IDENTITY, List.of(another), source -> samples))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Projected body output is missing");
    }
}
