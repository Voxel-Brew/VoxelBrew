package dev.voxelbrew.engine.printing;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.mesh.MeshData;
import dev.voxelbrew.api.model.printing.MeshGeometry;
import dev.voxelbrew.api.model.printing.SupportVolume;
import dev.voxelbrew.engine.model.*;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Analytic mesh fixtures: no kernel, display, native libraries or external processes. */
class PrintOrientationTest {
    private MeshData box() {
        return MeshGeometry.box(new SupportVolume("box", "part", SupportVolume.Role.SOLID_SUPPORT, 0, 0, 0, 60, 40, 8));
    }

    private BodyInstance source() {
        return new BodyInstance(
                "instance", "body", Transform.translation(20, 30, 7).compose(Transform.rotation(0, 0, 35)));
    }

    @Test
    void zeroRotationRetainsTheOriginalInstance() {
        var source = source();
        assertThat(PrintOrientation.rotate(source, box(), 0, 0, false)).isSameAs(source);
    }

    @Test
    void rotationPreservesIdentityCenterAndBedClearanceWithoutMutatingInputs() {
        var source = source();
        var mesh = box();
        var matrix = source.transform().matrix();
        var vertices = mesh.vertices();
        var before = MeshGeometry.bounds(MeshGeometry.transform(mesh, source.transform()));
        var result = PrintOrientation.rotate(source, mesh, 0, 90, false);
        var after = MeshGeometry.bounds(MeshGeometry.transform(mesh, result.transform()));
        assertThat(result.id()).isEqualTo(source.id());
        assertThat(result.bodyId()).isEqualTo(source.bodyId());
        assertThat(after.minZ()).isCloseTo(before.minZ(), org.assertj.core.data.Offset.offset(1e-8));
        assertThat((after.minX() + after.maxX()) / 2)
                .isCloseTo((before.minX() + before.maxX()) / 2, org.assertj.core.data.Offset.offset(1e-8));
        assertThat((after.minY() + after.maxY()) / 2)
                .isCloseTo((before.minY() + before.maxY()) / 2, org.assertj.core.data.Offset.offset(1e-8));
        assertThat(source.transform().matrix()).containsExactly(matrix);
        assertThat(mesh.vertices()).containsExactly(vertices);
    }

    @Test
    void localAndWorldAxesProduceDifferentOrientationsForAnAlreadyRotatedObject() {
        var source = source();
        var mesh = box();
        var world = PrintOrientation.rotate(source, mesh, 0, 90, false);
        var local = PrintOrientation.rotate(source, mesh, 0, 90, true);
        var worldBounds = MeshGeometry.bounds(MeshGeometry.transform(mesh, world.transform()));
        var localBounds = MeshGeometry.bounds(MeshGeometry.transform(mesh, local.transform()));
        assertThat(Math.abs(worldBounds.maxZ() - localBounds.maxZ()) > 1).isTrue();
        assertThat(localBounds.minZ()).isCloseTo(7, org.assertj.core.data.Offset.offset(1e-8));
        assertThat(worldBounds.minZ()).isCloseTo(7, org.assertj.core.data.Offset.offset(1e-8));
    }

    @Test
    void invalidAxesAndNonfiniteAnglesAreRejectedBeforeGeometryWork() {
        var source = source();
        var mesh = box();
        for (int axis : new int[] {-1, 3}) {
            assertThatThrownBy(() -> PrintOrientation.rotate(source, mesh, axis, 10, false))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (double angle : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> PrintOrientation.rotate(source, mesh, 0, angle, true))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void automaticOrientationReducesFootprintAndPreservesVertexHeights() {
        var mesh = box();
        var source = new BodyInstance(
                "instance", "body", Transform.translation(20, 30, 7).compose(Transform.rotation(0, 0, 30)));
        var before = MeshGeometry.bounds(MeshGeometry.transform(mesh, source.transform()));
        var result = PrintOrientation.autoOrient(mesh, source.transform());
        var after = MeshGeometry.bounds(MeshGeometry.transform(mesh, result));
        var original = MeshGeometry.transform(mesh, source.transform());
        var oriented = MeshGeometry.transform(mesh, result);
        for (int vertex = 0; vertex < mesh.vertexCount(); vertex++) {
            assertThat(oriented.coordinate(vertex, 2)).isEqualTo(original.coordinate(vertex, 2));
        }
        assertThat((after.maxX() - after.minX()) * (after.maxY() - after.minY()))
                .isLessThan((before.maxX() - before.minX()) * (before.maxY() - before.minY()));
        assertThat(PrintOrientation.autoOrient(mesh, result)).isSameAs(result);
        assertThat((after.minX() + after.maxX()) / 2)
                .isCloseTo((before.minX() + before.maxX()) / 2, org.assertj.core.data.Offset.offset(1e-8));
        assertThat((after.minY() + after.maxY()) / 2)
                .isCloseTo((before.minY() + before.maxY()) / 2, org.assertj.core.data.Offset.offset(1e-8));
    }

    @Test
    void automaticOrientationPutsTheBroadFaceDownFromAnArbitrarilyTiltedPose() {
        var mesh = box();
        var current = Transform.translation(20, 30, 7).compose(Transform.rotation(77, 12, 31));
        var before = MeshGeometry.bounds(MeshGeometry.transform(mesh, current));
        var result = PrintOrientation.autoOrient(mesh, current);
        var after = MeshGeometry.bounds(MeshGeometry.transform(mesh, result));
        var tolerance = org.assertj.core.data.Offset.offset(1e-8);
        assertThat(after.maxZ() - after.minZ()).isCloseTo(8, tolerance);
        assertThat(after.minZ()).isCloseTo(before.minZ(), tolerance);
        assertThat(after.minX() + after.maxX()).isCloseTo(before.minX() + before.maxX(), tolerance);
        assertThat(after.minY() + after.maxY()).isCloseTo(before.minY() + before.maxY(), tolerance);
        assertThat(PrintOrientation.autoOrient(mesh, result)).isSameAs(result);
    }

    @Test
    void automaticOrientationPrefersBroadBedContactToAChamferWithFewerOverhangs() {
        // The enclosed cavity gives each axis-aligned pose an unsupported ceiling.
        // The diagonal chamfer has fewer overhangs but only a narrow strip of contact.
        double[][] vertices = {
            // Chamfered profile at y=0 and y=40.
            {-60, 0, 0},
            {-0.45, 0, 0},
            {0, 0, 0.45},
            {0, 0, 8},
            {-60, 0, 8},
            {-60, 40, 0},
            {-0.45, 40, 0},
            {0, 40, 0.45},
            {0, 40, 8},
            {-60, 40, 8},
            // Cavity floor and ceiling.
            {-31, 19, 3},
            {-29, 19, 3},
            {-29, 21, 3},
            {-31, 21, 3},
            {-31, 19, 5},
            {-29, 19, 5},
            {-29, 21, 5},
            {-31, 21, 5}
        };
        int[][] triangles = {
            // End caps.
            {4, 0, 1},
            {4, 1, 2},
            {4, 2, 3},
            {9, 6, 5},
            {9, 7, 6},
            {9, 8, 7},
            // Outer walls, including the chamfer.
            {0, 5, 6},
            {0, 6, 1},
            {1, 6, 7},
            {1, 7, 2},
            {2, 7, 8},
            {2, 8, 3},
            {3, 8, 9},
            {3, 9, 4},
            {4, 9, 5},
            {4, 5, 0},
            // Cavity faces wind toward the void.
            {10, 11, 12},
            {10, 12, 13},
            {14, 16, 15},
            {14, 17, 16},
            {10, 15, 11},
            {10, 14, 15},
            {11, 16, 12},
            {11, 15, 16},
            {12, 17, 13},
            {12, 16, 17},
            {13, 14, 10},
            {13, 17, 14}
        };
        var mesh = new MeshData(
                Arrays.stream(vertices).flatMapToDouble(Arrays::stream).toArray(),
                Arrays.stream(triangles).flatMapToInt(Arrays::stream).toArray(),
                new int[triangles.length]);

        for (var current : new Transform[] {Transform.IDENTITY, Transform.rotation(0, 45, 0)}) {
            var before = MeshGeometry.bounds(MeshGeometry.transform(mesh, current));
            var result = PrintOrientation.autoOrient(mesh, current);
            var after = MeshGeometry.bounds(MeshGeometry.transform(mesh, result));
            assertThat(after.maxZ() - after.minZ()).isCloseTo(8, within(1e-8));
            assertThat(after.minZ()).isCloseTo(before.minZ(), within(1e-8));
        }
    }

    @Test
    void automaticOrientationRejectsDegenerateMeshes() {
        var mesh = new MeshData(new double[] {0, 0, 0, 1, 0, 0, 2, 0, 0}, new int[] {0, 1, 2}, new int[] {0});
        assertThatThrownBy(() -> PrintOrientation.autoOrient(mesh, Transform.IDENTITY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
