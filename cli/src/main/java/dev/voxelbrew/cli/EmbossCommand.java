package dev.voxelbrew.cli;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.ModelException;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.model.BodyEmboss;
import dev.voxelbrew.engine.model.EmbossFace;
import dev.voxelbrew.engine.model.ModelSession;
import dev.voxelbrew.importer.DocumentSource;
import java.util.List;
import java.util.Map;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "emboss",
        description = "Add or remove material by wrapping sketch regions onto selected faces of one body.",
        mixinStandardHelpOptions = true)
final class EmbossCommand extends VoxelBrew.ProfileOperation {
    @Option(
            names = "--face",
            required = true,
            split = ",",
            description = "Zero-based indices from designer body topology. For curved faces, add --cylinders.")
    List<Integer> faces;

    @Option(names = "--depth", required = true, description = "Signed depth (mm). Negative removes material.")
    String depth;

    @Option(names = "--horizontal", defaultValue = "0", description = "Horizontal profile offset (mm).")
    String horizontal;

    @Option(names = "--vertical", defaultValue = "0", description = "Vertical profile offset (mm).")
    String vertical;

    @Option(names = "--angle", defaultValue = "0", description = "In-plane rotation (degrees).")
    String angle;

    @Option(names = "--flip-normal", description = "Reverse the sketch normal for profile placement.")
    boolean flipNormal;

    @Option(
            names = "--tangent-chain",
            negatable = true,
            defaultValue = "true",
            description = "Continue across adjacent patches of the same surface. Default: ${DEFAULT-VALUE}.")
    boolean tangentChain;

    EmbossCommand(DocumentSource documents, DocumentSave documentWriter) {
        super(documents, documentWriter);
    }

    @Override
    public Integer call() throws Exception {
        if (expectedRevision == null) {
            throw new IllegalArgumentException("--face requires --revision from designer body topology");
        }
        var refs = targets();
        if (refs.size() != 1) throw new IllegalArgumentException("Specify one target with --body-feature");
        var target = refs.getFirst();
        var session = session();
        var profile = selectedProfile(session);
        var parameters = session.document().parameters();
        var definition = new BodyEmboss(
                profile,
                target,
                selectFaces(session, target),
                parameters.value(depth, ParameterUnit.MM),
                parameters.value(horizontal, ParameterUnit.MM),
                parameters.value(vertical, ParameterUnit.MM),
                parameters.value(angle, ParameterUnit.DEG),
                flipNormal,
                tangentChain);
        apply(session, definition.feature(id));
        Map.of("depth", depth, "horizontal", horizontal, "vertical", vertical, "angle", angle)
                .forEach((field, expression) -> session.bindExpression(id, field, expression));
        return save(session);
    }

    private List<EmbossFace> selectFaces(ModelSession session, Feature.BodyRef target) {
        var before = session;
        if (replace) {
            var history = session.document().features();
            int index = java.util.stream.IntStream.range(0, session.document().cursor())
                    .filter(i -> history.get(i).id().equals(id) && BodyEmboss.matches(history.get(i)))
                    .findFirst()
                    .orElseThrow(() -> new ModelException(id, "Specify an active emboss feature with --id"));
            before = new ModelSession(session.document());
            before.setCursor(index);
        }
        try (var evaluation = before.evaluate(pluginDirectory)) {
            var solid = evaluation.requireCompleteDocument().stream()
                    .filter(body -> body.output().equals(target))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Target body is unavailable: " + target))
                    .solid();
            var planes = solid.planarFaces();
            var cylinders = solid.cylindricalFaces();
            return faces.stream()
                    .map(index -> EmbossFace.attach(index, planes, cylinders))
                    .toList();
        }
    }
}
