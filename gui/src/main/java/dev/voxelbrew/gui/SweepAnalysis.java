package dev.voxelbrew.gui;

import static dev.voxelbrew.engine.geometry.SurfaceAnalysis.VERTEX_STRIDE;

import dev.voxelbrew.engine.geometry.SurfaceAnalysis;
import javafx.geometry.Point3D;
import javafx.scene.Group;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.CullFace;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.TriangleMesh;

enum SweepAnalysis {
    NONE,
    ZEBRA,
    CURVATURE,
    ISOCURVES;

    record ReflectionView(Point3D eye, Point3D stripeDirection) {}

    private static final class ZebraMesh extends MeshView {
        private final double[] vertices;
        private final float[] coordinates;

        private ZebraMesh(TriangleMesh mesh, double[] vertices) {
            super(mesh);
            this.vertices = vertices.clone();
            coordinates = new float[vertices.length / VERTEX_STRIDE * 2];
        }

        private void reflect(ReflectionView view) {
            for (int i = 0; i < coordinates.length / 2; i++) {
                int offset = i * VERTEX_STRIDE;
                var point = vector(vertices, offset);
                var normal = vector(vertices, offset + 3);
                coordinates[2 * i] = textureU(reflection(point, normal, view));
                coordinates[2 * i + 1] = .5f;
            }
            ((TriangleMesh) getMesh()).getTexCoords().setAll(coordinates);
        }
    }

    static double reflection(Point3D point, Point3D normal, ReflectionView view) {
        var toEye = view.eye().subtract(point).normalize();
        var reflected = normal.multiply(2 * normal.dotProduct(toEye)).subtract(toEye);
        return (1 + reflected.dotProduct(view.stripeDirection())) / 2;
    }

    static void updateReflection(Group overlay, ReflectionView view) {
        if (overlay.getChildren().getFirst() instanceof ZebraMesh mesh) mesh.reflect(view);
    }

    private static Point3D vector(double[] values, int offset) {
        return Viewport.toView(values[offset], values[offset + 1], values[offset + 2]);
    }

    private static float textureU(double u) {
        // Sample texel centers so the first and last colors do not blend across the texture seam.
        return (float) ((Math.clamp(u, 0, 1) * 255 + .5) / 256);
    }

    private WritableImage texture() {
        int width = 256, height = this == ISOCURVES ? 256 : 2;
        var image = new WritableImage(width, height);
        var pixels = image.getPixelWriter();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                var color = switch (this) {
                    case ZEBRA -> (x / 8) % 2 == 0 ? Color.WHITE : Color.rgb(16, 16, 16);
                    case CURVATURE -> Color.hsb(240 * (1 - (double) x / (width - 1)), 0.86, 0.96);
                    case ISOCURVES -> x % 32 < 2 || y % 32 < 2 ? Color.DARKSLATEBLUE : Color.LIGHTSTEELBLUE;
                    case NONE -> throw new IllegalStateException("Select a sweep analysis");
                };
                pixels.setColor(x, y, color);
            }
        }
        return image;
    }

    Group overlay(SurfaceAnalysis data, double maximum) {
        var result = new Group();
        result.setId("sweep-analysis-result");
        result.setMouseTransparent(true);
        var values = data.vertices();
        var triangles = data.triangles();
        var points = new float[values.length / VERTEX_STRIDE * 3];
        var texturePoints = new float[values.length / VERTEX_STRIDE * 2];
        for (int i = 0; i < values.length / VERTEX_STRIDE; i++) {
            int offset = VERTEX_STRIDE * i;
            var p = vector(values, offset);
            points[3 * i] = (float) p.getX();
            points[3 * i + 1] = (float) p.getY();
            points[3 * i + 2] = (float) p.getZ();
            double u = switch (this) {
                case CURVATURE -> maximum == 0 ? 0 : values[offset + SurfaceAnalysis.CURVATURE] / maximum;
                case ISOCURVES -> values[offset + 7];
                default -> 0;
            };
            double v = this == ISOCURVES ? values[offset + 8] : .5;
            texturePoints[2 * i] = textureU(u);
            texturePoints[2 * i + 1] = (float) Math.clamp(v, 0, 1);
        }
        var faces = new int[triangles.length * 2];
        for (int i = 0; i < triangles.length; i++) {
            faces[2 * i] = triangles[i];
            faces[2 * i + 1] = triangles[i];
        }
        var mesh = new TriangleMesh();
        mesh.getPoints().setAll(points);
        mesh.getTexCoords().setAll(texturePoints);
        mesh.getFaces().setAll(faces);
        var view = this == ZEBRA ? new ZebraMesh(mesh, values) : new MeshView(mesh);
        view.setCullFace(CullFace.NONE);
        var material = new PhongMaterial(Color.WHITE);
        material.setDiffuseMap(texture());
        view.setMaterial(material);
        result.getChildren().add(view);
        var teeth = data.comb();
        for (int i = 0; i < teeth.length; i += 6) {
            Point3D a = Viewport.toView(teeth[i], teeth[i + 1], teeth[i + 2]);
            Point3D b = Viewport.toView(teeth[i + 3], teeth[i + 4], teeth[i + 5]);
            result.getChildren().add(Viewport.line(a, b, .04, Color.DARKVIOLET));
        }
        return result;
    }
}
