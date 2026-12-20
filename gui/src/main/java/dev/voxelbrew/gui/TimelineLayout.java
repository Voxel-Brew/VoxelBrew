package dev.voxelbrew.gui;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.TimelineGroup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.function.ToDoubleFunction;

/** Maps timeline coordinates to the boundaries between visible history steps. */
record TimelineLayout(List<Entry> entries, List<Integer> positions, List<Double> coordinates) {
    private static final double FEATURE_WIDTH = 38;

    record Entry(int first, int end, TimelineGroup group, double left, double right) {}

    static TimelineLayout of(
            List<Feature> features, List<TimelineGroup> groups, ToDoubleFunction<TimelineGroup> groupLabelWidth) {
        var indices = new HashMap<String, Integer>();
        for (int i = 0; i < features.size(); i++) {
            indices.put(features.get(i).id(), i);
        }
        var starts = new HashMap<Integer, TimelineGroup>();
        groups.forEach(group -> starts.put(indices.get(group.firstFeatureId()), group));
        var entries = new ArrayList<Entry>();
        var positions = new ArrayList<Integer>();
        var coordinates = new ArrayList<Double>();
        positions.add(0);
        coordinates.add(0.0);
        double x = 0;
        for (int first = 0; first < features.size(); ) {
            var group = starts.get(first);
            int end = group == null ? first + 1 : indices.get(group.lastFeatureId()) + 1;
            double left = x;
            if (group != null && group.rolled()) {
                x += groupLabelWidth.applyAsDouble(group);
                positions.add(end);
                coordinates.add(x);
            } else {
                double width = group == null
                        ? FEATURE_WIDTH
                        : Math.max(FEATURE_WIDTH, groupLabelWidth.applyAsDouble(group) / (end - first));
                for (int i = first; i < end; i++) {
                    x += width;
                    positions.add(i + 1);
                    coordinates.add(x);
                }
            }
            entries.add(new Entry(first, end, group, left, x));
            first = end;
        }
        return new TimelineLayout(entries, positions, coordinates);
    }

    TimelineLayout {
        entries = List.copyOf(entries);
        positions = List.copyOf(positions);
        coordinates = List.copyOf(coordinates);
    }

    boolean overlaps(String groupId, int first, int end) {
        return entries.stream()
                .anyMatch(entry -> entry.group() != null
                        && !entry.group().id().equals(groupId)
                        && first < entry.end()
                        && end > entry.first());
    }

    double width() {
        return coordinates.getLast();
    }

    double coordinate(int position) {
        int found = Collections.binarySearch(positions, position);
        return coordinates.get(found < 0 ? -found - 1 : found);
    }

    int step(int position, int direction) {
        int found = Collections.binarySearch(positions, position);
        int next = found >= 0 ? found + direction : -found - 1 + Math.min(direction, 0);
        return positions.get(Math.clamp(next, 0, positions.size() - 1));
    }

    int nearest(double x) {
        int found = Collections.binarySearch(coordinates, x);
        if (found >= 0) return positions.get(found);
        int next = -found - 1;
        if (next == 0) return positions.getFirst();
        if (next == positions.size()) return positions.getLast();
        return positions.get(x - coordinates.get(next - 1) < coordinates.get(next) - x ? next - 1 : next);
    }
}
