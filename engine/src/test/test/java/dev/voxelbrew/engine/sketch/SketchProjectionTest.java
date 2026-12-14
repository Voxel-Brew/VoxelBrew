package dev.voxelbrew.engine.sketch;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.UuidGenerator;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import java.util.List;
import org.junit.jupiter.api.Test;

class SketchProjectionTest {
    @Test
    void preservesACircleAndItsCenterOnParallelPlanes() {
        var plane = new Feature.Plane(
                "source", 0, Transform.translation(5, 2, 9).compose(Transform.rotation(0, 0, 90)), null);
        var sketch = new Feature.Sketch("sketch", "profile", plane, new Feature.Circle(3, 4, 8));
        var ids = new UuidGenerator();
        var destination = Feature.Plane.origin("XY");
        var result = SketchProjection.entities(sketch, destination, List.of(), ids);
        assertThat(result).hasSize(1);
        var circle = result.getFirst();
        assertThat(circle.kind()).isEqualTo(Kind.CIRCLE);
        assertThat(circle.point(Part.CENTER).distance(new Vec(1, 5))).isLessThan(1e-10);
        assertThat(circle.value(2)).isEqualTo(4);
        assertThat(circle.construction()).isTrue();
        assertThat(Sketches.projected(circle.id())).isTrue();
        assertThat(SketchProjection.entities(sketch, destination, result, ids)).isEmpty();
    }

    @Test
    void preservesTheCenterAndAxesOfATiltedCircle() {
        var plane = new Feature.Plane("tilted", 0, Transform.rotation(60, 0, 0), null);
        var sketch = new Feature.Sketch("sketch", "profile", plane, new Feature.Circle(3, 4, 8));
        var ellipse = SketchProjection.entities(sketch, Feature.Plane.origin("XY"), List.of(), new UuidGenerator())
                .getFirst();
        assertThat(ellipse.kind()).isEqualTo(Kind.ELLIPSE);
        assertThat(ellipse.point(Part.CENTER).distance(new Vec(3, 2))).isLessThan(1e-10);
        assertThat(ellipse.value(2)).isCloseTo(4, within(1e-10));
        assertThat(ellipse.value(3)).isCloseTo(2, within(1e-10));
    }

    @Test
    void edgeOnProjectionUsesTheSourcePlaneOffsetAndKeepsCollapsedPoints() {
        var source = Feature.Plane.origin("XY").withOffset(7);
        var circle = Sketches.entity("circle", Kind.CIRCLE, false, 8, 10, 4);
        var line = Sketches.entity("line", Kind.LINE, true, 2, 16, 5, 16);
        var geometry = new SketchGeometry(List.of(circle, line), List.of(), List.of(circle.id()));
        var sketch = new Feature.Sketch("sketch", "profile", source, new Feature.Constrained(geometry));
        var result = SketchProjection.entities(sketch, Feature.Plane.origin("YZ"), List.of(), new UuidGenerator());
        assertThat(result).extracting(Entity::kind).containsExactly(Kind.LINE, Kind.POINT);
        assertThat(result.getFirst().at(0).distance(new Vec(6, 7))).isLessThan(1e-10);
        assertThat(result.getFirst().at(1).distance(new Vec(14, 7))).isLessThan(1e-10);
        assertThat(result.getLast().point(Part.POINT)).isEqualTo(new Vec(16, 7));
    }
}
