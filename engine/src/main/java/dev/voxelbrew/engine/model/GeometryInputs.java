package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.Feature;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import lombok.experimental.UtilityClass;

/** Direct inputs used by replay. An empty output name identifies a sketch or construction datum. */
@UtilityClass
class GeometryInputs {
    static List<Feature.BodyRef> of(Feature feature) {
        return switch (feature) {
            case ConstructionFeature c ->
                c.inputs().stream().flatMap(GeometryInputs::constructionInput).toList();
            case Feature.Sketch s -> {
                var plane = s.plane();
                if (!plane.constructionSupport().isEmpty()) yield List.of(definition(plane.constructionSupport()));
                yield plane.support() == null
                        ? List.of()
                        : List.of(plane.support().body());
            }
            case Feature.Extrude e -> List.of(definition(e.profile().sketchId()));
            case Feature.Custom custom
            when BodyExtrusion.matches(custom) -> {
                var extrusion = BodyExtrusion.from(custom);
                var inputs = new ArrayList<>(targets(extrusion.extrusion().profile(), extrusion.targets()));
                for (var position : new ExtrusionStart[] {extrusion.start(), extrusion.end()}) {
                    if (position instanceof ExtrusionStart.Plane plane
                            && plane.source() != ExtrusionStart.Plane.Source.ORIGIN) {
                        inputs.add(definition(plane.id()));
                    } else if (position instanceof ExtrusionStart.BodyFace face) {
                        inputs.add(face.body());
                    }
                }
                yield inputs;
            }
            case Feature.Custom custom
            when BodySweep.matches(custom) -> BodySweep.from(custom).inputs();
            case Feature.Custom custom
            when BodyRevolution.matches(custom) -> revolutionInputs(BodyRevolution.from(custom));
            case Feature.Custom custom
            when CutTargets.through(custom) ->
                targets(
                        CutTargets.firstThroughCut(custom).profile(),
                        CutTargets.throughTargets(custom).bodies());
            case Feature.ThroughCut cut -> targets(cut.profile(), List.of(cut.body()));
            case Feature.Custom custom
            when BodyEmboss.matches(custom) -> {
                var emboss = BodyEmboss.from(custom);
                yield targets(emboss.profile(), List.of(emboss.target()));
            }
            case Feature.Custom custom
            when BodyLoft.matches(custom) -> {
                var loft = BodyLoft.from(custom);
                var inputs = new ArrayList<>(loft.targets());
                for (var section : loft.sections()) {
                    inputs.add(
                            switch (section) {
                                case BodyLoft.SketchSection s ->
                                    definition(s.profile().sketchId());
                                case BodyLoft.FaceSection f -> f.face().body();
                            });
                }
                yield inputs;
            }
            case Feature.Custom custom
            when BodyPattern.matches(custom) -> List.of(BodyPattern.from(custom).source());
            case Feature.Custom custom
            when BodyJoin.matches(custom) -> BodyJoin.from(custom).bodies();
            case Feature.Custom custom
            when Rib.matches(custom) -> {
                var rib = Rib.from(custom);
                yield targets(rib.profile(), List.of(rib.target()));
            }
            case Feature.Custom ignored -> List.of();
            case Feature.SplitBody split -> List.of(split.body());
            case Feature.EdgeFinish finish -> List.of(finish.body());
            case Feature.Shell shell -> List.of(shell.body());
        };
    }

    private static List<Feature.BodyRef> revolutionInputs(BodyRevolution revolution) {
        var source = switch (revolution.source()) {
            case BodyRevolution.SketchProfile sketch ->
                Stream.of(definition(sketch.profile().sketchId()));
            case BodyRevolution.PlanarFace face -> constructionInput(face.input());
        };
        var axis = switch (revolution.axis()) {
            case BodyRevolution.SketchLine line -> Stream.of(definition(line.sketchId()));
            case BodyRevolution.AxisReference reference -> constructionInput(reference.input());
        };
        return Stream.concat(Stream.concat(source, axis), revolution.targets().stream())
                .distinct()
                .toList();
    }

    private static Stream<Feature.BodyRef> constructionInput(Input input) {
        return switch (input.selection()) {
            case FACE, EDGE, VERTEX -> Stream.of(new Feature.BodyRef(input.source(), input.output()));
            case DATUM -> Stream.of(definition(input.source()));
            default -> Stream.empty();
        };
    }

    private static Feature.BodyRef definition(String id) {
        return new Feature.BodyRef(id, "");
    }

    private static List<Feature.BodyRef> targets(Feature.ProfileRef profile, List<Feature.BodyRef> bodies) {
        var inputs = new ArrayList<Feature.BodyRef>(1 + bodies.size());
        inputs.add(definition(profile.sketchId()));
        inputs.addAll(bodies);
        return inputs;
    }
}
