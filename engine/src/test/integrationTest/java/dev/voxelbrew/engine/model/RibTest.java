package dev.voxelbrew.engine.model;

import static dev.voxelbrew.api.model.sketch.SketchGeometry.Kind.LINE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.geometry.Solid;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.List;
import org.junit.jupiter.api.Test;

class RibTest {
    private static Rib addRib(ModelSession session, Rib.ThicknessDirection direction, boolean reverse, Double depth) {
        var xy = Feature.Plane.origin("XY");
        session.add(new Feature.Sketch("base", "rect", xy, new Feature.Rectangle(0, 0, 10, 4)));
        session.add(new Feature.Extrude("body", new Feature.ProfileRef("base", "rect"), 10));
        var line = SketchGeometry.entity("line", LINE, false, 1, 7, 9, 7);
        var geometry = new SketchGeometry(List.of(line), List.of(), List.of());
        var plane = new Feature.Plane("rib-plane", 5, xy.frame(), null);
        session.add(new Feature.Sketch("section", "sketch", plane, new Feature.Constrained(geometry)));
        var open = SketchProfiles.openProfiles(geometry).getFirst();
        var rib = new Rib(
                new Feature.ProfileRef("section", open.id()),
                new Feature.BodyRef("body", "body"),
                2,
                direction,
                reverse,
                depth);
        session.add(rib.feature("rib"));
        return rib;
    }

    @Test
    void trimsAtTheFirstFaceAndReplaysAfterSaveAndUndo() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var rib = addRib(session, Rib.ThicknessDirection.SYMMETRIC, false, null);
        assertThat(session.undo()).isTrue();
        try (var result = session.evaluate()) {
            assertThat(result.bodies()).extracting(Evaluation.Body::output).containsExactly(rib.target());
        }
        assertThat(session.redo()).isTrue();
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(Rib.from(reopened.features().getLast())).isEqualTo(rib);
        try (var result = Evaluator.evaluate(reopened)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies())
                    .extracting(Evaluation.Body::output)
                    .containsExactly(new Feature.BodyRef("rib", "body"));
            var body = result.bodies().getFirst().solid();
            assertThat(body.volume()).isCloseTo(448, offset(1e-6));
            assertThat(body.contains(5, 6, 4.5)).isTrue();
            assertThat(body.contains(5, 6, 5.5)).isTrue();
            assertThat(body.contains(5, 6, 6.5)).isFalse();
        }
    }

    @Test
    void fixedDepthCanStartOnOneSideOfTheSketch() {
        var session = new ModelSession(CadDocument.empty());
        addRib(session, Rib.ThicknessDirection.FROM_TOP, false, 4.0);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var body = result.bodies().getFirst().solid();
            assertThat(body.volume()).isCloseTo(448, offset(1e-6));
            assertThat(body.contains(5, 6, 3.5)).isTrue();
            assertThat(body.contains(5, 6, 5.5)).isFalse();
        }
    }

    @Test
    void fixedDepthPreservesTheShapeOfACurvedProfileAtTheEndOfTheSweep() {
        var arc = SketchGeometry.entity("arc", SketchGeometry.Kind.ARC, false, 5, 6, 2, Math.PI, -Math.PI);
        var geometry = new SketchGeometry(List.of(arc), List.of(), List.of());
        var open = SketchProfiles.openProfiles(geometry).getFirst();
        try (var target = Solid.rectanglePrism(0, 0, 0, 10, 4, 10);
                var result = target.rib(open.curves(), open.start(), open.end(), 4, 2, false, 3.0)) {
            assertThat(result.contains(5, 4.5, 5)).isFalse();
            assertThat(result.contains(5, 6, 5)).isTrue();
        }
    }

    @Test
    void toNextStopsAboveAnOverhangEvenWhenTheVoidIsConnectedAroundIt() {
        var line = SketchGeometry.entity("line", LINE, false, 1, 7, 9, 7);
        var geometry = new SketchGeometry(List.of(line), List.of(), List.of());
        var open = SketchProfiles.openProfiles(geometry).getFirst();
        try (var floor = Solid.rectanglePrism(0, 0, 0, 10, 2, 10);
                var support = Solid.rectanglePrism(0, 2, 0, 2, 3, 10);
                var shelf = Solid.rectanglePrism(2, 4, 0, 4, 1, 10);
                var target = floor.join(List.of(support, shelf));
                var result = target.rib(open.curves(), open.start(), open.end(), 4, 2, false, null)) {
            assertThat(target.volume()).isCloseTo(300, offset(1e-6));
            assertThat(result.volume()).isCloseTo(350, offset(1e-6));
            assertThat(result.contains(4, 3, 5)).isFalse();
            assertThat(result.contains(4, 6, 5)).isTrue();
            assertThat(result.contains(8, 3, 5)).isTrue();
        }
    }

    @Test
    void reverseWithoutATerminatingFaceDoesNotConsumeTheTarget() {
        var session = new ModelSession(CadDocument.empty());
        var rib = addRib(session, Rib.ThicknessDirection.SYMMETRIC, true, null);
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().message()).contains("no next face");
            assertThat(result.bodyIds()).containsOnlyKeys(rib.target());
        }
    }
}
