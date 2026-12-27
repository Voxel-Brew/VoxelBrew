package dev.voxelbrew.engine.geometry;

import dev.voxelbrew.api.model.mesh.MeshData;
import java.nio.file.Path;

/** Internal JNI boundary. Tokens are registry IDs, never exposed native pointers. */
@lombok.extern.slf4j.Slf4j
final class NativeKernel {
    static {
        String directory = System.getProperty("voxelbrew.native.path");
        log.debug("Loading native kernel from {}", directory == null ? "system library path" : directory);
        try {
            if (directory == null || directory.isBlank()) {
                System.loadLibrary("voxelbrew_native");
            } else {
                Path runtime = Path.of(directory).toAbsolutePath();
                if (System.getProperty("os.name").startsWith("Windows")) {
                    for (String library : new String[] {
                        "TKernel",
                        "TKMath",
                        "TKG2d",
                        "TKG3d",
                        "TKGeomBase",
                        "TKBRep",
                        "TKGeomAlgo",
                        "TKTopAlgo",
                        "TKPrim",
                        "TKShHealing",
                        "TKBO",
                        "TKBool",
                        "TKMesh",
                        "TKFillet",
                        "TKOffset",
                        "TKService",
                        "TKHLR",
                        "TKCDF",
                        "TKLCAF",
                        "TKCAF",
                        "TKV3d",
                        "TKVCAF",
                        "TKXCAF",
                        "TKXSBase",
                        "TKDE",
                        "TKDESTEP"
                    }) {
                        System.load(runtime.resolve(library + ".dll").toString());
                    }
                }
                System.load(runtime.resolve(System.mapLibraryName("voxelbrew_native"))
                        .toString());
            }
            log.info("Loaded OCCT kernel {}", version());
        } catch (UnsatisfiedLinkError failure) {
            log.error(
                    "Cannot load native kernel for {}/{}",
                    System.getProperty("os.name"),
                    System.getProperty("os.arch"),
                    failure);
            var error = new UnsatisfiedLinkError("VoxelBrew native kernel could not load for "
                    + System.getProperty("os.name")
                    + "/"
                    + System.getProperty("os.arch")
                    + ". Run the native bootstrap and :engine:buildNative; set -Dvoxelbrew.native.path to its runtime directory. "
                    + failure.getMessage());
            error.initCause(failure);
            throw error;
        }
    }

    record Tessellation(MeshData mesh, boolean openWireWarning) {}

    static native String version();

    static native byte[] step(long[] bodies);

    static native long rectanglePrism(double x, double y, double z, double width, double height, double distance);

    static native long circlePrism(double x, double y, double z, double diameter, double distance);

    static native long emboss(
            long source,
            int[] faces,
            double[] frame,
            double[] alignment,
            boolean flip,
            boolean tangentChain,
            int[][] types,
            int[][] loops,
            int[][] sizes,
            double[][] parameters);

    static native long profilePrism(
            int[] types, int[] loops, int[] sizes, double[] parameters, double z, double distance);

    static native long rib(long body, int[] types, int[] loops, int[] sizes, double[] parameters, double[] dimensions);

    static native long loft(
            int[][] types,
            int[][] loops,
            int[][] sizes,
            double[][] parameters,
            double[][] placements,
            long[] bodies,
            int[] faceIndices,
            boolean mergeEdges);

    static native long cutThroughProfile(long body, int[] types, int[] loops, int[] sizes, double[] parameters);

    static native long cutThroughCircle(long body, double x, double y, double diameter);

    static native long combine(long body, long[] tools, boolean subtract);

    static native long intersect(long body, long[] tools);

    static native long sweepSketchShape(
            int[] types,
            int[] groups,
            int[] sizes,
            double[] parameters,
            double z,
            double[] placement,
            boolean section,
            boolean reverse,
            double fraction);

    static native long sweepBodyShape(long body, int face, int edge, boolean chain, boolean reverse, double fraction);

    static native long sweep(
            long section,
            long path,
            long guide,
            int scale,
            boolean parallel,
            double[] axis,
            double taper,
            double twist,
            boolean perpendicularRail);

    static native long trimSweepPath(long path, long rail, double distance);

    static native double[] sweepPathTrace(long path);

    static native SurfaceAnalysis surfaceAnalysis(long body, boolean comb);

    static native long revolveProfile(
            int[] types, int[] loops, int[] sizes, double[] parameters, double[] axis, double start, double sweep);

    static native long revolveFace(long body, int index, double[] axis, double start, double sweep);

    static native long join(long body, long[] tools);

    static native long[] split(long body, double nx, double ny, double nz, double offset);

    static native long edgeFinish(long body, boolean fillet, double size, int[] edges);

    static native int[] faceEdges(long body);

    static native double[] edgeSamples(long body);

    static native long shell(long body, double thickness, int removedFace);

    static native long transform(long body, double[] matrix);

    static native double[] planarFaces(long body);

    static native double[] cylindricalFaces(long body);

    static native double[] constructionInput(long body, int topology, int index, double fraction);

    static native int[] constructionInputTypes(long body, int topology);

    static native double volume(long body);

    static native double[] bounds(long body);

    static native boolean contains(long body, double x, double y, double z);

    static native void release(long body);

    static native int liveHandles();

    static native Tessellation tessellateWithStatus(long body, double chord, double angleRadians);

    private NativeKernel() {}
}
