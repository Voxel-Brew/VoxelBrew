package dev.voxelbrew.cli;

import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.api.model.ModelException;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.model.BodyRevolution;
import dev.voxelbrew.engine.model.ModelSession;
import dev.voxelbrew.importer.DocumentSource;
import java.util.List;
import java.util.Locale;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "revolve",
        mixinStandardHelpOptions = true,
        description = "Revolve a sketch profile or planar face about an axis.")
final class RevolveCommand extends VoxelBrew.AddFeature {
    private static final Vector ORIGIN = new Vector(0, 0, 0);

    @ArgGroup(multiplicity = "1")
    ProfileInput source;

    @Option(
            names = "--axis",
            required = true,
            paramLabel = "AXIS",
            description = {
                "X, Y or Z; sketch:SKETCH:LINE; datum:FEATURE[:PART];",
                "edge:FEATURE:OUTPUT:INDEX (one-based); or face:FEATURE:OUTPUT:INDEX (zero-based cylindrical face)."
            })
    String axis;

    @Option(names = "--region", description = "Profile ID from designer sketch regions. Repeat to combine regions.")
    List<String> regions = List.of();

    @Option(names = "--include-enclosed", description = "Fill nested faces within the selected sketch regions.")
    boolean includeEnclosed;

    @Option(names = "--project-axis", description = "Project the axis onto the profile plane.")
    boolean projectAxis;

    @Option(names = "--extent", defaultValue = "FULL", description = "full, one-side, two-sides or symmetric")
    BodyRevolution.Extent extent;

    @Option(names = "--angle", description = "Sweep in degrees, signed for one-side and total for symmetric.")
    String angle;

    @Option(names = "--opposite-angle", description = "Positive angle on the opposite side for two-sides.")
    String oppositeAngle;

    @Option(names = "--operation", defaultValue = "NEW_BODY", description = "new-body, join, cut or intersect")
    BodyRevolution.Operation operation;

    @Option(names = "--body-feature", description = "Target feature ID. Repeat for multiple cut or intersect targets.")
    List<String> bodies = List.of();

    @Option(names = "--body-output", description = "Output name for all targets, or one per target (default: body).")
    List<String> outputs = List.of();

    @Option(names = "--replace", description = "Replace the revolution identified by --id.")
    boolean replace;

    static final class ProfileInput {
        @Option(names = "--sketch", description = "Sketch feature ID.")
        String sketch;

        @Option(names = "--face", paramLabel = "FEATURE:OUTPUT:INDEX", description = "Zero-based planar face index.")
        String face;
    }

    static BodyRevolution.Axis parseAxis(String text) {
        int originAxis = List.of("X", "Y", "Z").indexOf(text.toUpperCase(Locale.ROOT));
        if (originAxis >= 0) {
            return new BodyRevolution.AxisReference(new Input(Selection.ORIGIN_AXIS, "", "", originAxis, ORIGIN));
        }
        var parts = text.split(":", 2);
        if (parts.length != 2) throw new IllegalArgumentException("Invalid revolution axis: " + text);
        return switch (parts[0].toLowerCase(Locale.ROOT)) {
            case "sketch" -> {
                var ids = fields(parts[1], 2);
                yield new BodyRevolution.SketchLine(ids[0], ids[1]);
            }
            case "datum" -> {
                var datum = parts[1].split(":", -1);
                if (datum.length > 2 || datum[0].isBlank()) {
                    throw new IllegalArgumentException("Use datum:FEATURE[:PART]");
                }
                int part = datum.length == 1 ? 0 : Integer.parseInt(datum[1]);
                if (part > 3) throw new IllegalArgumentException("Axis datum part must be 0 to 3");
                yield new BodyRevolution.AxisReference(new Input(Selection.DATUM, datum[0], "", part, ORIGIN));
            }
            case "edge" -> new BodyRevolution.AxisReference(topology(Selection.EDGE, parts[1]));
            case "face" -> new BodyRevolution.AxisReference(topology(Selection.FACE, parts[1]));
            default -> throw new IllegalArgumentException("Invalid revolution axis: " + text);
        };
    }

    private static Input topology(Selection selection, String text) {
        var ref = fields(text, 3);
        int index = Integer.parseInt(ref[2]);
        if (selection == Selection.EDGE) {
            if (index < 1) throw new IllegalArgumentException("Edge indices start at 1");
            index--;
        }
        return new Input(selection, ref[0], ref[1], index, ORIGIN);
    }

    private static String[] fields(String text, int length) {
        var parts = text.split(":", -1);
        if (parts.length != length || java.util.Arrays.stream(parts).anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid revolution reference: " + text);
        }
        return parts;
    }

    private static String binding(String expression) {
        return expression == null || Expressions.isNumber(expression) ? "" : expression;
    }

    RevolveCommand(DocumentSource documents, DocumentSave writer) {
        super(documents, writer);
    }

    @Override
    public Integer call() throws Exception {
        if (replace && id == null) throw new IllegalArgumentException("--replace requires --id");
        validateAngles();
        var session = session();
        var parameters = session.document().parameters();
        var feature = new BodyRevolution(
                        profile(session),
                        parseAxis(axis),
                        projectAxis,
                        extent,
                        angle == null ? 0 : parameters.value(angle, ParameterUnit.DEG),
                        oppositeAngle == null ? 0 : parameters.value(oppositeAngle, ParameterUnit.DEG),
                        operation,
                        VoxelBrew.ProfileOperation.targetRefs(bodies, outputs))
                .feature(id);
        var bindings = parameters
                .bind(new ParameterSet.Target(id, "angle"), binding(angle))
                .bind(new ParameterSet.Target(id, "oppositeAngle"), binding(oppositeAngle));
        if (replace) {
            if (session.document().features().stream().noneMatch(f -> f.id().equals(id) && BodyRevolution.matches(f))) {
                throw new ModelException(id, "Specify an existing revolution with --id");
            }
            session.replace(feature, bindings);
        } else {
            session.add(feature, bindings);
        }
        return save(session);
    }

    private void validateAngles() {
        if ((extent == BodyRevolution.Extent.FULL) != (angle == null)) {
            throw new IllegalArgumentException("--angle is required for partial or symmetric extent only");
        }
        if ((extent == BodyRevolution.Extent.TWO_SIDES) != (oppositeAngle != null)) {
            throw new IllegalArgumentException("--opposite-angle is required for two-sides extent only");
        }
    }

    private BodyRevolution.Source profile(ModelSession session) {
        if (source.sketch != null) {
            return new BodyRevolution.SketchProfile(selectProfile(session, source.sketch, regions, includeEnclosed));
        }
        if (!regions.isEmpty() || includeEnclosed) {
            throw new IllegalArgumentException("--region and --include-enclosed require --sketch");
        }
        return new BodyRevolution.PlanarFace(topology(Selection.FACE, source.face));
    }
}
