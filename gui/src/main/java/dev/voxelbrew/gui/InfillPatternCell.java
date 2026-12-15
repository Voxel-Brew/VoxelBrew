package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.engine.printing.SliceProcessOptions.InfillPattern;
import java.util.Locale;
import javafx.scene.Group;
import javafx.scene.control.ListCell;
import javafx.scene.paint.Color;
import javafx.scene.shape.CubicCurveTo;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
final class InfillPatternCell extends ListCell<InfillPattern> {
    private final TranslationService translations;
    private final boolean prusa;

    static String displayName(TranslationService translations, boolean prusa, InfillPattern pattern) {
        String label = prusa && pattern == InfillPattern.LINES
                ? "rectilinear"
                : pattern.name().toLowerCase(Locale.ROOT);
        return translations.translate("print.infillPattern." + label);
    }

    private static Path patternPath(InfillPattern pattern) {
        return switch (pattern) {
            case DEFAULT ->
                lines(
                        new double[] {4, 5, 16, 5},
                        new double[] {4, 14, 16, 14},
                        new double[] {8, 3, 8, 7},
                        new double[] {12, 12, 12, 16});
            case LINES -> lines(new double[] {3, 8, 8, 3}, new double[] {3, 15, 15, 3}, new double[] {9, 17, 17, 9});
            case ALIGNED_RECTILINEAR ->
                lines(new double[] {5, 3, 5, 17}, new double[] {10, 3, 10, 17}, new double[] {15, 3, 15, 17});
            case LINE -> lines(new double[] {3, 5, 8, 5, 12, 8, 17, 8}, new double[] {3, 12, 8, 12, 12, 15, 17, 15});
            case GRID ->
                lines(
                        new double[] {6, 3, 6, 17},
                        new double[] {14, 3, 14, 17},
                        new double[] {3, 6, 17, 6},
                        new double[] {3, 14, 17, 14});
            case TRIANGLES ->
                lines(new double[] {3, 15, 10, 4, 17, 15, 3, 15}, new double[] {6.5, 9.5, 13.5, 9.5, 10, 15, 6.5, 9.5});
            case GYROID ->
                new Path(
                        new MoveTo(3, 7),
                        new CubicCurveTo(8, -3, 12, 17, 17, 7),
                        new MoveTo(3, 13),
                        new CubicCurveTo(8, 3, 12, 23, 17, 13));
            case CONCENTRIC ->
                lines(new double[] {4, 4, 16, 4, 16, 16, 4, 16, 4, 4}, new double[] {7, 7, 13, 7, 13, 13, 7, 13, 7, 7});
            default -> prusaPatternPath(pattern);
        };
    }

    private static Path prusaPatternPath(InfillPattern pattern) {
        return switch (pattern) {
            case STARS ->
                lines(new double[] {10, 3, 12, 8, 17, 8, 13, 11, 15, 17, 10, 14, 5, 17, 7, 11, 3, 8, 8, 8, 10, 3});
            case CUBIC, ADAPTIVE_CUBIC, SUPPORT_CUBIC -> cube(pattern);
            case HONEYCOMB, HONEYCOMB_3D ->
                lines(
                        new double[] {4, 7, 10, 3, 16, 7, 16, 13, 10, 17, 4, 13, 4, 7},
                        pattern == InfillPattern.HONEYCOMB
                                ? new double[] {2, 6, 4, 7}
                                : new double[] {4, 7, 10, 11, 16, 7, 10, 3, 10, 11, 10, 17});
            case HILBERT_CURVE ->
                lines(new double[] {
                    4, 16, 4, 12, 8, 12, 8, 16, 12, 16, 12, 12, 16, 12, 16, 4, 12, 4, 12, 8, 8, 8, 8, 4, 4, 4, 4, 8
                });
            case ARCHIMEDEAN_CHORDS ->
                new Path(
                        new MoveTo(9, 10),
                        new CubicCurveTo(10, 6, 15, 8, 14, 12),
                        new CubicCurveTo(12, 19, 3, 15, 4, 8),
                        new CubicCurveTo(5, 2, 13, 2, 17, 6));
            case OCTAGRAM_SPIRAL ->
                lines(new double[] {
                    10, 10, 13, 9, 12, 13, 8, 13, 6, 10, 8, 6, 12, 6, 16, 8, 14, 14, 10, 17, 5, 14, 3, 8, 7, 4, 13, 3,
                    17, 6
                });
            case LIGHTNING ->
                lines(new double[] {11, 17, 11, 12, 7, 8, 7, 3}, new double[] {11, 12, 15, 8, 15, 3}, new double[] {
                    7, 8, 3, 7, 3, 3
                });
            default -> throw new IllegalArgumentException("Unrecognized pattern icon " + pattern);
        };
    }

    private static Path cube(InfillPattern pattern) {
        var outline = new double[] {3, 7, 10, 3, 17, 7, 17, 13, 10, 17, 3, 13, 3, 7, 10, 11, 17, 7};
        return switch (pattern) {
            case ADAPTIVE_CUBIC ->
                lines(outline, new double[] {10, 11, 10, 17}, new double[] {6.5, 9, 6.5, 15, 10, 13});
            case SUPPORT_CUBIC -> lines(outline, new double[] {10, 11, 10, 17}, new double[] {3, 9, 10, 13, 17, 9});
            default -> lines(outline, new double[] {10, 11, 10, 17});
        };
    }

    private static Path lines(double[]... strokes) {
        var path = new Path();
        for (var stroke : strokes) {
            path.getElements().add(new MoveTo(stroke[0], stroke[1]));
            for (int i = 2; i < stroke.length; i += 2) {
                path.getElements().add(new LineTo(stroke[i], stroke[i + 1]));
            }
        }
        return path;
    }

    @Override
    protected void updateItem(InfillPattern pattern, boolean empty) {
        super.updateItem(pattern, empty);
        if (empty || pattern == null) {
            setText(null);
            setGraphic(null);
            return;
        }
        setText(displayName(translations, prusa, pattern));
        var border = new Rectangle(1, 1, 18, 18);
        border.setArcWidth(3);
        border.setArcHeight(3);
        border.setFill(Color.TRANSPARENT);
        border.setOpacity(0.55);
        border.strokeProperty().bind(textFillProperty());
        var path = patternPath(pattern);
        path.setFill(null);
        path.setStrokeWidth(1.15);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        path.strokeProperty().bind(textFillProperty());
        var graphic = new Group(border, path);
        graphic.setMouseTransparent(true);
        setGraphic(graphic);
    }
}
