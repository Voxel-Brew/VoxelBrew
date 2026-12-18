package dev.voxelbrew.cli;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.model.BodyLoft;
import dev.voxelbrew.engine.model.Evaluation;
import dev.voxelbrew.engine.model.ModelSession;
import dev.voxelbrew.importer.DocumentSource;
import java.util.ArrayList;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "loft", description = "Create a solid through ordered sections.", mixinStandardHelpOptions = true)
final class LoftCommand extends VoxelBrew.AddFeature {
    @Option(
            names = "--section",
            required = true,
            paramLabel = "SECTION",
            description = "Repeat in loft order. Use sketch-id[:profile-id] or face:feature-id:output:face-index.")
    List<String> sections = List.of();

    @Option(names = "--operation", defaultValue = "NEW_BODY", description = "new-body, join, cut, or intersect.")
    BodyLoft.Operation operation;

    @Option(
            names = "--target",
            paramLabel = "FEATURE[:OUTPUT]",
            description = "Repeat for each target body. Output defaults to body.")
    List<String> targets = List.of();

    @Option(names = "--keep-edges", description = "Keep edges between faces on coincident surfaces.")
    boolean keepEdges;

    @Option(names = "--replace", description = "Replace the active loft identified by --id.")
    boolean replace;

    private static Feature.BodyRef target(String value) {
        var parts = value.split(":", -1);
        if (parts.length > 2 || parts[0].isBlank() || (parts.length == 2 && parts[1].isBlank())) {
            throw new IllegalArgumentException("Expected a target as feature-id[:output]: " + value);
        }
        return new Feature.BodyRef(parts[0], parts.length == 1 ? "body" : parts[1]);
    }

    LoftCommand(DocumentSource documents, DocumentSave documentWriter) {
        super(documents, documentWriter);
    }

    @Override
    public Integer call() throws Exception {
        if (replace && id == null) throw new IllegalArgumentException("--replace requires --id");
        var session = session();
        int position = insertionPosition(session);
        var refs = sectionReferences(session, position);
        var loft = new BodyLoft(
                refs, operation, targets.stream().map(LoftCommand::target).toList(), !keepEdges);
        if (replace) session.replace(loft.feature(id));
        else session.add(loft.feature(id));
        return save(session);
    }

    private int insertionPosition(ModelSession session) {
        var document = session.document();
        if (!replace) return document.cursor();
        for (int i = 0; i < document.cursor(); i++) {
            var feature = document.features().get(i);
            if (feature.id().equals(id) && BodyLoft.matches(feature)) return i;
        }
        throw new IllegalArgumentException("Choose an active loft with --id: " + id);
    }

    private List<BodyLoft.Section> sectionReferences(ModelSession session, int position) {
        if (sections.size() < 2 || sections.size() > BodyLoft.MAX_SECTIONS) {
            throw new IllegalArgumentException("Specify between 2 and " + BodyLoft.MAX_SECTIONS + " sections");
        }
        if (sections.stream().noneMatch(value -> value.startsWith("face:"))) {
            return sections.stream().map(value -> sketchSection(session, value)).toList();
        }
        if (expectedRevision == null) {
            throw new IllegalArgumentException("Face sections require --revision from designer body topology");
        }
        var before = new ModelSession(session.document());
        before.setCursor(position);
        var refs = new ArrayList<BodyLoft.Section>();
        try (var evaluation = before.evaluate(pluginDirectory)) {
            for (var value : sections) {
                refs.add(value.startsWith("face:") ? faceSection(evaluation, value) : sketchSection(session, value));
            }
        }
        return refs;
    }

    private BodyLoft.Section sketchSection(ModelSession session, String value) {
        var parts = value.split(":", -1);
        if (parts.length != 2) return new BodyLoft.SketchSection(profileRef(session, value));
        sourceSketch(session, parts[0]);
        return new BodyLoft.SketchSection(new Feature.ProfileRef(parts[0], parts[1]));
    }

    private BodyLoft.Section faceSection(Evaluation evaluation, String value) {
        var parts = value.split(":", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("Expected a face section as face:feature-id:output:face-index");
        }
        var ref = new Feature.BodyRef(parts[1], parts[2]);
        var body = evaluation.bodies().stream()
                .filter(candidate -> candidate.output().equals(ref))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown section body output: " + ref));
        return BodyLoft.FaceSection.attach(ref, body.solid().planarFaces(), Integer.parseInt(parts[3]));
    }
}
