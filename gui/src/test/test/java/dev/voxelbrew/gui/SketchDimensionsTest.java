package dev.voxelbrew.gui;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import java.util.List;
import org.junit.jupiter.api.Test;

class SketchDimensionsTest {
    @Test
    void concentricRimsMeasureAlongTheSameRadiusInEitherOrder() {
        var inner = new Entity("sketch-projection-inner", Kind.CIRCLE, List.of(3., 4., 2.), true);
        var outer = new Entity("outer", Kind.CIRCLE, List.of(3., 4., 9.), false);
        var g = new SketchGeometry(List.of(inner, outer), List.of(), List.of());
        var label = new Vec(3, -8);
        var refs = List.of(inner.ref(), outer.ref());
        for (var order : List.of(refs, refs.reversed())) {
            assertThat(SketchDimensions.measure(g, order, label))
                    .isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE, 7));
            var gap = new Constraint("gap", Type.DISTANCE, order, List.of(7., label.x(), label.y()));
            var ends = SketchDimensions.endpoints(gap, g);
            assertThat(List.of(ends.start(), ends.end())).containsExactlyInAnyOrder(new Vec(3, 2), new Vec(3, -5));
        }
        var offset = g.replace(new Entity("outer", Kind.CIRCLE, List.of(4., 4., 9.), false));
        assertThatThrownBy(() -> SketchDimensions.measure(offset, refs, label))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void angleArcUsesTheExtendedIntersectionAndOnlyHitsTheDisplayedSector() {
        var a = new Entity("a", Kind.LINE, List.of(5., 2., 12., 2.), false);
        var b = new Entity("b", Kind.LINE, List.of(3., 6., 3., 12.), false);
        var label = new Vec(6, 6);
        var arc = SketchDimensions.angleArc(a, b, label, 1);
        assertThat(arc.center()).isEqualTo(new Vec(3, 2));
        assertThat(arc.radius()).isEqualTo(5);
        assertThat(arc.sweep()).isEqualTo(Math.PI / 2);
        assertThat(arc.hit(label, .1)).isTrue();
        assertThat(arc.hit(new Vec(0, -2), .1)).isFalse();
        assertThat(arc.hit(new Vec(5.5, 4.5), .1)).isFalse();
        assertThat(SketchDimensions.angleArc(b, a, label, 1).sweep()).isEqualTo(-Math.PI / 2);
        assertThat(SketchDimensions.angleArc(a, b, new Vec(0, 6), 1).hit(new Vec(0, 6), .1))
                .isTrue();
    }

    @Test
    void oppositeSectorPreservesTheDirectedObtuseAngle() {
        var a = new Entity("a", Kind.LINE, List.of(0., 0., 10., 0.), false);
        var b = new Entity("b", Kind.LINE, List.of(0., 0., -10., 10.), false);
        var arc = SketchDimensions.angleArc(a, b, new Vec(-1, -1), 5);
        assertThat(arc.sweep()).isCloseTo(3 * Math.PI / 4, within(1e-10));
        assertThat(arc.hit(new Vec(-3, -4), .1)).isTrue();
        assertThat(SketchDimensions.angleArc(a, a, new Vec(1, 1), 1)).isNull();
    }

    @Test
    void labelsFollowEachProjectedArrowAndStayReadableAfterEveryQuarterTurn() {
        for (boolean clockwise : List.of(true, false)) {
            var view = SketchViewBasis.DEFAULT;
            for (int turn = 0; turn < 4; turn++) {
                for (var arrow : List.of(new Vec(1, 0), new Vec(0, 1), new Vec(-3, 4), new Vec(3, -4))) {
                    var projected = view.project(arrow);
                    double dx = projected.x(), dy = -projected.y();
                    var baseline = SketchEditor.dimensionBaseline(dx, dy);
                    assertThat(baseline.x() * dy - baseline.y() * dx).isCloseTo(0, within(1e-10));
                    assertThat(Math.hypot(baseline.x(), baseline.y())).isCloseTo(1, within(1e-10));
                    assertThat(baseline.x() > 0 || (baseline.x() == 0 && baseline.y() < 0))
                            .isTrue();
                }
                view = view.quarterTurn(clockwise);
            }
        }
        assertThat(SketchEditor.dimensionBaseline(0, 0)).isEqualTo(new Vec(1, 0));
    }

    @Test
    void keyboardSizesCreateEditableConstraintsOnlyForEnteredFields() {
        var g = dev.voxelbrew.engine.sketch.Sketches.rectangle("r", 0, 0, 20, 8, false);
        for (var shape : List.of(SketchSizeEntry.Shape.RECTANGLE, SketchSizeEntry.Shape.CENTER_RECTANGLE)) {
            var sizes = new SketchSizeEntry.Dimensions(
                    shape, new SketchSizeEntry.Size(20, "=10 * 2"), new SketchSizeEntry.Size(8, "8"));
            var constraints = sizes.apply(g, "r").constraints().stream()
                    .filter(c -> c.type().dimension())
                    .toList();
            assertThat(constraints).extracting(c -> c.values().getFirst()).containsExactly(20., 8.);
            var parameters = sizes.bind(ParameterSet.empty(), "sketch", "r");
            assertThat(parameters.binding(new ParameterSet.Target(
                            "sketch", "constraint:" + constraints.getFirst().id())))
                    .isEqualTo("=10 * 2");
            assertThat(parameters.binding(new ParameterSet.Target(
                            "sketch", "constraint:" + constraints.getLast().id())))
                    .isEmpty();
        }
        var line = new Entity("line", Kind.LINE, List.of(0., 0., -3., 4.), false);
        var circle = new Entity("circle", Kind.CIRCLE, List.of(1., 2., 6.), false);
        var curves = new SketchGeometry(List.of(line, circle), List.of(), List.of());
        var length = new SketchSizeEntry.Dimensions(SketchSizeEntry.Shape.LINE, new SketchSizeEntry.Size(5, "5"), null)
                .apply(curves, "line");
        assertThat(length.constraints())
                .singleElement()
                .satisfies(c -> assertThat(c.values()).containsExactly(5.));
        var angle = new SketchSizeEntry.Dimensions(SketchSizeEntry.Shape.LINE, null, new SketchSizeEntry.Size(45, "45"))
                .apply(curves, "line");
        assertThat(angle.constraints())
                .singleElement()
                .satisfies(c -> assertThat(c.type()).isEqualTo(Type.ANGLE));
        var radius = new SketchSizeEntry.Dimensions(
                        SketchSizeEntry.Shape.CIRCLE, new SketchSizeEntry.Size(6, "6"), null)
                .apply(curves, "circle");
        assertThat(radius.constraints())
                .singleElement()
                .satisfies(c -> assertThat(c.values()).containsExactly(6.));
    }

    @Test
    void standalonePointsAndEndpointsSupportTruePointToPointDistance() {
        var a = new Entity("a", Kind.POINT, List.of(10., 10.), false);
        var b = new Entity("b", Kind.POINT, List.of(40., 50.), false);
        var g = new SketchGeometry(List.of(a, b), List.of(), List.of());
        var refs = SketchDimensions.references(g, List.of(a.ref(), b.ref()));
        assertThat(refs).isEqualTo(List.of(a.ref(Part.POINT), b.ref(Part.POINT)));
        var measured = SketchDimensions.measure(g, List.of(a.ref(), b.ref()), new Vec(25, 30));
        assertThat(measured).isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE, 50));
        var c = dev.voxelbrew.engine.sketch.SketchConstraints.create(g, "distance", measured.type(), refs, 60);
        var solved = dev.voxelbrew.engine.sketch.SketchSolver.solve(g.add(c));
        assertThat(solved.solved()).isTrue();
        assertThat(solved.geometry()
                        .point(refs.get(0))
                        .distance(solved.geometry().point(refs.get(1))))
                .isCloseTo(60, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void parallelLinesMeasureSeparationInsteadOfAnAngle() {
        var a = new Entity("a", Kind.LINE, List.of(0., 0., 0., 40.), false);
        var b = new Entity("b", Kind.LINE, List.of(60., 40., 60., 0.), false);
        var g = new SketchGeometry(List.of(a, b), List.of(), List.of());
        assertThat(SketchDimensions.measure(g, List.of(a.ref(), b.ref()), new Vec(30, -10)))
                .isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE, 60));
    }

    @Test
    void centerDistanceProjectsOntoAnInclinedLineInEitherSelectionOrder() {
        var line = new Entity("line", Kind.LINE, List.of(0., 0., 4., 3.), false);
        var circle = new Entity("circle", Kind.CIRCLE, List.of(5., 10., 2.), false);
        var g = new SketchGeometry(List.of(line, circle), List.of(), List.of());
        for (var refs :
                List.of(List.of(line.ref(), circle.ref(Part.CENTER)), List.of(circle.ref(Part.CENTER), line.ref()))) {
            assertThat(SketchDimensions.measure(g, refs, new Vec(0, 0)).value()).isCloseTo(5, within(1e-9));
            var constraint =
                    dev.voxelbrew.engine.sketch.SketchConstraints.create(g, "center-distance", Type.DISTANCE, refs, 8);
            var solved = dev.voxelbrew.engine.sketch.SketchSolver.solve(g.add(constraint));
            assertThat(solved.solved()).isTrue();
            assertThat(SketchDimensions.measure(solved.geometry(), refs, new Vec(0, 0))
                            .value())
                    .isCloseTo(8, within(1e-6));
            assertThat(solved.geometry().entity("circle").value(2)).isCloseTo(2, within(1e-9));
        }
    }

    @Test
    void circleClearanceUsesTheRimInEitherSelectionOrder() {
        var line = new Entity("line", Kind.LINE, List.of(0., 0., 0., 40.), false);
        var circle = new Entity("circle", Kind.CIRCLE, List.of(10., 10., 3.), false);
        var g = new SketchGeometry(List.of(line, circle), List.of(), List.of());
        for (var refs : List.of(List.of(line.ref(), circle.ref()), List.of(circle.ref(), line.ref()))) {
            assertThat(SketchDimensions.measure(g, refs, new Vec(0, 10)))
                    .isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE, 7));
            var constraint = dev.voxelbrew.engine.sketch.SketchConstraints.create(g, "gap", Type.DISTANCE, refs, 5);
            var solved = dev.voxelbrew.engine.sketch.SketchSolver.solve(g.add(constraint));
            assertThat(solved.solved()).isTrue();
            assertThat(SketchDimensions.measure(solved.geometry(), refs, new Vec(0, 10))
                            .value())
                    .isCloseTo(5, within(1e-6));
        }
    }

    @Test
    void inferredRadiusDrivesTheRealSketchSolver() {
        var circle = new Entity("circle", Kind.CIRCLE, List.of(10., 10., 3.), false);
        var g = new SketchGeometry(List.of(circle), List.of(), List.of());
        var measurement = SketchDimensions.measure(g, List.of(circle.ref()), new Vec(20, 20));
        var constraint = dev.voxelbrew.engine.sketch.SketchConstraints.create(
                g, "radius", measurement.type(), List.of(circle.ref()), 12);
        var solved = dev.voxelbrew.engine.sketch.SketchSolver.solve(g.add(constraint));
        assertThat(solved.solved()).as(solved.problems().toString()).isTrue();
        assertThat(solved.geometry().entity("circle").value(2))
                .isCloseTo(12, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void measuresRadiusFromTheCenterAndRimOfTheSameCircleInEitherOrder() {
        var circle = new Entity("circle", Kind.CIRCLE, List.of(10., 10., 3.), false);
        var other = new Entity("other", Kind.CIRCLE, List.of(20., 10., 2.), false);
        var g = new SketchGeometry(List.of(circle, other), List.of(), List.of());
        var position = new Vec(20, 20);
        var refs = List.of(circle.ref(), circle.ref(Part.CENTER));
        for (var order : List.of(refs, refs.reversed())) {
            assertThat(SketchDimensions.measure(g, order, position))
                    .isEqualTo(new SketchDimensions.Measurement(Type.RADIUS, 3));
            assertThat(SketchDimensions.drivingReferences(g, order, Type.RADIUS))
                    .containsExactly(circle.ref());
        }
        assertThatThrownBy(() -> SketchDimensions.measure(g, List.of(circle.ref(), other.ref(Part.CENTER)), position))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void infersArcRadiusAndDirectedAngle() {
        var arc = new Entity("arc", Kind.ARC, List.of(0., 0., 5., 0., Math.PI), false);
        var a = new Entity("a", Kind.LINE, List.of(0., 0., 10., 0.), false);
        var b = new Entity("b", Kind.LINE, List.of(0., 0., 0., 10.), false);
        var g = new SketchGeometry(List.of(arc, a, b), List.of(), List.of());
        assertThat(SketchDimensions.measure(g, List.of(arc.ref()), new Vec(20, 20)))
                .isEqualTo(new SketchDimensions.Measurement(Type.RADIUS, 5));
        assertThat(SketchDimensions.measure(g, List.of(a.ref(), b.ref()), new Vec(20, 20)))
                .isEqualTo(new SketchDimensions.Measurement(Type.ANGLE, 90));
    }

    @Test
    void infersLineCircleAndPositivePointMeasurements() {
        var line = new Entity("line", Kind.LINE, List.of(0., 0., 30., 40.), false);
        var circle = new Entity("circle", Kind.CIRCLE, List.of(10., 10., 3.), false);
        var g = new SketchGeometry(List.of(line, circle), List.of(), List.of());
        assertThat(SketchDimensions.measure(g, List.of(line.ref()), new Vec(20, 60)))
                .isEqualTo(new SketchDimensions.Measurement(Type.LENGTH, 50));
        assertThat(SketchDimensions.measure(g, List.of(circle.ref()), new Vec(20, 60)))
                .isEqualTo(new SketchDimensions.Measurement(Type.RADIUS, 3));
        var refs = List.of(line.ref(Part.END), line.ref(Part.START));
        assertThat(SketchDimensions.measure(g, refs, new Vec(15, 60)))
                .isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE_X, 30));
        assertThat(SketchDimensions.measure(g, refs, new Vec(50, 20)))
                .isEqualTo(new SketchDimensions.Measurement(Type.DISTANCE_Y, 40));
        for (var order : List.of(refs, refs.reversed())) {
            for (var position : List.of(new Vec(15, 60), new Vec(50, 20))) {
                var measurement = SketchDimensions.measure(g, order, position);
                var constraint = dev.voxelbrew.engine.sketch.SketchConstraints.create(
                        g,
                        "dimension",
                        measurement.type(),
                        SketchDimensions.drivingReferences(g, order, measurement.type()),
                        measurement.value());
                assertThat(dev.voxelbrew.engine.sketch.SketchConstraints.residuals(g, constraint))
                        .containsExactly(0.0);
            }
        }
        assertThatThrownBy(() -> SketchDimensions.measure(g, List.of(), new Vec(0, 0)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
