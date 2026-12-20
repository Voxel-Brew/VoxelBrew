package dev.voxelbrew.cli;

import static dev.voxelbrew.cli.WorkspaceEdits.option;
import static dev.voxelbrew.cli.WorkspaceEdits.value;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.model.BodySweep;
import java.util.Arrays;
import java.util.List;
import lombok.experimental.UtilityClass;
import picocli.CommandLine.Model.CommandSpec;

/** Stable sketch and body references shared with the Sweep feature definition. */
@UtilityClass
class SweepArguments {
    static void register(CommandSpec spec) {
        option(spec, "--id", String.class, true, null, "Stable sweep feature ID");
        option(spec, "--replace", boolean.class, false, "false", "Edit an existing sweep");
        option(
                spec,
                "--section",
                String.class,
                true,
                null,
                "profile:sketch:profile, face:feature:output:index (zero-based), or body:feature:output");
        option(
                spec,
                "--path",
                String.class,
                true,
                null,
                "sketch:sketch:entity or edge:feature:output:index (one-based)");
        option(spec, "--rail", String.class, false, null, "Guide rail in the same format as --path");
        option(spec, "--surface", String.class, false, null, "Guide surface as face:feature:output:index");
        option(spec, "--distance", Double.class, false, "1", "Path fraction in (0, 1]");
        option(spec, "--rail-distance", Double.class, false, "1", "Rail fraction in (0, 1]");
        option(spec, "--rail-scaling", BodySweep.RailScaling.class, false, "NONE", "NONE, SCALE, or STRETCH");
        option(spec, "--rail-extent", BodySweep.RailExtent.class, false, "FULL", "FULL or PERPENDICULAR");
        option(spec, "--reverse", boolean.class, false, "false", "Reverse path direction");
        option(spec, "--tangent-chain", boolean.class, false, "false", "Extend the selected path across tangent edges");
        option(
                spec,
                "--orientation",
                BodySweep.Orientation.class,
                false,
                "PERPENDICULAR",
                "PERPENDICULAR, PARALLEL, or ALIGNED");
        option(spec, "--axis", String.class, false, null, "Alignment axis X, Y, Z, or datum:feature");
        option(spec, "--taper", Double.class, false, "0", "Taper angle in degrees");
        option(spec, "--twist", Double.class, false, "0", "Twist angle in degrees");
        option(
                spec,
                "--operation",
                BodySweep.Operation.class,
                false,
                "NEW_BODY",
                "NEW_BODY, JOIN, CUT, INTERSECT, or NEW_COMPONENT");
        option(spec, "--target", String[].class, false, null, "Boolean target feature:output (repeatable)");
    }

    static BodySweep definition(CommandSpec spec) {
        var settings = new BodySweep.Settings(
                value(spec, "--distance"),
                value(spec, "--reverse"),
                value(spec, "--tangent-chain"),
                value(spec, "--orientation"),
                value(spec, "--taper"),
                value(spec, "--twist"),
                axis(value(spec, "--axis")));
        String[] targets = value(spec, "--target");
        return new BodySweep(
                section(value(spec, "--section")),
                path(value(spec, "--path")),
                guide(spec),
                settings,
                value(spec, "--operation"),
                targets == null
                        ? List.of()
                        : Arrays.stream(targets).map(SweepArguments::target).toList());
    }

    private static BodySweep.Section section(String text) {
        var parts = text.split(":", -1);
        return switch (parts[0]) {
            case "profile" -> {
                requireParts(parts, 3, text);
                yield new BodySweep.Profile(new Feature.ProfileRef(parts[1], parts[2]));
            }
            case "face" -> face(text);
            case "body" -> {
                requireParts(parts, 3, text);
                yield new BodySweep.Body(new Feature.BodyRef(parts[1], parts[2]));
            }
            default -> throw new IllegalArgumentException("Invalid sweep section: " + text);
        };
    }

    private static BodySweep.Path path(String text) {
        var parts = text.split(":", -1);
        return switch (parts[0]) {
            case "sketch" -> {
                requireParts(parts, 3, text);
                yield new BodySweep.SketchCurve(parts[1], parts[2]);
            }
            case "edge" -> {
                requireParts(parts, 4, text);
                yield new BodySweep.Edge(new Feature.BodyRef(parts[1], parts[2]), Integer.parseInt(parts[3]));
            }
            default -> throw new IllegalArgumentException("Invalid sweep path: " + text);
        };
    }

    private static BodySweep.Guide guide(CommandSpec spec) {
        String rail = value(spec, "--rail"), surface = value(spec, "--surface");
        if (rail != null && surface != null) throw new IllegalArgumentException("Choose one sweep guide");
        if (rail != null) {
            return new BodySweep.Rail(
                    path(rail),
                    value(spec, "--rail-distance"),
                    value(spec, "--rail-scaling"),
                    value(spec, "--rail-extent"));
        }
        return surface == null ? null : face(surface);
    }

    private static BodySweep.Face face(String text) {
        var parts = text.split(":", -1);
        requireParts(parts, 4, text);
        if (!parts[0].equals("face")) throw new IllegalArgumentException("Invalid sweep face: " + text);
        return new BodySweep.Face(new Feature.BodyRef(parts[1], parts[2]), Integer.parseInt(parts[3]));
    }

    private static BodySweep.Axis axis(String text) {
        if (text == null) return null;
        if (text.startsWith("datum:")) return new BodySweep.DatumAxis(text.substring("datum:".length()));
        return BodySweep.OriginAxis.valueOf(text);
    }

    private static Feature.BodyRef target(String text) {
        var parts = text.split(":", -1);
        requireParts(parts, 2, text);
        return new Feature.BodyRef(parts[0], parts[1]);
    }

    private static void requireParts(String[] parts, int count, String text) {
        if (parts.length != count || Arrays.stream(parts).anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid sweep reference: " + text);
        }
    }
}
