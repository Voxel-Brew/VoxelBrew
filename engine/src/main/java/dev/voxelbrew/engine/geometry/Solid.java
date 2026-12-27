package dev.voxelbrew.engine.geometry;

import static dev.voxelbrew.api.model.units.Measurements.*;

import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Axis;
import dev.voxelbrew.api.model.geometry.Bounds;
import dev.voxelbrew.api.model.geometry.PlanarFace;
import dev.voxelbrew.api.model.geometry.PlanarProfile;
import dev.voxelbrew.api.model.mesh.MeshData;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.mesh.MeshValidation;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import java.util.List;
import javax.measure.Quantity;
import javax.measure.quantity.Length;
import javax.measure.quantity.Volume;

/**
 * An immutable OCCT solid. The caller owns each returned Solid and must close it, preferably with
 * try-with-resources. Operations create independent owned results; closing the source never
 * invalidates the result. Access and close are serialized.
 */
public final class Solid implements AutoCloseable {
    private final Object lock = new Object();
    private long token;

    public record Split(Solid negative, Solid positive) implements AutoCloseable {
        @Override
        public void close() {
            negative.close();
            positive.close();
        }
    }

    public sealed interface LoftSection {
        record Sketch(PlanarProfile profile, Transform placement) implements LoftSection {}

        record Face(Solid source, int index) implements LoftSection {}
    }

    public static String kernelVersion() {
        return NativeKernel.version();
    }

    /** Encodes exact solids as a STEP AP242 model in millimeters, without filesystem access.
     * Callers must keep the borrowed solids open until this call returns.
     */
    public static byte[] encodeStep(java.util.List<Solid> solids) {
        var snapshot = java.util.List.copyOf(solids);
        if (snapshot.isEmpty()) throw new IllegalArgumentException("Nothing to export");
        long[] handles = new long[snapshot.size()];
        for (int i = 0; i < handles.length; i++) {
            var solid = snapshot.get(i);
            synchronized (solid.lock) {
                solid.requireOpen();
                handles[i] = solid.token;
            }
        }
        return NativeKernel.step(handles);
    }

    public static Solid loft(List<LoftSection> sections, boolean mergeEdges) {
        int count = sections.size();
        int[][] types = new int[count][], loops = new int[count][], sizes = new int[count][];
        double[][] parameters = new double[count][], placements = new double[count][];
        long[] bodies = new long[count];
        int[] faces = new int[count];
        for (int i = 0; i < count; i++) {
            switch (sections.get(i)) {
                case LoftSection.Sketch sketch -> {
                    var profile = sketch.profile();
                    types[i] = profile.types();
                    loops[i] = profile.sizes();
                    sizes[i] = profile.parameterSizes();
                    parameters[i] = profile.parameters();
                    placements[i] = sketch.placement().matrix();
                }
                case LoftSection.Face face -> {
                    bodies[i] = handles(List.of(face.source()))[0];
                    faces[i] = face.index();
                }
            }
        }
        return new Solid(NativeKernel.loft(types, loops, sizes, parameters, placements, bodies, faces, mergeEdges));
    }

    public static Solid profilePrism(PlanarProfile profile, Quantity<Length> z, Quantity<Length> distance) {
        return profilePrism(profile, value(z, MILLIMETRE), value(distance, MILLIMETRE));
    }

    public static Solid circlePrism(
            Quantity<Length> x,
            Quantity<Length> y,
            Quantity<Length> z,
            Quantity<Length> diameter,
            Quantity<Length> distance) {
        return circlePrism(
                value(x, MILLIMETRE),
                value(y, MILLIMETRE),
                value(z, MILLIMETRE),
                value(diameter, MILLIMETRE),
                value(distance, MILLIMETRE));
    }

    public static Solid rectanglePrism(
            Quantity<Length> x,
            Quantity<Length> y,
            Quantity<Length> z,
            Quantity<Length> width,
            Quantity<Length> height,
            Quantity<Length> distance) {
        return rectanglePrism(
                value(x, MILLIMETRE),
                value(y, MILLIMETRE),
                value(z, MILLIMETRE),
                value(width, MILLIMETRE),
                value(height, MILLIMETRE),
                value(distance, MILLIMETRE));
    }

    /** Extrudes exact line, circle, arc, and cubic Bezier boundaries, with optional holes. */
    public static Solid profilePrism(PlanarProfile profile, double z, double distance) {
        finite("offsetZ", z);
        finite("distance", distance);
        positive("absolute distance", Math.abs(distance));
        return new Solid(NativeKernel.profilePrism(
                profile.types(), profile.sizes(), profile.parameterSizes(), profile.parameters(), z, distance));
    }

    /** Revolves an exact XY region, including its holes. Angles are in degrees. */
    public static Solid revolveProfile(PlanarProfile profile, Axis axis, double start, double sweep) {
        return new Solid(NativeKernel.revolveProfile(
                profile.types(),
                profile.sizes(),
                profile.parameterSizes(),
                profile.parameters(),
                axisCoordinates(axis),
                radians(start),
                radians(sweep)));
    }

    private static double[] axisCoordinates(Axis axis) {
        var o = axis.origin();
        var d = axis.direction();
        return new double[] {o.x(), o.y(), o.z(), d.x(), d.y(), d.z()};
    }

    public static Solid circlePrism(double x, double y, double z, double diameter, double distance) {
        finite("centerX", x);
        finite("centerY", y);
        finite("offsetZ", z);
        positive("diameter", diameter);
        finite("distance", distance);
        if (Math.abs(distance) < 1e-6) {
            throw new IllegalArgumentException("distance must have magnitude >= 0.000001 mm");
        }
        return new Solid(NativeKernel.circlePrism(x, y, z, diameter, distance));
    }

    /** Extrudes an XY rectangle from z by a signed distance, in mm. */
    public static Solid rectanglePrism(double x, double y, double z, double width, double height, double distance) {
        finite("x", x);
        finite("y", y);
        finite("z", z);
        positive("width", width);
        positive("height", height);
        finite("distance", distance);
        if (Math.abs(distance) < 1e-6) {
            throw new IllegalArgumentException("distance must have magnitude >= 0.000001 mm");
        }
        return new Solid(NativeKernel.rectanglePrism(x, y, z, width, height, distance));
    }

    private static void finite(String field, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(field + " must be finite");
        }
    }

    private static void positive(String field, double value) {
        finite(field, value);
        if (value < 1e-6) {
            throw new IllegalArgumentException(field + " must be >= 0.000001 mm");
        }
    }

    private static long[] handles(java.util.List<Solid> tools) {
        long[] handles = new long[tools.size()];
        for (int i = 0; i < handles.length; i++) {
            var tool = tools.get(i);
            synchronized (tool.lock) {
                tool.requireOpen();
                handles[i] = tool.token;
            }
        }
        return handles;
    }

    Solid(long token) {
        if (token == 0) {
            throw new GeometryException("Kernel returned an empty solid handle");
        }
        this.token = token;
    }

    public Solid cutThroughCircle(Quantity<Length> x, Quantity<Length> y, Quantity<Length> diameter) {
        return cutThroughCircle(value(x, MILLIMETRE), value(y, MILLIMETRE), value(diameter, MILLIMETRE));
    }

    public Quantity<Volume> volumeQuantity() {
        return quantity(volume(), CUBIC_MILLIMETRE);
    }

    public Split split(double nx, double ny, double nz, Quantity<Length> offset) {
        return split(nx, ny, nz, value(offset, MILLIMETRE));
    }

    public boolean contains(Quantity<Length> x, Quantity<Length> y, Quantity<Length> z) {
        return contains(value(x, MILLIMETRE), value(y, MILLIMETRE), value(z, MILLIMETRE));
    }

    public Solid combine(java.util.List<Solid> tools, boolean subtract) {
        long[] handles = handles(tools);
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.combine(token, handles, subtract));
        }
    }

    /** Intersects this solid with the supplied tool geometry. */
    public Solid intersect(java.util.List<Solid> tools) {
        long[] handles = handles(tools);
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.intersect(token, handles));
        }
    }

    public SweepGeometry sweepFace(int index) {
        return sweepSelection(index, 0, false, false, 1);
    }

    public SurfaceAnalysis surfaceAnalysis(boolean comb) {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.surfaceAnalysis(token, comb);
        }
    }

    public SweepGeometry sweepBody() {
        return sweepSelection(-1, 0, false, false, 1);
    }

    public SweepGeometry sweepEdge(int index, boolean chain, boolean reverse, double distance) {
        return sweepSelection(-1, index, chain, reverse, distance);
    }

    private SweepGeometry sweepSelection(int face, int edge, boolean chain, boolean reverse, double distance) {
        synchronized (lock) {
            requireOpen();
            return new SweepGeometry(NativeKernel.sweepBodyShape(token, face, edge, chain, reverse, distance));
        }
    }

    /** Revolves the specified planar face in design coordinates. Angles are in degrees. */
    public Solid revolveFace(int index, Axis axis, double start, double sweep) {
        synchronized (lock) {
            requireOpen();
            return new Solid(
                    NativeKernel.revolveFace(token, index, axisCoordinates(axis), radians(start), radians(sweep)));
        }
    }

    public Solid join(java.util.List<Solid> tools) {
        if (tools.isEmpty()) throw new IllegalArgumentException("Choose at least two bodies");
        long[] handles = handles(tools);
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.join(token, handles));
        }
    }

    /** Fuses a rib in local XY. A null depth stops the sweep at the first face of this solid. */
    public Solid rib(
            PlanarProfile curves, Vec start, Vec end, double z, double thickness, boolean reversed, Double depth) {
        finite("rib start", z);
        positive("rib thickness", thickness);
        if (depth != null) positive("rib depth", depth);
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.rib(
                    token, curves.types(), curves.sizes(), curves.parameterSizes(), curves.parameters(), new double[] {
                        start.x(),
                        start.y(),
                        end.x(),
                        end.y(),
                        z,
                        thickness,
                        depth == null ? 0 : depth,
                        reversed ? -1 : 1
                    }));
        }
    }

    public Solid emboss(
            java.util.List<PlanarProfile> profiles,
            int[] faces,
            dev.voxelbrew.api.model.Transform frame,
            double depth,
            double horizontal,
            double vertical,
            double angle,
            boolean flip,
            boolean tangentChain) {
        var regions = java.util.List.copyOf(profiles);
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.emboss(
                    token,
                    faces.clone(),
                    frame.matrix(),
                    new double[] {depth, horizontal, vertical, Math.toRadians(angle % 360)},
                    flip,
                    tangentChain,
                    regions.stream().map(PlanarProfile::types).toArray(int[][]::new),
                    regions.stream().map(PlanarProfile::sizes).toArray(int[][]::new),
                    regions.stream().map(PlanarProfile::parameterSizes).toArray(int[][]::new),
                    regions.stream().map(PlanarProfile::parameters).toArray(double[][]::new)));
        }
    }

    public Solid cutThroughProfile(PlanarProfile profile) {
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.cutThroughProfile(
                    token, profile.types(), profile.sizes(), profile.parameterSizes(), profile.parameters()));
        }
    }

    /**
     * Subtracts a circle swept through the full current Z extent, including future thickness edits.
     */
    public Solid cutThroughCircle(double x, double y, double diameter) {
        synchronized (lock) {
            requireOpen();
            finite("centerX", x);
            finite("centerY", y);
            positive("diameter", diameter);
            return new Solid(NativeKernel.cutThroughCircle(token, x, y, diameter));
        }
    }

    public double volume() {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.volume(token);
        }
    }

    public Solid edgeFinish(boolean fillet, double size, int[] edges) {
        synchronized (lock) {
            requireOpen();
            positive("size", size);
            if (edges.length == 0) throw new IllegalArgumentException("Select at least one edge");
            return new Solid(NativeKernel.edgeFinish(token, fillet, size, edges.clone()));
        }
    }

    /** Pairs of zero-based face index and one-based edge index from the same source topology. */
    public int[] faceEdges() {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.faceEdges(token);
        }
    }

    /** Nine sample points per OCCT edge, each encoded as edge index and XYZ coordinates. */
    public double[] edgeSamples() {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.edgeSamples(token);
        }
    }

    public Solid shell(double thickness, int removedFace) {
        synchronized (lock) {
            requireOpen();
            positive("thickness", thickness);
            if (removedFace < 0) throw new IllegalArgumentException("removedFace must be nonnegative");
            return new Solid(NativeKernel.shell(token, thickness, removedFace));
        }
    }

    /** Independently owned rigid copy; the source geometry is never changed. */
    public Solid transformed(dev.voxelbrew.api.model.Transform placement) {
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.transform(token, placement.matrix()));
        }
    }

    /** Reflect across a plane normal to the given world axis (X=0, Y=1, Z=2). */
    public Solid mirrored(int axis, double offset) {
        if (axis < 0 || axis > 2 || !Double.isFinite(offset)) {
            throw new IllegalArgumentException("Invalid mirror plane");
        }
        double[] matrix = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
        matrix[axis * 5] = -1;
        matrix[axis * 4 + 3] = 2 * offset;
        synchronized (lock) {
            requireOpen();
            return new Solid(NativeKernel.transform(token, matrix));
        }
    }

    /** Detached exact planes, using the same face order as tessellation. */
    public java.util.List<PlanarFace> planarFaces() {
        synchronized (lock) {
            requireOpen();
            double[] data = NativeKernel.planarFaces(token);
            var result = new java.util.ArrayList<PlanarFace>();
            for (int i = 0; i < data.length; i += 5) {
                result.add(new PlanarFace((int) data[i], data[i + 1], data[i + 2], data[i + 3], data[i + 4]));
            }
            return java.util.List.copyOf(result);
        }
    }

    /** Detached exact cylinders, using the same face order as tessellation. */
    public java.util.List<CylindricalFace> cylindricalFaces() {
        synchronized (lock) {
            requireOpen();
            double[] data = NativeKernel.cylindricalFaces(token);
            var result = new java.util.ArrayList<CylindricalFace>();
            for (int i = 0; i < data.length; i += 9) {
                result.add(new CylindricalFace(
                        (int) data[i],
                        new CylindricalFace.Surface(
                                data[i + 1],
                                data[i + 2],
                                data[i + 3],
                                data[i + 4],
                                data[i + 5],
                                data[i + 6],
                                data[i + 7],
                                data[i + 8] != 0)));
            }
            return java.util.List.copyOf(result);
        }
    }

    /** Detached analytic topology data; face/edge/vertex indices are zero based. */
    public double[] constructionInput(int topology, int index, double fraction) {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.constructionInput(token, topology, index, fraction);
        }
    }

    /** Detached topology types in construction reference index order. */
    public int[] constructionInputTypes(int topology) {
        synchronized (lock) {
            requireOpen();
            return NativeKernel.constructionInputTypes(token, topology);
        }
    }

    /** Splits into independently owned solids on the negative and positive sides of a plane. */
    public Split split(double nx, double ny, double nz, double offset) {
        synchronized (lock) {
            requireOpen();
            finite("normalX", nx);
            finite("normalY", ny);
            finite("normalZ", nz);
            finite("offset", offset);
            if (Math.abs(Math.hypot(Math.hypot(nx, ny), nz) - 1) > 1e-9) {
                throw new IllegalArgumentException("split plane normal must have unit length");
            }
            long[] result = NativeKernel.split(token, nx, ny, nz, offset);
            return new Split(new Solid(result[0]), new Solid(result[1]));
        }
    }

    /**
     * Detached mesh; face IDs are local to this tessellation, never persistent feature references.
     */
    public MeshData tessellate(MeshOptions options) {
        synchronized (lock) {
            requireOpen();
            var result = NativeKernel.tessellateWithStatus(
                    token, options.chordToleranceMm(), value(options.angularTolerance(), RADIAN));
            var mesh = TessellationCleanup.removeCollapsedTriangles(result.mesh());
            if (result.openWireWarning()) {
                var report = MeshValidation.inspect(mesh);
                if (report.triangles() == 0 || !report.closed()) {
                    throw new GeometryException("Tessellation did not close an open wire: " + report);
                }
            }
            return mesh;
        }
    }

    public Bounds bounds() {
        synchronized (lock) {
            requireOpen();
            double[] b = NativeKernel.bounds(token);
            return new Bounds(b[0], b[1], b[2], b[3], b[4], b[5]);
        }
    }

    /** True for material interior or its boundary (OCCT classifier tolerance 1e-7 mm). */
    public boolean contains(double x, double y, double z) {
        synchronized (lock) {
            requireOpen();
            finite("x", x);
            finite("y", y);
            finite("z", z);
            return NativeKernel.contains(token, x, y, z);
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (token != 0) {
                NativeKernel.release(token);
                token = 0;
            }
        }
    }

    private void requireOpen() {
        if (token == 0) {
            throw new IllegalStateException("Solid has been closed");
        }
    }
}
