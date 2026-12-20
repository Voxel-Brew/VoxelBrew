package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.TimelineGroup;
import dev.voxelbrew.engine.model.BodyEmboss;
import dev.voxelbrew.engine.model.BodyExtrusion;
import dev.voxelbrew.engine.model.BodyRevolution;
import dev.voxelbrew.engine.model.Evaluation;
import dev.voxelbrew.engine.model.ModelSession;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import javafx.animation.PauseTransition;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;
import lombok.extern.slf4j.Slf4j;

/** Compact feature history. Moving its marker changes rollback, never the undo stack. */
@Slf4j
final class FeatureTimeline extends HBox implements AutoCloseable {
    private static final double INSET = 16, HEIGHT = 56, GROUP_HEADER_HEIGHT = 23;
    // Disclosure arrow, swatch, graphic gap, padding, border and the space between adjacent groups.
    private static final double GROUP_LABEL_INSETS = 50;
    private static final Font GROUP_FONT = Font.font(11);
    private static final PseudoClass RANGE_SELECTED = PseudoClass.getPseudoClass("range-selected");

    private final TranslationService translations;

    private final IntConsumer moveCursor;

    private final Consumer<String> select;

    private final Runnable editSelectedFeature;

    private final java.util.function.BiConsumer<Integer, Integer> delete;

    private final Function<Feature, String> name;
    private final Consumer<Consumer<ModelSession>> groupEdit;
    private final Map<Integer, Button> featureButtons = new HashMap<>();
    private final Map<String, Button> groupButtons = new HashMap<>();

    private final Pane track = new Pane();

    private final Pane ticks = new Pane();
    private final Pane groupBackgrounds = new Pane();

    private final Pane features = new Pane();

    private final Region rail = new Region();

    private final Button marker = new Button();

    private final Label empty = new Label(), count = new Label();

    private final ScrollPane scroll = new ScrollPane(track);
    private final TimelineRangeEditor rangeEditor;

    private final Button first, previous, play, next, last;

    private final PauseTransition playback = new PauseTransition(Duration.millis(650));

    private List<Feature> definitions = List.of();
    private List<TimelineGroup> groups = List.of();
    private TimelineLayout layout = TimelineLayout.of(definitions, groups, FeatureTimeline::groupLabelWidth);
    private String selection;
    private List<Evaluation.Diagnostic> diagnostics = List.of();
    private int anchor = -1, rangeEnd = -1;
    private double groupOffset;

    private String documentId;

    private int position, playbackPosition;
    private boolean unavailable, rebuilding, failed, playing, closed, dragging;

    private double dragStartX;

    private double dragStartPosition;

    private static double groupLabelWidth(TimelineGroup group) {
        var label = new Text(group.name());
        label.setFont(GROUP_FONT);
        return Math.ceil(label.getLayoutBounds().getWidth()) + GROUP_LABEL_INSETS;
    }

    private static Background groupTint(TimelineGroup.Color color) {
        var tint = TimelineGroupDialog.paletteColor(color).deriveColor(0, 1, 1, 0.22);
        return new Background(new BackgroundFill(tint, new CornerRadii(5), Insets.EMPTY));
    }

    private static SVGPath path(String content, String style) {
        var path = new SVGPath();
        path.setContent(content);
        path.getStyleClass().add(style);
        path.setMouseTransparent(true);
        return path;
    }

    private static boolean opensEditorOnDoubleClick(Feature feature) {
        return feature instanceof Feature.Sketch
                || BodyExtrusion.matches(feature)
                || dev.voxelbrew.engine.model.BodySweep.matches(feature)
                || BodyRevolution.matches(feature)
                || BodyEmboss.matches(feature)
                || dev.voxelbrew.engine.model.CutTargets.through(feature);
    }

    static Node featureIcon(Feature feature) {
        if (dev.voxelbrew.engine.model.BodySweep.matches(feature)) return OperationIcons.icon("sweep");
        if (BodyRevolution.matches(feature)) return OperationIcons.icon("revolve");
        if (BodyEmboss.matches(feature)) return OperationIcons.icon("emboss");
        if (dev.voxelbrew.engine.model.BodyJoin.matches(feature)) return OperationIcons.icon("join");
        if (dev.voxelbrew.engine.model.Rib.matches(feature)) return OperationIcons.icon("rib");
        if (dev.voxelbrew.engine.model.BodyPattern.matches(feature)) {
            return OperationIcons.icon(dev.voxelbrew.engine.model.BodyPattern.from(feature)
                    .kind()
                    .name()
                    .toLowerCase(java.util.Locale.ROOT));
        }
        if (feature instanceof dev.voxelbrew.api.model.ConstructionFeature construction) {
            return ConstructionIcons.icon(construction.tool());
        }
        if (feature instanceof Feature.Sketch) {
            return new Group(
                    path("M2 4H15V17H2Z", "timeline-sketch-icon"),
                    path("M7 18L8 14L17 5L20 8L11 17Z", "timeline-pencil-icon"));
        }
        if (BodyExtrusion.modifiesBody(feature)) {
            return OperationIcons.extrusion(BodyExtrusion.from(feature).operation());
        }
        if (feature instanceof Feature.EdgeFinish finish) {
            return OperationIcons.icon(finish.kind() == Feature.EdgeFinish.Kind.FILLET ? "fillet" : "chamfer");
        }
        if (feature instanceof Feature.Shell) return OperationIcons.icon("shell");
        return cubeIcon(feature);
    }

    private static Node cubeIcon(Feature feature) {
        var cube = new Group(
                path("M2 6L10 2L18 6L10 10Z", "timeline-cube-top"),
                path("M2 6L10 10V20L2 16Z", "timeline-cube-left"),
                path("M10 10L18 6V16L10 20Z", "timeline-cube-right"));
        if (BodyExtrusion.matches(feature)) {
            cube.getChildren().add(path("M17 5L20 1L23 5H21V14H19V5Z", "timeline-extrude-icon"));
        } else if (dev.voxelbrew.engine.model.CutTargets.through(feature)) {
            cube.getChildren().add(path("M8 5L10 4L13 5L13 8L11 9L8 8Z M10 9V16", "timeline-cut-icon"));
        } else if (feature instanceof Feature.SplitBody) {
            cube.getChildren().add(path("M6 1L14 21", "timeline-split-icon"));
        } else {
            cube.getChildren().add(path("M17 2V10 M13 6H21", "timeline-plugin-icon"));
        }
        return cube;
    }

    FeatureTimeline(
            TranslationService translations,
            IntConsumer moveCursor,
            Consumer<String> select,
            Runnable editSelectedFeature,
            Function<Feature, String> name,
            java.util.function.BiConsumer<Integer, Integer> delete,
            Consumer<Consumer<ModelSession>> groupEdit) {
        this.translations = translations;
        this.moveCursor = moveCursor;
        this.select = select;
        this.editSelectedFeature = editSelectedFeature;
        this.name = name;
        this.delete = delete;
        this.groupEdit = groupEdit;
        setId("feature-timeline");
        getStyleClass().add("timeline");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(8);
        first = transport("timeline-first", "M4 3H6V17H4Z M17 3L7 10L17 17Z", () -> seek(0));
        previous =
                transport("timeline-previous", "M5 3H7V17H5Z M16 4L8 10L16 16Z", () -> seek(layout.step(position, -1)));
        play = transport("timeline-play", "M5 3L17 10L5 17Z", this::togglePlayback);
        next = transport("timeline-next", "M13 3H15V17H13Z M4 4L12 10L4 16Z", () -> seek(layout.step(position, 1)));
        last = transport("timeline-last", "M14 3H16V17H14Z M3 3L13 10L3 17Z", () -> seek(definitions.size()));
        var navigation = new HBox(2, first, previous, play, next, last);
        navigation.setAlignment(Pos.CENTER);
        navigation.getStyleClass().add("timeline-navigation");
        var divider = new Separator(javafx.geometry.Orientation.VERTICAL);
        divider.setPrefHeight(26);
        divider.setMaxHeight(26);
        scroll.setId("timeline-scroll");
        scroll.getStyleClass().add("timeline-scroll");
        scroll.setFitToHeight(true);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinWidth(80);
        scroll.setPrefHeight(HEIGHT + 16);
        HBox.setHgrow(scroll, Priority.ALWAYS);
        count.setId("timeline-position");
        count.getStyleClass().add("timeline-count");
        count.setMinWidth(Region.USE_PREF_SIZE);
        UiHelp.describe(count, translations.translate("timeline.positionHelp"));
        rangeEditor = new TimelineRangeEditor(
                translations, INSET, this::revealCoordinate, this::updateTrackWidth, this::finishRangeEdit);
        getChildren().addAll(navigation, divider, scroll, count);
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE && rangeEditor.active()) {
                finishRangeEdit(null);
                event.consume();
            }
        });
        track.setMinHeight(HEIGHT);
        track.getStyleClass().add("timeline-track");
        ticks.setMouseTransparent(true);
        groupBackgrounds.setMouseTransparent(true);
        features.setPickOnBounds(false);
        rail.setMouseTransparent(true);
        rail.getStyleClass().add("timeline-rail");
        empty.setText(translations.translate("timeline.empty"));
        empty.getStyleClass().add("timeline-empty");
        empty.setMouseTransparent(true);
        empty.relocate(INSET + 12, 18);
        marker.setId("history-cursor");
        marker.getStyleClass().add("timeline-marker");
        marker.setGraphic(path("M1 0H13V6L8 11V44H6V11L1 6Z", "timeline-marker-shape"));
        marker.setCursor(Cursor.H_RESIZE);
        marker.setAccessibleText(translations.translate("timeline.marker"));
        UiHelp.install(marker, translations);
        marker.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            stop();
            dragging = true;
            dragStartX = track.sceneToLocal(e.getSceneX(), e.getSceneY()).getX();
            dragStartPosition = layout.coordinate(position);
            marker.requestFocus();
            e.consume();
        });
        marker.setOnMouseDragged(e -> {
            if (!dragging || unavailable) return;
            double x = track.sceneToLocal(e.getSceneX(), e.getSceneY()).getX();
            request(layout.nearest(dragStartPosition + x - dragStartX));
            revealMarker();
            e.consume();
        });
        marker.setOnMouseReleased(e -> dragging = false);
        marker.setOnContextMenuRequested(e -> {
            stop();
            var item = new MenuItem(translations.translate("timeline.deleteBefore"));
            item.setDisable(unavailable || rebuilding || position == 0);
            item.setOnAction(action -> delete.accept(0, position));
            new ContextMenu(item).show(marker, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        marker.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            int target = switch (e.getCode()) {
                case HOME -> 0;
                case END -> definitions.size();
                case LEFT, DOWN -> layout.step(position, -1);
                case RIGHT, UP -> layout.step(position, 1);
                default -> -1;
            };
            if (target >= 0 || e.getCode() == KeyCode.LEFT || e.getCode() == KeyCode.DOWN) {
                seek(target);
                e.consume();
            }
        });
        track.getChildren()
                .addAll(rail, ticks, groupBackgrounds, features, empty, marker, rangeEditor.handles(), rangeEditor);
        installTrackInput();
        playback.setOnFinished(e -> advance());
        track.widthProperty().addListener((o, a, b) -> revealMarker());
        scroll.viewportBoundsProperty().addListener((o, a, b) -> revealMarker());
        disabledProperty().addListener((o, a, b) -> {
            if (b) stop();
        });
    }

    private void installTrackInput() {
        track.setOnMousePressed(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getTarget() == track) {
                seek(layout.nearest(e.getX() - INSET));
                marker.requestFocus();
            }
        });
        scroll.setOnScroll(e -> {
            double overflow = track.getWidth() - scroll.getViewportBounds().getWidth();
            if (overflow > 0) {
                double delta = e.getDeltaX() == 0 ? e.getDeltaY() : e.getDeltaX();
                scroll.setHvalue(Math.clamp(scroll.getHvalue() - delta / overflow, 0, 1));
                e.consume();
            }
        });
    }

    void update(
            CadDocument document,
            String selection,
            List<Evaluation.Diagnostic> diagnostics,
            boolean unavailable,
            boolean rebuilding,
            boolean valid) {
        boolean changed = !Objects.equals(documentId, document.id())
                || !definitions.equals(document.features())
                || !groups.equals(document.timelineGroups());
        this.unavailable = unavailable;
        this.rebuilding = rebuilding;
        this.failed = !valid && !rebuilding;
        this.selection = selection;
        this.diagnostics = diagnostics;
        if (changed || unavailable || failed || (playing && document.cursor() != playbackPosition)) stop();
        documentId = document.id();
        definitions = document.features();
        groups = document.timelineGroups();
        position = document.cursor();
        if (changed || (rangeEditor.active() && (unavailable || rebuilding))) {
            rangeEditor.clear();
            rebuildTimeline();
        } else {
            updateControls();
            updateDiagnostics(selection, diagnostics);
        }
    }

    private void rebuildTimeline() {
        anchor = -1;
        rangeEnd = -1;
        var editing = rangeEditor.group();
        // Keep the draft visible when editing a rolled group without changing the saved view.
        var visibleGroups = groups;
        if (editing != null && editing.rolled()) {
            visibleGroups = groups.stream()
                    .map(group -> group.id().equals(editing.id()) ? group.withRolled(false) : group)
                    .toList();
        }
        layout = TimelineLayout.of(definitions, visibleGroups, FeatureTimeline::groupLabelWidth);
        rebuildFeatures();
        updateControls();
        updateDiagnostics(selection, diagnostics);
        javafx.application.Platform.runLater(() -> {
            if (!closed) revealMarker();
        });
    }

    private void rebuildFeatures() {
        features.getChildren().clear();
        ticks.getChildren().clear();
        groupBackgrounds.getChildren().clear();
        featureButtons.clear();
        groupButtons.clear();
        groupOffset = groups.isEmpty() ? 0 : GROUP_HEADER_HEIGHT;
        track.setMinHeight(HEIGHT + groupOffset);
        scroll.setPrefHeight(HEIGHT + groupOffset + 16);
        updateTrackWidth(0);
        rail.resizeRelocate(INSET, groupOffset + 46, Math.max(38, layout.width()), 2);
        for (var entry : layout.entries()) {
            var group = entry.group();
            if (group != null) {
                addGroupHeader(entry);
                if (group.rolled()) {
                    addTick((entry.left() + entry.right()) / 2);
                    continue;
                }
                addGroupBackground(entry);
            }
            for (int i = entry.first(); i < entry.end(); i++) {
                addFeatureButton(i);
            }
        }
        // Pane must not resize the explicitly positioned marker or rail to their preferred size.
        for (var node : track.getChildren()) {
            if (node != empty) node.setManaged(false);
        }
        empty.setVisible(definitions.isEmpty());
        if (definitions.isEmpty()) track.setMinWidth(220);
        if (rangeEditor.active()) {
            var preview = rangeEditor.preview();
            var edited = rangeEditor.group();
            preview.setBackground(groupTint(edited.color()));
            groupBackgrounds.getChildren().add(preview);
            rangeEditor.layout(layout, groupOffset + 8, groupButtons.get(edited.id()), groupLabelWidth(edited));
        }
    }

    private void updateTrackWidth(double rightEdge) {
        double width = Math.max(INSET * 2 + layout.width(), rightEdge + INSET);
        track.setMinWidth(width);
        track.setPrefWidth(width);
    }

    private void addGroupBackground(TimelineLayout.Entry entry) {
        var group = entry.group();
        if (rangeEditor.edits(group)) return;
        var tint = new Region();
        tint.setId("timeline-group-members-" + group.id());
        tint.setBackground(groupTint(group.color()));
        tint.setManaged(false);
        tint.resizeRelocate(INSET + entry.left() + 3, groupOffset + 8, entry.right() - entry.left() - 6, 36);
        groupBackgrounds.getChildren().add(tint);
    }

    private void addFeatureButton(int index) {
        var feature = definitions.get(index);
        var button = new Button(name.apply(feature), featureIcon(feature));
        button.setId("history-" + index);
        button.setOnContextMenuRequested(event -> showFeatureMenu(index, button, event));
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (rangeEditor.active() || event.getButton() != MouseButton.PRIMARY || !event.isShiftDown()) return;
            stop();
            if (anchor < 0) anchor = index;
            rangeEnd = index;
            updateRangeSelection();
            event.consume();
        });
        button.setOnAction(e -> {
            if (rangeEditor.active()) return;
            stop();
            anchor = index;
            rangeEnd = -1;
            updateRangeSelection();
            select.accept(feature.id());
        });
        double center = (layout.coordinate(index) + layout.coordinate(index + 1)) / 2;
        button.resizeRelocate(INSET + center - 16, groupOffset + 10, 32, 32);
        if (opensEditorOnDoubleClick(feature)) {
            button.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == 2
                        && !event.isShiftDown()
                        && !rangeEditor.active()
                        && !rebuilding) {
                    editSelectedFeature.run();
                    event.consume();
                }
            });
        }
        button.setMinSize(32, 32);
        button.setMaxSize(32, 32);
        button.setManaged(false);
        featureButtons.put(index, button);
        features.getChildren().add(button);
        addTick(center);
    }

    private void showFeatureMenu(int index, Button button, ContextMenuEvent event) {
        event.consume();
        if (rangeEditor.active()) return;
        stop();
        var remove = new MenuItem(translations.translate("timeline.deleteFeature"));
        remove.setDisable(unavailable || rebuilding || index >= position);
        remove.setOnAction(action -> delete.accept(index, index + 1));
        var after = new MenuItem(translations.translate("timeline.deleteAfter"));
        after.setDisable(unavailable || rebuilding || index + 1 == definitions.size());
        after.setOnAction(action -> delete.accept(index + 1, definitions.size()));
        int start = Math.min(anchor, rangeEnd);
        int end = Math.max(anchor, rangeEnd);
        boolean selected = rangeEnd >= 0 && index >= start && index <= end;
        var create = groupAction(
                TimelineGroupDialog.Edit.CREATE.label(translations),
                () -> showGroupDialog(
                        TimelineGroupDialog.Edit.CREATE, null, selected ? start : index, selected ? end : index));
        create.setId("timeline-group-create");
        new ContextMenu(create, new SeparatorMenuItem(), remove, after)
                .show(button, event.getScreenX(), event.getScreenY());
    }

    private void addTick(double center) {
        var tick = new Region();
        tick.getStyleClass().add("timeline-tick");
        tick.setManaged(false);
        tick.resizeRelocate(INSET + center - 1, groupOffset + 42, 2, 6);
        ticks.getChildren().add(tick);
    }

    private void updateRangeSelection() {
        int first = Math.min(anchor, rangeEnd);
        int last = Math.max(anchor, rangeEnd);
        featureButtons.forEach((index, button) ->
                button.pseudoClassStateChanged(RANGE_SELECTED, rangeEnd >= 0 && index >= first && index <= last));
    }

    private void addGroupHeader(TimelineLayout.Entry entry) {
        var group = entry.group();
        var arrow = group.rolled()
                ? path("M2 1L7 5L2 9Z", "timeline-group-arrow")
                : path("M1 2L5 7L9 2Z", "timeline-group-arrow");
        var graphic = new HBox(6, arrow, TimelineGroupDialog.swatch(group.color()));
        graphic.setAlignment(Pos.CENTER_LEFT);
        var button = new Button(group.name(), graphic);
        button.setId("timeline-group-" + group.id());
        button.getStyleClass().add("timeline-group");
        button.setFont(GROUP_FONT);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setMouseTransparent(rangeEditor.edits(group));
        button.setFocusTraversable(!rangeEditor.edits(group));
        button.setManaged(false);
        button.resizeRelocate(
                INSET + entry.left() + 3,
                group.rolled() ? groupOffset + 10 : 2,
                entry.right() - entry.left() - 6,
                group.rolled() ? 32 : 20);
        Runnable toggle =
                () -> groupEdit.accept(session -> session.setTimelineGroupRolled(group.id(), !group.rolled()));
        button.setOnAction(event -> {
            stop();
            toggle.run();
        });
        button.setOnContextMenuRequested(event -> {
            stop();
            var disclosure = groupAction(
                    translations.translate(group.rolled() ? "timeline.group.unroll" : "timeline.group.roll"), toggle);
            disclosure.setId("timeline-group-toggle");
            var rename = groupDialogAction(TimelineGroupDialog.Edit.RENAME, entry);
            rename.setId("timeline-group-rename");
            var color = groupDialogAction(TimelineGroupDialog.Edit.COLOR, entry);
            color.setId("timeline-group-change-color");
            var range = groupAction(translations.translate("timeline.group.editRange"), () -> beginRangeEdit(entry));
            range.setId("timeline-group-edit-range");
            var ungroup = groupAction(
                    translations.translate("timeline.group.ungroup"),
                    () -> groupEdit.accept(session -> session.ungroupTimeline(group.id())));
            ungroup.setId("timeline-group-ungroup");
            new ContextMenu(disclosure, rename, color, range, new SeparatorMenuItem(), ungroup)
                    .show(button, event.getScreenX(), event.getScreenY());
            event.consume();
        });
        groupButtons.put(group.id(), button);
        features.getChildren().add(button);
    }

    private void beginRangeEdit(TimelineLayout.Entry entry) {
        stop();
        rangeEditor.begin(entry);
        rebuildTimeline();
    }

    private void finishRangeEdit(TimelineRangeEditor.Range range) {
        rangeEditor.clear();
        rebuildTimeline();
        if (range == null) return;
        String firstId = definitions.get(range.first()).id();
        String lastId = definitions.get(range.end() - 1).id();
        groupEdit.accept(session -> session.updateTimelineGroup(range.group().withRange(firstId, lastId)));
    }

    private MenuItem groupAction(String label, Runnable action) {
        var item = new MenuItem(label);
        item.setDisable(unavailable || rebuilding);
        item.setOnAction(event -> action.run());
        return item;
    }

    private MenuItem groupDialogAction(TimelineGroupDialog.Edit edit, TimelineLayout.Entry entry) {
        return groupAction(
                edit.label(translations), () -> showGroupDialog(edit, entry.group(), entry.first(), entry.end() - 1));
    }

    private void showGroupDialog(TimelineGroupDialog.Edit edit, TimelineGroup group, int first, int last) {
        var initial = new TimelineGroupDialog.Values(
                group == null ? "" : group.name(),
                group == null ? TimelineGroup.Color.GRAY : group.color(),
                first,
                last);
        TimelineGroupDialog.show(
                        getScene().getWindow(), translations, edit, initial, layout, group == null ? null : group.id())
                .ifPresent(values -> {
                    String firstId = definitions.get(values.first()).id();
                    String lastId = definitions.get(values.last()).id();
                    if (group == null) {
                        groupEdit.accept(
                                session -> session.createTimelineGroup(values.name(), values.color(), firstId, lastId));
                    } else {
                        groupEdit.accept(session -> session.updateTimelineGroup(new TimelineGroup(
                                group.id(), values.name(), values.color(), firstId, lastId, group.rolled())));
                    }
                });
    }

    private Button transport(String id, String shape, Runnable action) {
        var button = new Button();
        button.setId(id);
        button.getStyleClass().add("timeline-transport");
        button.setGraphic(path(shape, "timeline-transport-icon"));
        button.setAccessibleText(translations.translate("help." + id));
        UiHelp.install(button, translations);
        button.setOnAction(e -> action.run());
        return button;
    }

    private void seek(int target) {
        stop();
        request(target);
        revealMarker();
    }

    private void request(int target) {
        if (unavailable || rangeEditor.active() || closed || isDisabled()) return;
        int bounded = Math.clamp(target, 0, definitions.size());
        if (bounded == position) return;
        playbackPosition = bounded;
        log.debug("Moving history cursor from {} to {}", position, bounded);
        moveCursor.accept(bounded);
    }

    private void togglePlayback() {
        if (playing) {
            stop();
            return;
        }
        if (unavailable || failed || definitions.isEmpty()) return;
        playing = true;
        playbackPosition = position;
        showPlaybackState();
        log.info("Playing design history ({} operations)", definitions.size());
        if (position == definitions.size()) request(0);
        playback.playFromStart();
    }

    private void advance() {
        if (!playing || closed) return;
        if (unavailable || failed || isDisabled()) {
            stop();
            return;
        }
        if (!rebuilding) {
            if (position == definitions.size()) {
                stop();
                return;
            }
            request(layout.step(position, 1));
            revealMarker();
        }
        if (playing) playback.playFromStart();
    }

    void stop() {
        playback.stop();
        if (!playing) return;
        playing = false;
        showPlaybackState();
        log.debug("Stopped history playback at {}", position);
    }

    private void showPlaybackState() {
        play.setGraphic(path(playing ? "M4 3H8V17H4Z M12 3H16V17H12Z" : "M5 3L17 10L5 17Z", "timeline-transport-icon"));
        String text = translations.translate(playing ? "help.timeline-pause" : "help.timeline-play");
        play.setAccessibleText(text);
        UiHelp.describe(play, text);
        play.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("playing"), playing);
    }

    private void revealMarker() {
        if (rangeEditor.active()) return;
        if (position == 0 || position == definitions.size()) {
            scroll.setHvalue(position == 0 ? 0 : 1);
            return;
        }
        revealCoordinate(INSET + layout.coordinate(position));
    }

    private void revealCoordinate(double x) {
        double viewport = scroll.getViewportBounds().getWidth();
        double overflow = track.getWidth() - viewport;
        if (overflow <= 0) return;
        double left = scroll.getHvalue() * overflow;
        if (x < left + 12) scroll.setHvalue(Math.max(0, (x - 12) / overflow));
        else if (x > left + viewport - 12) {
            scroll.setHvalue(Math.min(1, (x - viewport + 12) / overflow));
        }
    }

    @Override
    public void close() {
        closed = true;
        stop();
    }

    private void updateControls() {
        count.setText(position + " / " + definitions.size());
        marker.resizeRelocate(INSET + layout.coordinate(position) - 7, groupOffset + 3, 14, 48);
        marker.setAccessibleHelp(translations.translate("timeline.markerPosition", position, definitions.size())
                + " "
                + translations.translate("help.history-cursor"));
        boolean navigationDisabled = unavailable || rangeEditor.active();
        marker.setDisable(navigationDisabled || definitions.isEmpty());
        first.setDisable(navigationDisabled || position == 0);
        previous.setDisable(navigationDisabled || position == 0);
        next.setDisable(navigationDisabled || position == definitions.size());
        last.setDisable(navigationDisabled || position == definitions.size());
        play.setDisable(navigationDisabled || definitions.isEmpty() || failed);
    }

    private void updateDiagnostics(String selection, List<Evaluation.Diagnostic> diagnostics) {
        var errors = new HashMap<String, Evaluation.Diagnostic>();
        for (var diagnostic : diagnostics) {
            if (diagnostic.state() == Evaluation.State.FAILED || diagnostic.state() == Evaluation.State.BLOCKED) {
                errors.putIfAbsent(diagnostic.featureId(), diagnostic);
            }
        }
        featureButtons.forEach((i, button) -> {
            var feature = definitions.get(i);
            String displayName = name.apply(feature);
            button.setText(displayName);
            button.setAccessibleText((i + 1) + ". " + displayName);
            button.getStyleClass()
                    .setAll("button", "timeline-feature", i < position ? "history-active" : "history-future");
            if (feature.id().equals(selection)) button.getStyleClass().add("history-selected");
            var diagnostic = errors.get(feature.id());
            // Diagnostics belong to the evaluated prefix, never to rolled-back future operations.
            boolean broken = i < position && !rebuilding && diagnostic != null;
            if (broken) button.getStyleClass().add("history-error");
            String description = (i + 1)
                    + " · "
                    + displayName
                    + "\n"
                    + translations.translate(i < position ? "timeline.evaluated" : "timeline.rolledBack")
                    + (broken ? "\n" + diagnostic.message() : "")
                    + "\n"
                    + translations.translate("help.history-feature");
            UiHelp.describe(button, description);
            button.setDisable(unavailable);
        });
        for (var entry : layout.entries()) {
            if (entry.group() != null) updateGroupHeader(entry, errors);
        }
    }

    private void updateGroupHeader(TimelineLayout.Entry entry, Map<String, Evaluation.Diagnostic> errors) {
        var group = entry.group();
        var button = groupButtons.get(group.id());
        String action = translations.translate(group.rolled() ? "timeline.group.unroll" : "timeline.group.roll");
        String description = translations.translate(
                "timeline.group.description",
                group.name(),
                TimelineGroupDialog.colorName(translations, group.color()),
                action);
        var diagnostic =
                definitions.subList(entry.first(), Math.max(entry.first(), Math.min(position, entry.end()))).stream()
                        .map(feature -> errors.get(feature.id()))
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);
        boolean broken = !rebuilding && diagnostic != null;
        button.getStyleClass().setAll("button", "timeline-group");
        if (entry.first() >= position) button.getStyleClass().add("history-future");
        if (broken) button.getStyleClass().add("history-error");
        button.setAccessibleText(description);
        UiHelp.describe(button, broken ? description + "\n" + diagnostic.message() : description);
        button.setDisable(unavailable || rebuilding || (rangeEditor.active() && !rangeEditor.edits(group)));
    }
}
