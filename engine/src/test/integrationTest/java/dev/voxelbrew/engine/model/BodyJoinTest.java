package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BodyJoinTest {
    private static Feature.BodyRef addBox(ModelSession session, String id, double x, double width) {
        String sketch = id + "-sketch";
        session.add(new Feature.Sketch(
                sketch, "rectangle", Feature.Plane.origin("XY"), new Feature.Rectangle(x, 0, width, 10)));
        session.add(new Feature.Extrude(id, new Feature.ProfileRef(sketch, "rectangle"), 10));
        return new Feature.BodyRef(id, "body");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void joinsThreeBodiesAndReplaysAfterSaveAndUndo(boolean keepOriginals) throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var left = addBox(session, "left", 0, 10);
        var middle = addBox(session, "middle", 8, 10);
        var right = addBox(session, "right", 16, 10);
        var unrelated = addBox(session, "other", 40, 10);
        var join = new BodyJoin(List.of(left, middle, right), keepOriginals);
        session.add(join.feature("join"));

        assertThat(session.undo()).isTrue();
        try (var result = session.evaluate()) {
            assertThat(result.bodies())
                    .extracting(Evaluation.Body::output)
                    .containsExactly(left, middle, right, unrelated);
        }
        assertThat(session.redo()).isTrue();
        var reopened = DocumentCodec.decode(DocumentCodec.encode(session.document()));
        assertThat(BodyJoin.from(reopened.features().getLast())).isEqualTo(join);
        try (var result = Evaluator.evaluate(reopened)) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            var output = new Feature.BodyRef("join", "body");
            var expected = keepOriginals ? List.of(left, middle, right, unrelated, output) : List.of(unrelated, output);
            assertThat(result.bodies()).extracting(Evaluation.Body::output).containsExactlyElementsOf(expected);
            assertThat(result.bodies().getLast().solid().volume()).isCloseTo(2600, offset(1e-6));
        }
    }

    @Test
    void acceptsAnEnclosedBodyEvenWhenTheOuterVolumeStaysTheSame() {
        var session = new ModelSession(CadDocument.empty());
        var outer = addBox(session, "outer", 0, 10);
        var inner = addBox(session, "inner", 3, 2);
        session.add(new BodyJoin(List.of(outer, inner), false).feature("join"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).as(result.diagnostics().toString()).isTrue();
            assertThat(result.bodies()).hasSize(1);
            assertThat(result.bodies().getFirst().solid().volume()).isCloseTo(1000, offset(1e-6));
        }
    }

    @Test
    void reportsDisconnectedBodiesWithoutConsumingTheInputs() {
        var session = new ModelSession(CadDocument.empty());
        var first = addBox(session, "first", 0, 10);
        var second = addBox(session, "second", 20, 10);
        session.add(new BodyJoin(List.of(first, second), false).feature("join"));
        try (var result = session.evaluate()) {
            assertThat(result.valid()).isFalse();
            assertThat(result.diagnostics().getLast().message()).contains("exactly one solid");
            assertThat(result.bodyIds()).containsOnlyKeys(first, second);
            assertThatThrownBy(result::requireCompleteDocument).isInstanceOf(IllegalStateException.class);
        }
    }
}
