package dev.voxelbrew.gui;

import dev.voxelbrew.api.model.geometry.Bounds;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import javafx.geometry.Point2D;
import javafx.geometry.Point3D;
import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;

/** Screen-space annotations for the model's three overall CAD dimensions. */
final class DrawingDimensions extends Pane {
    private static final Color INK = Color.web("#315570");
    private static final double OFFSET = 17;
    private static final List<Point3D> AXES = List.of(new Point3D(1, 0, 0), new Point3D(0, 1, 0), new Point3D(0, 0, 1));

    private final NumberFormat number;

    private record Edge(Point2D start, Point2D end, Point2D outward) {
        double length() {
            return start.distance(end);
        }
    }

    static Bounds union(Bounds a, Bounds b) {
        return new Bounds(
                Math.min(a.minX(), b.minX()),
                Math.min(a.minY(), b.minY()),
                Math.min(a.minZ(), b.minZ()),
                Math.max(a.maxX(), b.maxX()),
                Math.max(a.maxY(), b.maxY()),
                Math.max(a.maxZ(), b.maxZ()));
    }

    private static List<Edge> outsideEdges(Point2D[] corners, Point2D center, int axis) {
        var edges = new ArrayList<Edge>(4);
        int bit = 1 << axis;
        for (int i = 0; i < corners.length; i++) {
            if ((i & bit) != 0) continue;
            var start = corners[i];
            var end = corners[i | bit];
            if (start.distance(end) < 14) continue;
            var side = end.subtract(start).normalize();
            var normal = new Point2D(-side.getY(), side.getX());
            var outward = normal.dotProduct(start.subtract(center)) < 0 ? normal.multiply(-1) : normal;
            // A supporting edge of the projected bounds keeps its dimension outside the silhouette.
            if (java.util.Arrays.stream(corners)
                    .noneMatch(point -> point.subtract(start).dotProduct(outward) > .5)) {
                edges.add(new Edge(start, end, outward));
            }
        }
        edges.sort(Comparator.comparingDouble(Edge::length).reversed());
        return edges;
    }

    private static void segment(Path path, Point2D start, Point2D end) {
        path.getElements().addAll(new MoveTo(start.getX(), start.getY()), new LineTo(end.getX(), end.getY()));
    }

    DrawingDimensions(Locale locale) {
        setId("drawing-dimensions");
        setMouseTransparent(true);
        setManaged(false);
        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
        number = NumberFormat.getNumberInstance(locale);
        number.setMaximumFractionDigits(6);
    }

    void draw(Bounds bounds, ViewOrientation view, Function<Point3D, Point2D> project, Rectangle2D viewCube) {
        getChildren().clear();
        if (bounds == null) return;
        var min = new Point3D(bounds.minX(), bounds.minY(), bounds.minZ());
        var max = new Point3D(bounds.maxX(), bounds.maxY(), bounds.maxZ());
        var center = project.apply(min.midpoint(max));
        if (center == null) return;
        var corners = new Point2D[8];
        for (int i = 0; i < corners.length; i++) {
            var point = new Point3D(
                    (i & 1) == 0 ? min.getX() : max.getX(),
                    (i & 2) == 0 ? min.getY() : max.getY(),
                    (i & 4) == 0 ? min.getZ() : max.getZ());
            corners[i] = project.apply(point);
            if (corners[i] == null) return;
        }
        var occupied = new ArrayList<Rectangle2D>(4);
        occupied.add(viewCube);
        for (int i = 0; i < AXES.size(); i++) {
            var axis = AXES.get(i);
            double length = max.subtract(min).dotProduct(axis);
            // Suppress axes pointing down the camera, including in standard views with perspective.
            if (length < 0.000001 || Math.abs(view.project(axis).getZ()) > .998) continue;
            for (var edge : outsideEdges(corners, center, i)) {
                if (annotate(edge, number.format(length) + " mm", occupied)) break;
            }
        }
    }

    private boolean annotate(Edge edge, String value, List<Rectangle2D> occupied) {
        var shift = edge.outward().multiply(OFFSET);
        var a = edge.start().add(shift);
        var b = edge.end().add(shift);
        var label = new Text(value);
        label.setFont(Font.font(Font.getDefault().getFamily(), FontWeight.SEMI_BOLD, 12));
        label.setFill(INK);
        var size = label.getLayoutBounds();
        // A little extra clearance keeps an upright label off steep dimension lines.
        var position = a.midpoint(b)
                .add(edge.outward()
                        .multiply(5
                                + (Math.abs(edge.outward().getX()) * size.getWidth()
                                                + Math.abs(edge.outward().getY()) * size.getHeight())
                                        / 2));
        double x = position.getX() - size.getWidth() / 2;
        double y = position.getY() - size.getHeight() / 2;
        var box = new Rectangle2D(x - 4, y - 2, size.getWidth() + 8, size.getHeight() + 4);
        if (box.getMinX() < 4
                || box.getMaxX() > getWidth() - 4
                || box.getMinY() < 4
                || box.getMaxY() > getHeight() - 4
                || occupied.stream().anyMatch(box::intersects)) return false;
        occupied.add(box);
        label.setX(x - size.getMinX());
        label.setY(y - size.getMinY());
        var lines = new Path();
        lines.setStroke(INK);
        lines.setStrokeWidth(1);
        segment(lines, a, b);
        var along = b.subtract(a).normalize().multiply(5);
        var wing = edge.outward().multiply(2.5);
        for (var tip : List.of(a, b)) {
            var tail = tip.equals(a) ? tip.add(along) : tip.subtract(along);
            segment(lines, tail.add(wing), tip);
            segment(lines, tip, tail.subtract(wing));
        }
        var extensions = new Path();
        extensions.setStroke(INK.deriveColor(0, 1, 1, .55));
        segment(extensions, edge.start().add(edge.outward().multiply(3)), a.add(wing));
        segment(extensions, edge.end().add(edge.outward().multiply(3)), b.add(wing));
        var background = new Rectangle(box.getMinX(), box.getMinY(), box.getWidth(), box.getHeight());
        background.setFill(Color.WHITE);
        background.setArcWidth(6);
        background.setArcHeight(6);
        getChildren().add(new Group(extensions, lines, background, label));
        return true;
    }
}
