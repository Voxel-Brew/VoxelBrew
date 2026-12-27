package dev.voxelbrew.engine.geometry;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.geometry.Bounds;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.mesh.MeshValidation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@SuppressWarnings("deprecation")
class NativeKernelTest {
    private static final double VOLUME_TOLERANCE_MM3 = 0.01;

    private static final double BOUNDS_TOLERANCE_MM = 0.001;

    private static void assertBounds(Bounds expected, Bounds actual) {
        assertThat(new double[] {
                    actual.minX(), actual.minY(), actual.minZ(), actual.maxX(), actual.maxY(), actual.maxZ()
                })
                .usingComparatorWithPrecision(BOUNDS_TOLERANCE_MM)
                .containsExactly(new double[] {
                    expected.minX(), expected.minY(), expected.minZ(), expected.maxX(), expected.maxY(), expected.maxZ()
                });
    }

    private static List<PlanarProfile.Segment> circleLoop(double x, double y, double radius, boolean reversed) {
        return List.of(new PlanarProfile.Segment(PlanarProfile.Kind.CIRCLE, List.of(x, y, radius), reversed));
    }

    private static PlanarProfile steppedRailProfile(double innerRadius, boolean faceted, double offset) {
        double x = 110;
        double y = 100;
        double radius = 19.4;
        double right = x + radius;
        double top = y + radius;
        double bottom = y - 84.85;
        double left = x - 79.85;
        double innerRight = x + innerRadius;
        double innerTop = y + innerRadius;
        var outline = new ArrayList<PlanarProfile.Segment>();
        if (faceted) {
            double shoulder = Math.sqrt(2) * (radius + offset) - radius;
            outline.add(line(right, bottom, right, y + shoulder));
            outline.add(line(right, y + shoulder, x + shoulder, top));
            outline.add(line(x + shoulder, top, left, top));
        } else {
            outline.add(line(right, bottom, right, y));
            outline.add(quarterArc(x, y, radius, false));
            outline.add(line(x, top, left, top));
        }
        outline.add(line(left, top, left, innerTop));
        outline.add(line(left, innerTop, x, innerTop));
        outline.add(quarterArc(x, y, innerRadius, true));
        outline.add(line(innerRight, y, innerRight, bottom));
        outline.add(line(innerRight, bottom, right, bottom));
        return new PlanarProfile(List.of(outline));
    }

    private static PlanarProfile.Segment line(double x1, double y1, double x2, double y2) {
        return new PlanarProfile.Segment(PlanarProfile.Kind.LINE, List.of(x1, y1, x2, y2), false);
    }

    private static PlanarProfile.Segment quarterArc(double x, double y, double radius, boolean reversed) {
        return new PlanarProfile.Segment(PlanarProfile.Kind.ARC, List.of(x, y, radius, 0.0, Math.PI / 2), reversed);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 0.25})
    void meshesLoftedRailAfterJoiningFacetedWall(double offset) {
        var skirt = steppedRailProfile(15.45, false, 0);
        var foot = steppedRailProfile(5.2, false, 0);
        var tip = steppedRailProfile(14.4, false, 0);
        var sections = List.<Solid.LoftSection>of(
                new Solid.LoftSection.Sketch(foot, Transform.translation(0, 0, 0.8)),
                new Solid.LoftSection.Sketch(tip, Transform.translation(0, 0, 10)));
        try (var base = Solid.profilePrism(skirt, -20, 20.8);
                var taper = Solid.loft(sections, true);
                var tapered = base.join(List.of(taper));
                var rim = Solid.profilePrism(tip, 10, 8);
                var rimmed = tapered.combine(List.of(rim), false);
                var wall = Solid.profilePrism(steppedRailProfile(15.45, true, offset), -20.6, 38.6);
                var walled = rimmed.combine(List.of(wall), false);
                var lip = Solid.profilePrism(steppedRailProfile(10, true, offset), -20.6, -3.6);
                var rail = walled.combine(List.of(lip), false)) {
            var report = MeshValidation.inspect(rail.tessellate(MeshOptions.DEFAULT));
            assertThat(report.closed()).as(report.toString()).isTrue();
        }
    }

    @Test
    void loftMatchesReorderedHolesAndRejectsAmbiguousPairings() {
        var outer = circleLoop(0, 0, 10, false);
        var left = circleLoop(-4, 0, 1, true);
        var right = circleLoop(4, 0, 1, true);
        var from = new Solid.LoftSection.Sketch(new PlanarProfile(List.of(outer, left, right)), Transform.IDENTITY);
        var end = Transform.translation(0, 0, 20);
        var to = new Solid.LoftSection.Sketch(new PlanarProfile(List.of(outer, right, left)), end);
        try (Solid loft = Solid.loft(List.of(from, to), false)) {
            assertThat(loft.volume()).isCloseTo(1960 * Math.PI, within(VOLUME_TOLERANCE_MM3));
            assertThat(loft.contains(0, 0, 10)).isTrue();
            assertThat(loft.contains(-4, 0, 10)).isFalse();
            assertThat(loft.contains(4, 0, 10)).isFalse();
        }
        var ambiguous = new Solid.LoftSection.Sketch(
                new PlanarProfile(List.of(outer, circleLoop(0, -4, 1, true), circleLoop(0, 4, 1, true))), end);
        assertThatThrownBy(() -> Solid.loft(List.of(from, ambiguous), false))
                .isInstanceOf(GeometryException.class)
                .hasMessageContaining("ambiguous loft hole correspondence");
    }

    @Test
    void loftPreservesHolesAndRejectsMismatchedSectionTopology() {
        var exterior = List.of(new PlanarProfile.Segment(PlanarProfile.Kind.CIRCLE, List.of(0.0, 0.0, 10.0), false));
        var interior = List.of(new PlanarProfile.Segment(PlanarProfile.Kind.CIRCLE, List.of(0.0, 0.0, 4.0), true));
        var profile = new PlanarProfile(List.of(exterior, interior));
        var from = new Solid.LoftSection.Sketch(profile, dev.voxelbrew.api.model.Transform.IDENTITY);
        var to = new Solid.LoftSection.Sketch(profile, dev.voxelbrew.api.model.Transform.translation(0, 0, 20));
        int before = NativeKernel.liveHandles();
        try (Solid loft = Solid.loft(List.of(from, to), false)) {
            assertThat(loft.volume())
                    .isCloseTo(1680 * Math.PI, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
            assertThat(loft.contains(0, 0, 10)).isFalse();
            assertThat(loft.contains(7, 0, 10)).isTrue();
        }
        var withoutHole = new Solid.LoftSection.Sketch(
                new PlanarProfile(List.of(exterior)), dev.voxelbrew.api.model.Transform.translation(0, 0, 20));
        assertThatThrownBy(() -> Solid.loft(List.of(from, withoutHole), true))
                .isInstanceOf(GeometryException.class)
                .hasMessageContaining("same number of holes");
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void bearingMountFilletsAndSubsequentCutsProducePrintableMeshes() {
        int before = NativeKernel.liveHandles();
        try (Solid box = Solid.rectanglePrism(0, 0, 0, 76, 52, 6);
                Solid rounded = box.edgeFinish(
                        true, 2, java.util.stream.IntStream.rangeClosed(1, 12).toArray());
                Solid cut1 = rounded.cutThroughCircle(9, 9, 6);
                Solid cut2 = cut1.cutThroughCircle(67, 9, 6);
                Solid cut3 = cut2.cutThroughCircle(67, 43, 6);
                Solid cut4 = cut3.cutThroughCircle(9, 43, 6);
                Solid bored = cut4.cutThroughCircle(38, 26, 20)) {
            for (var solid : java.util.List.of(rounded, cut1, cut2, cut3, cut4, bored)) {
                var mesh = solid.tessellate(dev.voxelbrew.api.model.mesh.MeshOptions.DEFAULT);
                var report = dev.voxelbrew.api.model.mesh.MeshValidation.inspect(mesh);
                assertThat(report.closed()).as(report.toString()).isTrue();
                for (int t = 0; t < mesh.triangleCount(); t++) {
                    assertThat(mesh.faceIndex(t) >= 0).isTrue();
                }
            }
            assertThat(bored.volume())
                    .isCloseTo(20786.053208586636, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void edgeFinishesAndShellProduceValidIndependentSolids() {
        int before = NativeKernel.liveHandles();
        try (Solid box = Solid.rectanglePrism(0, 0, 0, 20, 20, 10);
                Solid fillet = box.edgeFinish(true, 1, new int[] {1});
                Solid chamfer = box.edgeFinish(false, 1, new int[] {1});
                Solid shell = box.shell(1, 1)) {
            assertThat(fillet.volume() < box.volume()).isTrue();
            assertThat(chamfer.volume() < box.volume()).isTrue();
            assertThat(shell.volume() < box.volume()).isTrue();
            assertThat(shell.volume() > 0).isTrue();
            assertThat(box.volume()).isCloseTo(4000, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
            assertThat(box.faceEdges().length >= 2).isTrue();
            assertThat(box.faceEdges().length % 2).isEqualTo(0);
            assertThat(box.edgeSamples().length % 4).isEqualTo(0);
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void filletIdentifiesConflictingEdgesOnAChamferedBlock() {
        int before = NativeKernel.liveHandles();
        try (var box = Solid.rectanglePrism(0, 0, 0, 80, 45, 26)) {
            int[] faceEdges = box.faceEdges();
            var bottomEdges = new ArrayList<Integer>();
            for (int i = 0; i < faceEdges.length; i += 2) {
                if (faceEdges[i] == 4) bottomEdges.add(faceEdges[i + 1]);
            }
            try (var beveled = box.edgeFinish(
                    false,
                    0.45,
                    bottomEdges.stream().mapToInt(Integer::intValue).toArray())) {
                int[] perimeter = {5, 15, 20, 22};
                double beveledVolume = beveled.volume();
                for (int edge : perimeter) {
                    try (var rounded = beveled.edgeFinish(true, 1.25, new int[] {edge})) {
                        assertThat(rounded.volume()).isLessThan(beveledVolume);
                    }
                }
                assertThatThrownBy(
                                () -> beveled.edgeFinish(true, 1.25, perimeter).close())
                        .isInstanceOf(GeometryException.class)
                        .hasMessageContaining("edges 5 and 22 could not be filleted together at this radius");
                try (var rounded = beveled.edgeFinish(true, 0.2, perimeter)) {
                    assertThat(rounded.volume()).isLessThan(beveledVolume);
                    var report = MeshValidation.inspect(rounded.tessellate(MeshOptions.DEFAULT));
                    assertThat(report.closed()).as(report.toString()).isTrue();
                }
                assertThat(beveled.volume()).isCloseTo(beveledVolume, within(VOLUME_TOLERANCE_MM3));
            }
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void filletClosesTrimmedWiresOnAnExtrudedSketchWithNearlyCoincidentEndpoints() {
        // Concave and convex corners with the small endpoint residuals of a solved sketch.
        var lines = List.of(
                List.of(50.0, 0.0, 0.0, 0.0),
                List.of(50.0, 25.00000009, 50.0, 0.0),
                List.of(220.0, 25.00000009, 50.0, 25.00000009),
                List.of(220.0, -24.99999991, 220.0, 25.00000009),
                List.of(270.0, -24.99999992, 220.0, -24.99999991),
                List.of(270.0, 125.00000008, 270.0, -24.99999992),
                List.of(220.0, 125.00000009, 270.0, 125.00000008),
                List.of(220.0, 75.00000009, 220.0, 125.00000009),
                List.of(50.0, 75.00000009, 220.0, 75.00000009),
                List.of(50.0, 100.00000010, 50.0, 75.00000009),
                List.of(0.0, 100.00000010, 50.0, 100.00000010),
                List.of(0.0, 0.0, 0.0, 100.00000011));
        var outline = lines.stream()
                .map(line -> new PlanarProfile.Segment(PlanarProfile.Kind.LINE, line, true))
                .toList();
        int[] verticalEdges = {1, 2, 5, 9, 13, 17, 21, 25, 29, 33, 37, 41};
        int before = NativeKernel.liveHandles();
        try (var plate = Solid.profilePrism(new PlanarProfile(List.of(outline)), 0, 5);
                var rounded = plate.edgeFinish(true, 2, verticalEdges)) {
            var report = MeshValidation.inspect(rounded.tessellate(MeshOptions.DEFAULT));
            assertThat(report.closed()).as(report.toString()).isTrue();
            // Eight convex corners remove material and four concave corners add it.
            double expectedVolume = 105000 - 4 * (4 - Math.PI) * 5;
            assertThat(rounded.volume()).isCloseTo(expectedVolume, within(VOLUME_TOLERANCE_MM3));
            assertThat(plate.volume()).isCloseTo(105000, within(VOLUME_TOLERANCE_MM3));
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(doubles = {5, 8})
    void referencePlateUsesRealKernel(double thickness) {
        assertThat(Solid.kernelVersion()).isEqualTo("7.9.0");
        int before = NativeKernel.liveHandles();
        try (Solid plate = Solid.rectanglePrism(0, 0, 0, 60, 40, thickness);
                Solid drilled = plate.cutThroughCircle(10, 10, 4)) {
            double expected = (60 * 40 - 4 * Math.PI) * thickness;
            assertThat(drilled.volume()).isCloseTo(expected, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
            assertBounds(new Bounds(0, 0, 0, 60, 40, thickness), drilled.bounds());
            for (double fraction : new double[] {0.01, 0.5, 0.99}) {
                assertThat(drilled.contains(10, 10, thickness * fraction))
                        .as("hole must be open throughout")
                        .isFalse();
                assertThat(drilled.contains(13, 10, thickness * fraction))
                        .as("surrounding material must remain")
                        .isTrue();
            }
            assertThat(plate.volume())
                    .isCloseTo(2400 * thickness, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
            System.out.printf(
                    java.util.Locale.ROOT,
                    "OCCT %s thickness=%.1f mm volume=%.12f mm^3 expected=%.12f bounds=%s%n",
                    Solid.kernelVersion(),
                    thickness,
                    drilled.volume(),
                    expected,
                    drilled.bounds());
        }
        assertThat(NativeKernel.liveHandles()).as("all native owners released").isEqualTo(before);
    }

    @Test
    void offsetAndSignedExtrusion() {
        try (Solid positive = Solid.rectanglePrism(0, 0, 12, 60, 40, 5);
                Solid negative = Solid.rectanglePrism(0, 0, 12, 60, 40, -3)) {
            assertBounds(new Bounds(0, 0, 12, 60, 40, 17), positive.bounds());
            assertBounds(new Bounds(0, 0, 9, 60, 40, 12), negative.bounds());
            assertThat(negative.volume()).isCloseTo(7200, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
        }
    }

    @Test
    void resultSurvivesSourceCloseAndCloseIsIdempotent() {
        int before = NativeKernel.liveHandles();
        Solid result;
        try (Solid source = Solid.rectanglePrism(0, 0, 0, 60, 40, 8)) {
            result = source.cutThroughCircle(10, 10, 4);
        }
        try (result) {
            assertThat(result.volume())
                    .isCloseTo((2400 - 4 * Math.PI) * 8, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
        }
        result.close();
        assertThatThrownBy(result::volume).isInstanceOf(IllegalStateException.class);
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void invalidDimensionsAreRejectedBeforeAllocating() {
        int before = NativeKernel.liveHandles();
        for (double bad : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThatThrownBy(() -> Solid.rectanglePrism(0, 0, 0, bad, 40, 5))
                    .isInstanceOf(IllegalArgumentException.class);
            try (Solid plate = Solid.rectanglePrism(0, 0, 0, 60, 40, 5)) {
                assertThatThrownBy(() -> plate.cutThroughCircle(10, 10, bad))
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void nativeFailuresBecomeJavaDiagnostics() {
        GeometryException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> NativeKernel.volume(Long.MAX_VALUE), GeometryException.class);
        assertThat(error.getMessage().contains("volume: unknown or closed solid handle"))
                .isTrue();
        error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> NativeKernel.rectanglePrism(0, 0, 0, -1, 40, 5), GeometryException.class);
        assertThat(error.getMessage().contains("rectangle extrusion")).isTrue();
        int before = NativeKernel.liveHandles();
        try (Solid plate = Solid.rectanglePrism(0, 0, 0, 60, 40, 5)) {
            error = org.assertj.core.api.Assertions.catchThrowableOfType(
                    () -> plate.cutThroughCircle(30, 20, 1000), GeometryException.class);
            assertThat(error.getMessage().contains("exactly one solid")).isTrue();
            assertThat(plate.volume()).isCloseTo(12000, org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }

    @Test
    void concurrentDocumentsReleaseIndependentNativeOwners() throws Exception {
        int before = NativeKernel.liveHandles();
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Callable<Void>>();
            for (int worker = 0; worker < 4; worker++) {
                jobs.add(() -> {
                    for (int revision = 0; revision < 10; revision++) {
                        double thickness = 5 + revision;
                        try (Solid plate = Solid.rectanglePrism(0, 0, 0, 60, 40, thickness);
                                Solid drilled = plate.cutThroughCircle(10, 10, 4)) {
                            assertThat(drilled.volume())
                                    .isCloseTo(
                                            (2400 - 4 * Math.PI) * thickness,
                                            org.assertj.core.data.Offset.offset(VOLUME_TOLERANCE_MM3));
                        }
                    }
                    return null;
                });
            }
            for (var future : executor.invokeAll(jobs)) {
                future.get();
            }
        }
        assertThat(NativeKernel.liveHandles()).isEqualTo(before);
    }
}
