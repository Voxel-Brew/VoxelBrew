package dev.voxelbrew.engine.model;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.ModelException;
import dev.voxelbrew.api.model.TimelineGroup;
import dev.voxelbrew.api.model.printing.PrintArtifact;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelSessionTest {
    private static Feature sketch(String id) {
        return new Feature.Sketch(id, id, Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 60, 40));
    }

    @Test
    void insertsBetweenEndpointsAndKeepsOutsideInsertionsSeparate() {
        var session = new ModelSession(new CadDocument("doc", List.of(sketch("a"), sketch("b")), 0));
        session.createTimelineGroup("Housing", TimelineGroup.Color.BLUE, "a", "b");
        var group = session.document().timelineGroups().getFirst();
        session.add(sketch("before"));
        session.setCursor(3);
        session.add(sketch("after"));
        session.setCursor(2);
        session.add(sketch("inside"));
        assertThat(session.document().features())
                .extracting(Feature::id)
                .containsExactly("before", "a", "inside", "b", "after");
        assertThat(session.document().timelineGroups()).containsExactly(group);

        session.deleteFeatures(1, 2);
        assertThat(session.document().timelineGroups()).containsExactly(group.withRange("inside", "b"));
        session.deleteFeatures(2, 3);
        assertThat(session.document().timelineGroups()).containsExactly(group.withRange("inside", "inside"));
        session.deleteFeatures(1, 2);
        assertThat(session.document().timelineGroups()).isEmpty();
        session.undo();
        assertThat(session.document().timelineGroups()).containsExactly(group.withRange("inside", "inside"));
        session.undo();
        session.undo();
        assertThat(session.document().timelineGroups()).containsExactly(group);
        session.redo();
        assertThat(session.document().timelineGroups()).containsExactly(group.withRange("inside", "b"));
    }

    @Test
    void rollingAppliesTheRestOfTheGroupWithoutConsumingUndoAndRedo() {
        var definitions = List.of(sketch("a"), sketch("b"), sketch("c"), sketch("d"));
        var session = new ModelSession(new CadDocument("doc", definitions, 2));
        session.createTimelineGroup("Housing", TimelineGroup.Color.BLUE, "b", "d");
        var group = session.document().timelineGroups().getFirst();
        session.editDimension("c", "width", 42);
        var edited = session.document().features();

        session.setTimelineGroupRolled(group.id(), true);
        assertThat(session.document().cursor()).isEqualTo(4);
        assertThat(session.document().timelineGroups()).containsExactly(group.withRolled(true));
        session.undo();
        assertThat(session.document().features()).isEqualTo(definitions);
        assertThat(session.document().timelineGroups()).containsExactly(group);
        assertThat(session.canRedo()).isTrue();

        session.setTimelineGroupRolled(group.id(), true);
        session.redo();
        assertThat(session.document().features()).isEqualTo(edited);
        assertThat(session.document().timelineGroups()).containsExactly(group);
        assertThat(session.document().cursor()).isEqualTo(4);

        session.setCursor(3);
        session.setTimelineGroupRolled(group.id(), true);
        assertThat(session.document().cursor()).isEqualTo(4);
        session.setTimelineGroupRolled(group.id(), false);
        assertThat(session.document().cursor()).isEqualTo(4);
    }

    @Test
    void groupEditsAreUndoableAndPreservePrintOutputAtTheSameMarker() {
        var original = new CadDocument("doc", List.of(sketch("a"), sketch("b"), sketch("c")), 3)
                .withGcode(Map.of("plate", List.of("G1 X1")))
                .withPrintArtifacts(Map.of("plate", PrintArtifact.of("gcode.3mf", new byte[] {1, 2}, Map.of())));
        var session = new ModelSession(original);
        session.createTimelineGroup("Housing", TimelineGroup.Color.BLUE, "a", "b");
        var group = session.document().timelineGroups().getFirst();
        session.setTimelineGroupRolled(group.id(), true);
        var edited = new TimelineGroup(group.id(), "Base", TimelineGroup.Color.ORANGE, "b", "c", true);
        session.updateTimelineGroup(edited);
        session.ungroupTimeline(group.id());
        assertThat(session.document()).isEqualTo(original);
        session.undo();
        assertThat(session.document().timelineGroups()).containsExactly(edited);
        session.undo();
        assertThat(session.document().timelineGroups()).containsExactly(group.withRolled(true));
        session.undo();
        assertThat(session.document()).isEqualTo(original);
        session.redo();
        assertThat(session.document().gcode()).isEqualTo(original.gcode());
        assertThat(session.document().printArtifacts()).isEqualTo(original.printArtifacts());
    }

    @Test
    void deletionPreservesCursorIdentityAndIsOneUndoTransaction() {
        var session = new ModelSession(CadDocument.empty());
        for (int i = 0; i < 4; i++) {
            session.add(new Feature.Sketch(
                    "s" + i, "p" + i, new Feature.Plane("origin-xy", 0), new Feature.Rectangle(0, 0, 60, 40)));
        }
        var original = session.document().features();
        session.setCursor(2);
        session.deleteFeatures(0, 2);
        assertThat(session.document().cursor()).isEqualTo(0);
        assertThat(session.document().features()).isEqualTo(original.subList(2, 4));
        session.undo();
        assertThat(session.document().features()).isEqualTo(original);
        session.redo();
        assertThat(session.document().features()).isEqualTo(original.subList(2, 4));
        session.setCursor(2);
        session.deleteFeatures(1, 2);
        assertThat(session.document().cursor()).isEqualTo(1);
        session.undo();
        session.deleteFeatures(1, 2);
        assertThat(session.document().features().size()).isEqualTo(1);
        var before = session.snapshot();
        assertThatThrownBy(() -> session.deleteFeatures(0, 2)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThat(session.snapshot()).isEqualTo(before);
    }

    @Test
    void sharedOffsetPlaneEditsAreOneTransactionAndOriginIsFixed() {
        var session = new ModelSession(CadDocument.empty());
        var plane = new Feature.Plane("offset-12", 12);
        session.add(new Feature.Sketch("one", "one.profile", plane, new Feature.Rectangle(0, 0, 60, 40)));
        session.add(new Feature.Sketch("two", "two.profile", plane, new Feature.Circle(10, 10, 4)));
        session.editDimension("one", "offsetZ", 15);
        for (var feature : session.document().features()) {
            assertThat(((Feature.Sketch) feature).plane().offsetZ()).isEqualTo(15);
        }
        session.undo();
        for (var feature : session.document().features()) {
            assertThat(((Feature.Sketch) feature).plane().offsetZ()).isEqualTo(12);
        }
        var reference = new ModelSession(CadDocument.empty());
        reference.add(new Feature.Sketch(
                "plate", "profile", new Feature.Plane("origin-xy", 0), new Feature.Rectangle(0, 0, 60, 40)));
        var before = reference.document();
        assertThatThrownBy(() -> reference.editDimension("plate", "offsetZ", 12))
                .isInstanceOf(ModelException.class);
        assertThat(reference.document()).isEqualTo(before);
    }
}
