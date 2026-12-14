package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.UuidGenerator;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BodyProjectionTest {
    @Test
    void projectsThroughTheSketchFrameAndMergesCoincidentEdges() {
        var plane = Feature.Plane.origin("YZ");
        double[] samples = {
            1, 0, 10, 4, 1, 0, 15, 4, 1, 0, 20, 4,
            2, 8, 20, 4, 2, 8, 15, 4, 2, 8, 10, 4,
            3, 0, 10, 4, 3, 4, 10, 4, 3, 8, 10, 4
        };
        var ids = new UuidGenerator();
        var edges = BodyProjection.edges(plane.frame(), samples, List.of(), ids);
        assertThat(edges).hasSize(1);
        var edge = edges.getFirst();
        assertThat(edge.kind()).isEqualTo(Kind.LINE);
        assertThat(edge.construction()).isTrue();
        assertThat(edge.at(0)).isEqualTo(new Vec(10, 4));
        assertThat(edge.at(1)).isEqualTo(new Vec(20, 4));
        assertThat(BodyProjection.edges(plane.frame(), samples, edges, ids)).isEmpty();
    }

    @Test
    void projectedCircleStaysFixedWhenConstrainedOrDragged() throws IOException {
        var samples = new ArrayList<Double>();
        for (int i = 0; i <= 8; i++) {
            double angle = i * Math.PI / 4;
            samples.addAll(List.of(1.0, 10 + 3 * Math.cos(angle), 5 + 3 * Math.sin(angle), 12.0));
        }
        var circle = BodyProjection.edges(
                        Transform.IDENTITY,
                        samples.stream().mapToDouble(Double::doubleValue).toArray(),
                        List.of(),
                        new UuidGenerator())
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
}
