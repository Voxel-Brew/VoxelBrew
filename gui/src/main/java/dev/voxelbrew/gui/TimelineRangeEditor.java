package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.TimelineGroup;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** An inline range draft with handles at the inclusive start and exclusive end. */
final class TimelineRangeEditor extends VBox {
    static final double ACTIONS_HEIGHT = 50;
    private static final double HANDLE_WIDTH = 12;
    private static final double ACTIONS_GAP = 4;

    private final TranslationService translations;
    private final double inset;
    private final DoubleConsumer reveal;
    private final ScrollPane scroll;
    private final Pane handles = new Pane();
    private final Region preview = new Region();
    private final Label error = new Label();
    private final Button apply;
    private final Button startHandle;
    private final Button endHandle;
    private TimelineGroup group;
    private TimelineLayout layout;
    private Button groupLabel;
    private int first;
    private int end;
    private double memberY;
    private double minimumLabelWidth;

    record Range(TimelineGroup group, int first, int end) {}

    TimelineRangeEditor(
            TranslationService translations,
            double inset,
            ScrollPane scroll,
            DoubleConsumer reveal,
            Consumer<Range> finish) {
        super(4);
        this.translations = translations;
        this.inset = inset;
        this.reveal = reveal;
        this.scroll = scroll;
        setAlignment(Pos.TOP_RIGHT);
        setManaged(false);
        scroll.hvalueProperty().addListener((observable, before, after) -> positionActions());
        scroll.viewportBoundsProperty().addListener((observable, before, after) -> positionActions());
        preview.setManaged(false);
        preview.setMouseTransparent(true);
        preview.getStyleClass().add("timeline-range-preview");
        handles.setPickOnBounds(false);
        startHandle = handle("first", true);
        endHandle = handle("last", false);
        handles.getChildren().addAll(startHandle, endHandle);
        apply = new Button(translations.translate("dialog.apply"));
        apply.setId("timeline-range-apply");
        apply.setOnAction(event -> finish.accept(new Range(group, first, end)));
        var cancel = new Button(translations.translate("action.cancel"));
        cancel.setId("timeline-range-cancel");
        cancel.setOnAction(event -> finish.accept(null));
        var buttons = new HBox(4, apply, cancel);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        error.getStyleClass().add("error");
        error.setMaxWidth(210);
        error.textProperty().addListener((observable, before, after) -> UiHelp.describe(error, after));
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        getChildren().addAll(buttons, error);
        clear();
    }

    Pane handles() {
        return handles;
    }

    Region preview() {
        return preview;
    }

    TimelineGroup group() {
        return group;
    }

    boolean active() {
        return group != null;
    }

    boolean edits(TimelineGroup candidate) {
        return active() && group.id().equals(candidate.id());
    }

    void begin(TimelineLayout.Entry entry) {
        group = entry.group();
        first = entry.first();
        end = entry.end();
        setVisible(true);
        handles.setVisible(true);
        preview.setVisible(true);
    }

    void layout(TimelineLayout mapping, double y, Button label, double labelWidth) {
        layout = mapping;
        memberY = y;
        groupLabel = label;
        minimumLabelWidth = labelWidth;
        updatePreview();
        startHandle.requestFocus();
    }

    void clear() {
        group = null;
        layout = null;
        groupLabel = null;
        setVisible(false);
        handles.setVisible(false);
        preview.setVisible(false);
        error.setText("");
    }

    private Button handle(String name, boolean start) {
        var button = new Button();
        button.setId("timeline-range-" + name);
        button.getStyleClass().add("timeline-range-handle");
        button.setCursor(Cursor.H_RESIZE);
        button.setManaged(false);
        button.setAccessibleText(translations.translate("timeline.group." + name));
        button.setOnMouseDragged(event -> {
            if (!event.isPrimaryButtonDown()) return;
            double x =
                    handles.sceneToLocal(event.getSceneX(), event.getSceneY()).getX();
            move(start, layout.nearest(x - inset));
            event.consume();
        });
        button.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            int direction = switch (event.getCode()) {
                case LEFT -> -1;
                case RIGHT -> 1;
                default -> 0;
            };
            if (direction == 0) return;
            move(start, layout.step(start ? first : end, direction));
            event.consume();
        });
        return button;
    }

    private void move(boolean start, int position) {
        if (start) {
            first = Math.min(position, layout.step(end, -1));
        } else {
            end = Math.max(position, layout.step(first, 1));
        }
        updatePreview();
        reveal.accept(inset + layout.coordinate(start ? first : end));
    }

    private void updatePreview() {
        double left = inset + layout.coordinate(first);
        double right = inset + layout.coordinate(end);
        startHandle.resizeRelocate(left - HANDLE_WIDTH / 2, memberY + 7, HANDLE_WIDTH, 22);
        endHandle.resizeRelocate(right - HANDLE_WIDTH / 2, memberY + 7, HANDLE_WIDTH, 22);
        preview.resizeRelocate(left + 3, memberY, right - left - 6, 36);
        groupLabel.resizeRelocate(left + 3, 2, Math.max(right - left, minimumLabelWidth) - 6, 20);
        boolean overlap = layout.overlaps(group.id(), first, end);
        error.setText(overlap ? translations.translate("timeline.group.overlap") : "");
        apply.setDisable(overlap);
        positionActions();
    }

    private void positionActions() {
        if (layout == null) return;
        double viewportWidth = scroll.getViewportBounds().getWidth();
        if (viewportWidth <= 0) return;
        double overflow = Math.max(0, scroll.getContent().getLayoutBounds().getWidth() - viewportWidth);
        double viewportLeft = scroll.getHvalue() * overflow;
        double width = Math.min(prefWidth(-1), Math.max(1, viewportWidth - 2 * ACTIONS_GAP));
        double left = viewportLeft + ACTIONS_GAP;
        double right = Math.max(left, viewportLeft + viewportWidth - width - ACTIONS_GAP);
        double groupRight = inset + layout.coordinate(end) - 3;
        resizeRelocate(Math.clamp(groupRight - width, left, right), memberY + 44, width, prefHeight(width));
    }
}
