package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.assertThat;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import java.util.List;
import org.junit.jupiter.api.Test;

class RevolutionEditorTest {
    @Test
    void acceptsClosedProfilesAndRejectsAnAxisOnlySketch() {
        var plane = Feature.Plane.origin("XY");
        var rectangle = new Feature.Sketch("rectangle", "profile", plane, new Feature.Rectangle(2, 0, 3, 4));
        var line = new SketchGeometry.Entity("axis", SketchGeometry.Kind.LINE, List.of(0d, 0d, 0d, 5d), true);
        var axis = new Feature.Sketch(
                "axis-sketch",
                "profile",
                plane,
                new Feature.Constrained(new SketchGeometry(List.of(line), List.of(), List.of())));

        assertThat(RevolutionEditor.hasSketchProfile(rectangle)).isTrue();
        assertThat(RevolutionEditor.hasSketchProfile(axis)).isFalse();
    }
}
