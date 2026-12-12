package dev.voxelbrew.slicer;

import dev.voxelbrew.api.model.printing.Cancellation;
import dev.voxelbrew.api.model.printing.ManufacturingModel;
import dev.voxelbrew.api.model.printing.PrintArtifact;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import javax.imageio.ImageIO;
import lombok.experimental.UtilityClass;

/** Renders the placed model with an orthographic camera for printers that read PNG G-code thumbnails. */
@UtilityClass
class GcodeThumbnail {
    private static final int SIZE = 300;
    private static final int MARGIN = 20;
    private static final int LINE_LENGTH = 78;
    private static final double SQRT_2 = Math.sqrt(2);
    private static final double SQRT_3 = Math.sqrt(3);
    private static final double SQRT_6 = Math.sqrt(6);

    private record Vertex(double x, double y, double depth) {
        static Vertex project(double x, double y, double z) {
            double horizontal = (x - y) / SQRT_2;
            double vertical = (x + y - 2 * z) / SQRT_6;
            double depth = (x + y + z) / SQRT_3;
            return new Vertex(horizontal, vertical, depth);
        }

        Vertex frame(double centerX, double centerY, double scale) {
            return new Vertex((x - centerX) * scale + SIZE / 2.0, (y - centerY) * scale + SIZE / 2.0, depth * scale);
        }

        double edge(Vertex other, double px, double py) {
            return (other.x - x) * (py - y) - (other.y - y) * (px - x);
        }
    }

    static PrintArtifact forSnapmaker(ManufacturingModel model, PrintArtifact artifact, Cancellation cancellation)
            throws IOException {
        if (!"snapmaker-u1".equals(model.profile().printer().id()) || !"gcode".equals(artifact.format())) {
            return artifact;
        }
        byte[] source = artifact.bytes();
        String gcode = new String(source, StandardCharsets.UTF_8);
        int existing = gcode.indexOf("; thumbnail begin ");
        if (existing >= 0 && gcode.indexOf("; thumbnail end", existing) >= 0) return artifact;
        var image = render(model, cancellation);
        var thumbnail = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
        var graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(image, 0, 0, 48, 48, null);
        } finally {
            graphics.dispose();
        }
        var header = new StringBuilder();
        appendPng(header, thumbnail);
        appendPng(header, image);
        cancellation.check();
        byte[] prefix = header.toString().getBytes(StandardCharsets.US_ASCII);
        byte[] output = Arrays.copyOf(prefix, prefix.length + source.length);
        System.arraycopy(source, 0, output, prefix.length, source.length);
        return PrintArtifact.of("gcode", output, artifact.metadata());
    }

    private static BufferedImage render(ManufacturingModel model, Cancellation cancellation) {
        var meshes = model.instances().stream().map(model::placedMesh).toList();
        var projected = new ArrayList<Vertex[]>(meshes.size());
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (var mesh : meshes) {
            cancellation.check();
            var vertices = new Vertex[mesh.vertexCount()];
            for (int i = 0; i < vertices.length; i++) {
                var vertex = Vertex.project(mesh.coordinate(i, 0), mesh.coordinate(i, 1), mesh.coordinate(i, 2));
                vertices[i] = vertex;
                minX = Math.min(minX, vertex.x());
                maxX = Math.max(maxX, vertex.x());
                minY = Math.min(minY, vertex.y());
                maxY = Math.max(maxY, vertex.y());
            }
            projected.add(vertices);
        }
        double span = Math.max(maxX - minX, maxY - minY);
        double scale = (SIZE - 2.0 * MARGIN) / span;
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        var depths = new double[SIZE * SIZE];
        Arrays.fill(depths, Double.NEGATIVE_INFINITY);
        for (int i = 0; i < meshes.size(); i++) {
            var vertices = projected.get(i);
            for (int v = 0; v < vertices.length; v++) {
                vertices[v] = vertices[v].frame((minX + maxX) / 2, (minY + maxY) / 2, scale);
            }
            var mesh = meshes.get(i);
            for (int face = 0; face < mesh.triangleCount(); face++) {
                cancellation.check();
                drawTriangle(
                        image,
                        depths,
                        vertices[mesh.vertexIndex(face, 0)],
                        vertices[mesh.vertexIndex(face, 1)],
                        vertices[mesh.vertexIndex(face, 2)]);
            }
        }
        return image;
    }

    private static void drawTriangle(BufferedImage image, double[] depths, Vertex a, Vertex b, Vertex c) {
        double area = a.edge(b, c.x(), c.y());
        if (Math.abs(area) < 1e-8) return;
        double nx = (b.y() - a.y()) * (c.depth() - a.depth()) - (b.depth() - a.depth()) * (c.y() - a.y());
        double ny = (b.depth() - a.depth()) * (c.x() - a.x()) - (b.x() - a.x()) * (c.depth() - a.depth());
        double light =
                Math.abs(-0.3 * nx - 0.4 * ny + Math.sqrt(0.75) * area) / Math.sqrt(nx * nx + ny * ny + area * area);
        int shade = (int) (90 + 130 * light);
        int color = 0xff000000 | shade * 3 / 5 << 16 | shade * 4 / 5 << 8 | shade;
        int minX = (int) Math.floor(Math.min(a.x(), Math.min(b.x(), c.x())));
        int maxX = (int) Math.ceil(Math.max(a.x(), Math.max(b.x(), c.x())));
        int minY = (int) Math.floor(Math.min(a.y(), Math.min(b.y(), c.y())));
        int maxY = (int) Math.ceil(Math.max(a.y(), Math.max(b.y(), c.y())));
        for (int y = minY; y < maxY; y++) {
            for (int x = minX; x < maxX; x++) {
                double wa = b.edge(c, x + 0.5, y + 0.5) / area;
                double wb = c.edge(a, x + 0.5, y + 0.5) / area;
                double wc = 1 - wa - wb;
                if (wa < 0 || wb < 0 || wc < 0) continue;
                double depth = wa * a.depth() + wb * b.depth() + wc * c.depth();
                int pixel = y * SIZE + x;
                if (depth <= depths[pixel]) continue;
                depths[pixel] = depth;
                image.setRGB(x, y, color);
            }
        }
    }

    private static void appendPng(StringBuilder header, BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG thumbnail writer unavailable");
        var data = Base64.getEncoder().encodeToString(bytes.toByteArray());
        header.append("; THUMBNAIL_BLOCK_START\n;\n; thumbnail begin ")
                .append(image.getWidth())
                .append('x')
                .append(image.getHeight())
                .append(' ')
                .append(data.length())
                .append('\n');
        for (int start = 0; start < data.length(); start += LINE_LENGTH) {
            header.append("; ")
                    .append(data, start, Math.min(start + LINE_LENGTH, data.length()))
                    .append('\n');
        }
        header.append("; thumbnail end\n; THUMBNAIL_BLOCK_END\n\n");
    }
}
