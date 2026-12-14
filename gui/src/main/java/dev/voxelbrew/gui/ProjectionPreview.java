package dev.voxelbrew.gui;

import dev.voxelbrew.api.model.UuidGenerator;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Vec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;

/** Projected source outlines in sketch coordinates, used for drawing and hit testing. */
final class ProjectionPreview {
    private static final double PICK_RADIUS = 9;
    private final List<List<List<Vec>>> outlines;

    private static double distance(Vec point, Vec a, Vec b) {
        var segment = b.minus(a);
        double squared = segment.dot(segment);
        double t = squared == 0 ? 0 : Math.clamp(point.minus(a).dot(segment) / squared, 0, 1);
        return point.distance(a.plus(segment.times(t)));
    }

    ProjectionPreview(List<SketchEditor.ProjectionSource> sources) {
        var previews = new ArrayList<List<List<Vec>>>();
        var previewIds = new UuidGenerator();
        for (var source : sources) {
            previews.add(source.project().apply(List.of(), previewIds).stream()
                    .map(entity -> entity.sample())
                    .toList());
        }
        outlines = List.copyOf(previews);
    }

    Stream<Vec> points() {
        return outlines.stream().flatMap(List::stream).flatMap(List::stream);
    }

    int pick(Vec pointer, UnaryOperator<Vec> screen) {
        double nearest = PICK_RADIUS;
        int picked = -1;
        for (int i = 0; i < outlines.size(); i++) {
            for (var curve : outlines.get(i)) {
                var previous = screen.apply(curve.getFirst());
                for (var point : curve) {
                    var next = screen.apply(point);
                    double gap = distance(pointer, previous, next);
                    if (gap < nearest - 1e-6) {
                        nearest = gap;
                        picked = i;
                    }
                    previous = next;
                }
            }
        }
        return picked;
    }

    void draw(GraphicsContext graphics, UnaryOperator<Vec> screen, int hovered, boolean dark) {
        graphics.save();
        graphics.setLineDashes();
        var candidate = Color.web(dark ? "#b894db" : "#805ba4");
        for (int i = 0; i < outlines.size(); i++) {
            if (i != hovered) drawSource(graphics, screen, i, candidate, 1.5);
        }
        if (hovered >= 0) {
            drawSource(graphics, screen, hovered, Color.web(dark ? "#94d5ff" : "#0063ad"), 3);
        }
        graphics.restore();
    }

    private void drawSource(GraphicsContext graphics, UnaryOperator<Vec> screen, int index, Color color, double width) {
        graphics.setStroke(color);
        graphics.setFill(color);
        graphics.setLineWidth(width);
        for (var curve : outlines.get(index)) {
            var start = screen.apply(curve.getFirst());
            graphics.beginPath();
            graphics.moveTo(start.x(), start.y());
            boolean hasLength = false;
            for (var point : curve) {
                var next = screen.apply(point);
                graphics.lineTo(next.x(), next.y());
                hasLength |= start.distance(next) >= 1;
            }
            if (hasLength) graphics.stroke();
            else graphics.fillOval(start.x() - 3, start.y() - 3, 6, 6);
        }
    }
}
