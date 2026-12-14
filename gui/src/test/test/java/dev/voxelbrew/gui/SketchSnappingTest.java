package dev.voxelbrew.gui;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.sketch.*;
import dev.voxelbrew.engine.sketch.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class SketchSnappingTest {
    private static SketchGeometry geometry(Entity... entities) {
        return new SketchGeometry(List.of(entities), List.of(), List.of());
    }

    private static void assertOriginSnap(SketchTools.Tool tool, int index, Vec... points) {
        var input = SketchTools.add(
                geometry(), tool, "shape", List.of(points), List.of(), SketchTools.Options.defaults(tool));
        var snaps = new ArrayList<SketchSnapping.Snap>(Collections.nCopies(points.length, null));
        snaps.set(index, new SketchSnapping.Snap(ORIGIN, points[index]));
        var snapped = SketchSnapping.constrain(input, input.entities(), "shape", tool, snaps);
        assertThat(snapped.constraints())
                .as(tool.name())
                .anySatisfy(c -> assertThat(c.refs()).contains(ORIGIN));
        assertThat(snapped.boundary()).isEqualTo(input.boundary());
        assertThat(SketchSolver.solve(snapped).solved()).as(tool.name()).isTrue();
    }

    @Test
    void axisSnapUsesTheDrawingCenterAndAScreenSpaceTolerance() {
        var center = new Vec(12, -7);
        assertThat(SketchSnapping.axis(center, new Vec(-4, -7.3), 10, false)).isEqualTo(new Vec(-4, -7));
        assertThat(SketchSnapping.axis(center, new Vec(12.3, 8), 10, false)).isEqualTo(new Vec(12, 8));
        assertThat(SketchSnapping.axis(center, new Vec(12.3, 8), 20, false)).isEqualTo(new Vec(12.3, 8));
        assertThat(SketchSnapping.axis(center, new Vec(16, 8), 20, true)).isEqualTo(new Vec(12, 8));
    }

    @Test
    void pointsWinOverCurvesAndToleranceUsesScreenPixels() {
        var line = Sketches.entity("line", Kind.LINE, false, 10, 10, 30, 10);
        var g = geometry(line);
        var snap = SketchSnapping.find(g, new Vec(10.5, 10.1), 10);
        assertThat(snap.ref()).isEqualTo(line.ref(Part.START));
        assertThat(snap.position()).isEqualTo(new Vec(10, 10));
        assertThat(SketchSnapping.find(g, new Vec(20, 10.5), 10).ref()).isEqualTo(line.ref());
        assertThat(SketchSnapping.find(g, new Vec(20, 10.5), 20)).isNull();
        assertThat(SketchSnapping.find(g, new Vec(.1, .1), 10).ref()).isEqualTo(ORIGIN);
        assertThat(SketchSnapping.find(g, new Vec(35, 10), 10)).isNull();
    }

    @Test
    void circleRimSnapDistinguishesTheRimFromTheCenterOfASmallCircle() {
        var circle = Sketches.entity("circle", Kind.CIRCLE, false, 20, 20, 1.5);
        var g = geometry(circle);
        var center = circle.point(Part.CENTER);
        var rim = circle.at(0);
        assertThat(SketchSnapping.findWithCircleRim(g.entities(), rim, 4))
                .isEqualTo(new SketchSnapping.Snap(circle.ref(), rim));
        assertThat(SketchSnapping.findWithCircleRim(g.entities(), center, 4))
                .isEqualTo(new SketchSnapping.Snap(circle.ref(Part.CENTER), center));
        assertThat(SketchSnapping.find(g, rim, 4).ref()).isEqualTo(circle.ref(Part.CENTER));
    }

    @Test
    void rectangleAnchorsEitherClickedCornerInEveryQuadrant() {
        var origin = new Vec(0, 0);
        for (double x : new double[] {-30, 30}) {
            for (double y : new double[] {-20, 20}) {
                var other = new Vec(x, y);
                assertOriginSnap(SketchTools.Tool.RECTANGLE_TWO_POINT, 0, origin, other);
                assertOriginSnap(SketchTools.Tool.RECTANGLE_TWO_POINT, 1, other, origin);
            }
        }
    }

    @Test
    void originSnapsBindShapePointsAndCircumferences() {
        var origin = new Vec(0, 0);
        var a = new Vec(10, 0);
        var b = new Vec(10, 10);
        var c = new Vec(0, 10);
        assertOriginSnap(SketchTools.Tool.RECTANGLE_THREE_POINT, 0, origin, a, b);
        assertOriginSnap(SketchTools.Tool.RECTANGLE_CENTER, 1, b, origin);
        assertOriginSnap(SketchTools.Tool.CIRCLE_CENTER, 0, origin, a);
        assertOriginSnap(SketchTools.Tool.CIRCLE_CENTER, 1, a, origin);
        assertOriginSnap(SketchTools.Tool.CIRCLE_TWO_POINT, 0, origin, a);
        assertOriginSnap(SketchTools.Tool.CIRCLE_THREE_POINT, 2, a, b, origin);
        assertOriginSnap(SketchTools.Tool.ARC_CENTER, 1, a, origin, b);
        assertOriginSnap(SketchTools.Tool.ARC_THREE_POINT, 2, a, c, origin);
        assertOriginSnap(SketchTools.Tool.POLYGON_INSCRIBED, 1, a, origin);
        assertOriginSnap(SketchTools.Tool.POLYGON_EDGE, 0, origin, a, b);
        assertOriginSnap(SketchTools.Tool.ELLIPSE, 1, a, origin, b);
        assertOriginSnap(SketchTools.Tool.CONIC, 2, a, b, origin);
        assertOriginSnap(SketchTools.Tool.FIT_SPLINE, 1, a, origin, b, c);
        assertOriginSnap(SketchTools.Tool.CONTROL_SPLINE, 1, a, origin, b, c);
        assertOriginSnap(SketchTools.Tool.TEXT, 0, origin);
        assertOriginSnap(SketchTools.Tool.SLOT_CENTER_TO_CENTER, 0, origin, a, new Vec(5, 2));
        assertOriginSnap(SketchTools.Tool.SLOT_OVERALL, 0, origin, a, new Vec(5, 2));
        assertOriginSnap(SketchTools.Tool.SLOT_ARC_CENTER, 1, a, origin, b, new Vec(10, 8));
        assertOriginSnap(SketchTools.Tool.SLOT_ARC_THREE_POINT, 2, a, c, origin, new Vec(10, 8));
    }

    @Test
    void originSnapsBindCentersOfShapesMadeFromMultipleEntities() {
        var origin = new Vec(0, 0);
        var a = new Vec(10, 0);
        var b = new Vec(15, 10);
        assertOriginSnap(SketchTools.Tool.RECTANGLE_CENTER, 0, origin, b);
        assertOriginSnap(SketchTools.Tool.POLYGON_INSCRIBED, 0, origin, a);
        assertOriginSnap(SketchTools.Tool.POLYGON_CIRCUMSCRIBED, 0, origin, a);
        assertOriginSnap(SketchTools.Tool.SLOT_CENTER_POINT, 0, origin, a, new Vec(5, 2));
    }

    @Test
    void curveSnapsLieOnExactGeometryAndProduceSatisfiedConstraints() {
        var curves = List.of(
                Sketches.entity("circle", Kind.CIRCLE, false, 20, 20, 10),
                Sketches.entity("arc", Kind.ARC, false, 20, 20, 10, .2, 2),
                Sketches.entity("spline", Kind.SPLINE, false, 10, 10, 15, 30, 25, 30, 30, 10),
                Sketches.entity("ellipse", Kind.ELLIPSE, false, 20, 20, 10, 5, .2));
        for (var curve : curves) {
            var expected = curve.at(.37);
            var snap = SketchSnapping.find(geometry(curve), expected, 100);
            assertThat(snap).as(curve.kind().name()).isNotNull();
            assertThat(snap.ref()).isEqualTo(curve.ref());
            assertThat(expected.distance(snap.position()) < 1e-7).isTrue();
            var p = snap.position();
            var line = Sketches.entity("new", Kind.LINE, false, 40, 40, p.x(), p.y());
            var g = geometry(curve, line);
            g = g.add(SketchConstraints.create(g, "snap", Type.COINCIDENT, List.of(line.ref(Part.END), snap.ref()), 0));
            assertThat(SketchSolver.solve(g).solved()).as(curve.kind().name()).isTrue();
        }
    }

    @Test
    void finiteArcsDoNotSnapToTheirInvisibleExtension() {
        var arc = Sketches.entity("arc", Kind.ARC, false, 20, 20, 10, 0, Math.PI / 2);
        assertThat(SketchSnapping.find(geometry(arc), new Vec(10, 20), 10)).isNull();
    }
}
