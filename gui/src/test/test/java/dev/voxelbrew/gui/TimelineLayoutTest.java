package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.assertThat;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.TimelineGroup;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class TimelineLayoutTest {
    private static final List<Feature> FEATURES = IntStream.rangeClosed(1, 6)
            .<Feature>mapToObj(index -> new Feature.Sketch(
                    "f" + index, "p" + index, Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 2, 2)))
            .toList();

    private static TimelineGroup group(String id, int first, int last, boolean rolled) {
        return new TimelineGroup(id, id, TimelineGroup.Color.TEAL, "f" + first, "f" + last, rolled);
    }

    @Test
    void mapsSteppingAndSnappingAcrossARolledGroup() {
        var group = group("Housing", 3, 5, true);
        var layout = TimelineLayout.of(FEATURES, List.of(group), ignored -> 84);
        assertThat(layout.positions()).containsExactly(0, 1, 2, 5, 6);
        assertThat(layout.step(2, 1)).isEqualTo(5);
        assertThat(layout.step(5, -1)).isEqualTo(2);
        assertThat(layout.nearest(layout.coordinate(2) + 1)).isEqualTo(2);
        assertThat(layout.nearest(layout.coordinate(5) - 1)).isEqualTo(5);
        assertThat(TimelineLayout.of(FEATURES, List.of(group.withRolled(false)), ignored -> 84)
                        .positions())
                .containsExactly(0, 1, 2, 3, 4, 5, 6);
    }

    @Test
    void sizesGroupsToTheirLabelsOrVisibleFeaturesAndChecksDraftRanges() {
        var shortName = group("one", 1, 2, false);
        var longName = group("two", 4, 4, false);
        var rolled = group("three", 5, 6, true);
        var layout = TimelineLayout.of(
                FEATURES, List.of(shortName, longName, rolled), group -> group.equals(longName) ? 128 : 64);
        assertThat(layout.entries())
                .extracting(entry -> entry.right() - entry.left())
                .containsExactly(76.0, 38.0, 128.0, 64.0);
        assertThat(layout.overlaps(shortName.id(), 0, 3)).isFalse();
        assertThat(layout.overlaps(shortName.id(), 0, 4)).isTrue();
    }

    @Test
    void coversAdjacentGroupsFirstLastAndTheWholeTimeline() {
        var adjacent =
                TimelineLayout.of(FEATURES, List.of(group("one", 1, 3, true), group("two", 4, 6, true)), ignored -> 84);
        assertThat(adjacent.positions()).containsExactly(0, 3, 6);
        assertThat(adjacent.step(3, -1)).isZero();
        assertThat(adjacent.step(3, 1)).isEqualTo(6);
        var whole = TimelineLayout.of(FEATURES, List.of(group("all", 1, 6, true)), ignored -> 84);
        assertThat(whole.positions()).containsExactly(0, 6);
        assertThat(whole.nearest(-100)).isZero();
        assertThat(whole.nearest(whole.width() + 100)).isEqualTo(6);
        assertThat(whole.step(6, -1)).isZero();
        assertThat(whole.step(0, 1)).isEqualTo(6);
    }
}
