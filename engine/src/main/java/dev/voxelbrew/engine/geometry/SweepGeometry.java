package dev.voxelbrew.engine.geometry;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarProfile;

/** Short-lived native section, wire or guide used while rebuilding a sweep. */
public final class SweepGeometry implements AutoCloseable {
    private long handle;

    public static SweepGeometry sketch(
            PlanarProfile curves, Feature.Plane plane, boolean section, boolean reverse, double distance) {
        return new SweepGeometry(NativeKernel.sweepSketchShape(
                curves.types(),
                curves.sizes(),
                curves.parameterSizes(),
                curves.parameters(),
                plane.offsetZ(),
                plane.frame().matrix(),
                section,
                reverse,
                distance));
    }

    public static Solid build(
            SweepGeometry section,
            SweepGeometry path,
            SweepGeometry guide,
            int scale,
            boolean parallel,
            double[] axis,
            double taper,
            double twist,
            boolean perpendicularRail) {
        return new Solid(NativeKernel.sweep(
                section.handle,
                path.handle,
                guide == null ? 0 : guide.handle,
                scale,
                parallel,
                axis,
                taper,
                twist,
                perpendicularRail));
    }

    SweepGeometry(long handle) {
        if (handle == 0) throw new GeometryException("Kernel returned empty sweep geometry");
        this.handle = handle;
    }

    public SweepGeometry trim(double distance, SweepGeometry perpendicularRail) {
        if (!Double.isFinite(distance) || distance <= 0 || distance > 1) {
            throw new IllegalArgumentException("Invalid sweep distance");
        }
        return new SweepGeometry(
                NativeKernel.trimSweepPath(handle, perpendicularRail == null ? 0 : perpendicularRail.handle, distance));
    }

    public double[] pathTrace() {
        return NativeKernel.sweepPathTrace(handle);
    }

    @Override
    public void close() {
        if (handle != 0) {
            NativeKernel.release(handle);
            handle = 0;
        }
    }
}
