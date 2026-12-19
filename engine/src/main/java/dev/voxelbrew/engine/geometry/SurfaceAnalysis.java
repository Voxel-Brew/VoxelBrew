package dev.voxelbrew.engine.geometry;

/** Tessellated preview. Each vertex stores position xyz, unit normal xyz, curvature, u and v. */
public record SurfaceAnalysis(double[] vertices, int[] triangles, double[] comb) {
    public static final int VERTEX_STRIDE = 9;
    public static final int CURVATURE = 6;

    public SurfaceAnalysis {
        vertices = vertices.clone();
        triangles = triangles.clone();
        comb = comb.clone();
    }

    @Override
    public double[] vertices() {
        return vertices.clone();
    }

    @Override
    public int[] triangles() {
        return triangles.clone();
    }

    /** Pairs of model-space curvature comb endpoints. */
    @Override
    public double[] comb() {
        return comb.clone();
    }
}
