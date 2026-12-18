package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.mesh.MeshValidation;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class BodyLoftTest {
    private static BodyLoft.SketchSection addSection(ModelSession session, String id, double z, Feature.Profile body) {
        var plane = z == 0 ? Feature.Plane.origin("XY") : new Feature.Plane(id + "-plane", z);
        session.add(new Feature.Sketch(id, "profile", plane, body));
        return new BodyLoft.SketchSection(new Feature.ProfileRef(id, "profile"));
    }

    @Test
    void buildsLoftFromRectangleToCircleThroughThreeOrderedSectionsAndReopens() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var bottom = addSection(session, "bottom", 0, new Feature.Rectangle(-10, -10, 20, 20));
        var middle = addSection(session, "middle", 10, new Feature.Rectangle(-7, -7, 14, 14));
        var top = addSection(session, "top", 20, new Feature.Circle(0, 0, 9));
        var loft = new BodyLoft(List.of(bottom, middle, top), BodyLoft.Operation.NEW_BODY, List.of(), true);
        session.add(loft.feature("loft"));
        assertThat(session.undo()).isTrue();
        try (var result = session.evaluate()) {
            assertThat(result.bodies()).isEmpty();
        }
        assertThat(session.redo()).isTrue();
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(BodyLoft.from(reopened.features().getLast())).isEqualTo(loft);
        try (var result = Evaluator.evaluate(reopened)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies())
                    .extracting(Evaluation.Body::output)
                    .containsExactly(new Feature.BodyRef("loft", "body"));
            var solid = result.bodies().getFirst().solid();
            assertThat(solid.bounds().maxZ()).isCloseTo(20, offset(1e-4));
            assertThat(solid.contains(0, 0, 14)).isTrue();
            assertThat(MeshValidation.inspect(solid.tessellate(MeshOptions.DEFAULT))
                            .closed())
                    .isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(value = BodyLoft.Operation.class, names = "NEW_BODY", mode = EnumSource.Mode.EXCLUDE)
    void modifiesAnExplicitTarget(BodyLoft.Operation operation) {
        var session = new ModelSession(CadDocument.empty());
        var base = addSection(session, "base", 0, new Feature.Rectangle(0, 0, 10, 10));
        session.add(new Feature.Extrude("target", base.profile(), 10));
        var start = addSection(session, "start", 5, new Feature.Rectangle(2, 2, 5, 5));
        var end = addSection(session, "end", 15, new Feature.Rectangle(2, 2, 5, 5));
        var target = new Feature.BodyRef("target", "body");
        session.add(new BodyLoft(List.of(start, end), operation, List.of(target), false).feature("loft"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies()).hasSize(1);
            assertThat(result.bodies().getFirst().id()).isEqualTo("target.body");
            double volume = switch (operation) {
                case JOIN -> 1125;
                case CUT -> 875;
                case INTERSECT -> 125;
                case NEW_BODY -> throw new AssertionError(operation);
            };
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(volume, offset(1e-4));
        }
    }

    @Test
    void acceptsPlanarFaceAndDiagnosesADeletedSketch() {
        var session = new ModelSession(CadDocument.empty());
        var base = addSection(session, "base", 0, new Feature.Rectangle(0, 0, 10, 10));
        session.add(new Feature.Extrude("base-body", base.profile(), 5));
        var next = addSection(session, "next", 15, new Feature.Rectangle(2, 2, 6, 6));
        BodyLoft.FaceSection face;
        try (var result = session.evaluate()) {
            var source = result.bodies().getFirst();
            var faces = source.solid().planarFaces();
            int top = faces.stream()
                    .filter(f -> f.nz() > 0.99)
                    .findFirst()
                    .orElseThrow()
                    .faceIndex();
            face = BodyLoft.FaceSection.attach(source.output(), faces, top);
        }
        var loft = new BodyLoft(List.of(face, next), BodyLoft.Operation.NEW_BODY, List.of(), false);
        session.add(loft.feature("loft"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies().getLast().solid().volume()).isCloseTo(1960.0 / 3, offset(1e-4));
        }
        session.deleteFeatures(2, 3);
        try (var result = session.evaluate()) {
            assertThat(result.diagnostics().getLast().state()).isEqualTo(Evaluation.State.FAILED);
            assertThat(result.diagnostics().getLast().message()).contains("next");
            assertThat(result.bodyIds()).doesNotContainKey(new Feature.BodyRef("loft", "body"));
        }
    }

    @Test
    void rejectsDuplicateSections() {
        var section = new BodyLoft.SketchSection(new Feature.ProfileRef("sketch", "profile"));
        assertThatThrownBy(() -> new BodyLoft(List.of(section, section), BodyLoft.Operation.NEW_BODY, List.of(), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void insertingLoftOrCutRewiresTheSecondTargetWithoutChangingOutputSlots(boolean insertLoft) throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var leftStock = addSection(session, "left-stock", 0, new Feature.Rectangle(0, 0, 10, 10));
        var rightStock = addSection(session, "right-stock", 0, new Feature.Rectangle(10, 0, 10, 10));
        session.add(new Feature.Extrude("left", leftStock.profile(), 10));
        session.add(new Feature.Extrude("right", rightStock.profile(), 10));
        var left = new Feature.BodyRef("left", "body");
        var right = new Feature.BodyRef("right", "body");
        var lower = addSection(session, "lower", 3, new Feature.Rectangle(6, 3, 8, 4));
        var upper = addSection(session, "upper", 7, new Feature.Rectangle(6, 3, 8, 4));
        var drill = addSection(session, "drill", 0, new Feature.Circle(18, 5, 2));
        var sections = List.<BodyLoft.Section>of(lower, upper);
        var loft = new BodyLoft(sections, BodyLoft.Operation.CUT, List.of(left, right), true).feature("loft");
        var cut = new Feature.ThroughCut("cut", drill.profile(), right);
        int insertion = session.document().cursor();
        session.add(insertLoft ? cut : loft);
        session.setCursor(insertion);
        session.add(insertLoft ? loft : cut);
        session.setCursor(session.document().features().size());

        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        var firstLoftOutput = new Feature.BodyRef("loft", CutTargets.output(0));
        var secondLoftOutput = new Feature.BodyRef("loft", CutTargets.output(1));
        var cutOutput = new Feature.BodyRef("cut", CutTargets.output(0));
        if (insertLoft) {
            assertThat(CutTargets.throughTargets(reopened.features().getLast()).bodies())
                    .containsExactly(secondLoftOutput);
        } else {
            var laterLoft = BodyLoft.from(reopened.features().getLast());
            assertThat(laterLoft.targets()).containsExactly(left, cutOutput);
            assertThat(laterLoft.sections()).containsExactlyElementsOf(sections);
        }
        try (var result = Evaluator.evaluate(reopened)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies())
                    .extracting(Evaluation.Body::output)
                    .containsExactly(firstLoftOutput, insertLoft ? cutOutput : secondLoftOutput);
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(936, offset(1e-4));
            assertThat(result.bodies().getLast().solid().volume()).isCloseTo(936 - 10 * Math.PI, offset(1e-4));
        }
    }
}
