package dev.voxelbrew.engine.geometry;

/** Cylindrical support in model coordinates, with the point on its axis closest to the origin. */
public record CylindricalFace(int faceIndex, Surface surface) {
    public record Surface(
            double x, double y, double z, double dx, double dy, double dz, double radius, boolean inward) {
        public Surface {
            if (!Double.isFinite(x)
                    || !Double.isFinite(y)
                    || !Double.isFinite(z)
                    || !Double.isFinite(radius)
                    || radius <= 0
                    || !(Math.abs(Math.hypot(Math.hypot(dx, dy), dz) - 1) <= 1e-9)) {
                throw new IllegalArgumentException("Invalid emboss cylinder support");
            }
        }

        public boolean matches(Surface other) {
            double direction = dx * other.dx + dy * other.dy + dz * other.dz;
            return inward == other.inward
                    && Math.abs(1 - Math.abs(direction)) < 1e-12
                    && Math.hypot(Math.hypot(x - other.x, y - other.y), z - other.z) <= 1e-6
                    && Math.abs(radius - other.radius) <= 1e-6;
        }
    }
}
