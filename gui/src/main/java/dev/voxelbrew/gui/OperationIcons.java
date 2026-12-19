package dev.voxelbrew.gui;

import javafx.scene.Group;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;

final class OperationIcons {
    static Group extrusion(dev.voxelbrew.engine.model.BodyExtrusion.Operation operation) {
        return icon(
                switch (operation) {
                    case NEW_BODY -> "new-body";
                    case JOIN -> "join";
                    case CUT -> "cut";
                });
    }

    static Group icon(String command) {
        return icon(command, Color.web("#658dcc"));
    }

    static Group icon(String command, Color stroke) {
        var shape = new SVGPath();
        shape.setContent(
                switch (command) {
                    case "features" -> "M2 3H5V6H2Z M8 5H19 M2 9H5V12H2Z M8 11H19 M2 15H5V18H2Z M8 17H19";
                    case "bodies" ->
                        "M1 8V4L7 1L13 4V6 M1 4L7 7L13 4 M7 7V10 M5 11L12 8L19 11V17L12 20L5 17Z M5 11L12 14L19 11 M12 14V20";
                    case "constrained-sketch" -> "M2 2H13V6 M2 2V18H13V14 M7 13L9 9L16 2L19 5L12 12Z";
                    case "extrude" ->
                        "M2 11L10 7L18 11V16L10 20L2 16Z M2 11L10 15L18 11 M10 15V20 M10 10V1 M6 5L10 1L14 5";
                    case "rib" -> "M2 3V16L10 20L19 15 M5 15V5L16 15L9 18Z M5 5L8 4L19 14L16 15";
                    case "sweep" ->
                        "M2 15L6 13L10 15V19L6 21L2 19Z M6 13Q7 7 11 8Q16 10 18 2 M10 15Q12 11 15 12Q20 11 21 5";
                    case "revolve" ->
                        "M10 1V5 M10 15V19 M3 8V13C3 17 17 17 17 13V8 M3 8C3 5 17 5 17 8C17 11 3 11 3 8 M14 2L17 4L19 1";
                    case "loft" -> "M5 5A5 3 0 1 0 15 5A5 3 0 1 0 5 5 M5 5L2 15L10 20L18 15L15 5 M2 15L10 11L18 15";
                    case "cut" -> "M2 8L10 4L18 8V16L10 20L2 16Z M2 8L10 12L18 8 M10 12V20 M10 1V10 M6 6L10 10L14 6";
                    case "new-body" -> "M2 6L10 2L18 6V15L10 19L2 15Z M2 6L10 10L18 6 M10 10V19";
                    case "join", "join-bodies-command" ->
                        "M1 8L7 5L13 8V11L19 14V17L13 20L1 14Z M1 8L7 11L13 8 M7 11V14L13 17L19 14 M13 17V20 M17 1V7 M14 4H20";
                    case "fillet" -> "M2 19V9Q2 2 9 2H19 M6 19V10Q6 6 10 6H19 M2 19H6 M19 2V6";
                    case "rectangular" -> "M2 2H8V8H2Z M12 2H18V8H12Z M2 12H8V18H2Z M12 12H18V18H12Z";
                    case "mirror" -> "M2 16L7 5V16Z M18 16L13 5V16Z M10 1V5 M10 8V12 M10 15V19";
                    case "circular" ->
                        "M10 1L13 4L10 7L7 4Z M19 10L16 13L13 10L16 7Z M10 19L7 16L10 13L13 16Z M1 10L4 7L7 10L4 13Z";
                    case "chamfer" -> "M2 19V9L9 2H19 M6 19V11L11 6H19 M2 19H6 M19 2V6";
                    case "shell" -> "M2 6L10 2L18 6V15L10 19L2 15Z M2 6L10 10L18 6 M10 10V19 M6 6L10 4L14 6L10 8Z";
                    case "emboss" -> "M2 9Q10 3 18 9V16Q10 11 2 17Z M6 13V9Q10 7 14 9V12";
                    case "split-body" -> "M1 6L7 3L7 17L1 14Z M13 3L19 6V14L13 17Z M10 1V5 M10 8V12 M10 15V19";
                    default -> throw new IllegalArgumentException("Unknown operation: " + command);
                });
        shape.setFill(Color.TRANSPARENT);
        shape.setStroke(stroke);
        shape.setStrokeWidth(1.5);
        var group = new Group(shape);
        group.setMouseTransparent(true);
        return group;
    }

    private OperationIcons() {}
}
