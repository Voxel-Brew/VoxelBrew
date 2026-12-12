package dev.voxelbrew.gui.gcode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.beans.property.BooleanProperty;
import javafx.concurrent.Task;
import javafx.scene.layout.BorderPane;
import javafx.util.Duration;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.Paragraph;
import org.fxmisc.richtext.model.StyleSpans;
import org.reactfx.Subscription;

/** Virtualized G-code editor. Construct, access, and close it on the JavaFX Application Thread. */
@Slf4j
public final class GCodeEditor extends BorderPane implements AutoCloseable {
    private final CodeArea area = new CodeArea();
    private final VirtualizedScrollPane<CodeArea> scrollPane = new VirtualizedScrollPane<>(area);
    private final PauseTransition debounce = new PauseTransition(Duration.millis(75));
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("gcode-editor").factory());
    private final Map<Integer, Paragraph<Collection<String>, String, Collection<String>>> styled = new HashMap<>();
    private final GCodeSyntaxHighlighter highlighter;
    private final Subscription changes;
    private Task<List<StyledLine>> highlighting;
    private FileLoad loading;
    private boolean closed;

    private record Line(int index, Paragraph<Collection<String>, String, Collection<String>> paragraph, String text) {}

    private record StyledLine(Line line, StyleSpans<Collection<String>> spans) {}

    private record FileLoad(Task<String> task, CompletableFuture<Void> completion) {}

    public GCodeEditor() {
        this(GCodeCommandRegistry.defaults());
    }

    public GCodeEditor(@NonNull GCodeCommandRegistry registry) {
        highlighter = new GCodeSyntaxHighlighter(new GCodeLexer(registry));
        getStyleClass().add("gcode-editor");
        getStylesheets()
                .add(Objects.requireNonNull(getClass().getResource("gcode-editor.css"))
                        .toExternalForm());
        area.setId("gcode-text");
        area.setParagraphGraphicFactory(LineNumberFactory.get(area));
        area.setUseInitialStyleForInsertion(true);
        area.setLineHighlighterOn(true);
        area.setWrapText(false);
        setCenter(scrollPane);

        debounce.setOnFinished(event -> highlightVisible());
        changes = Subscription.multi(
                area.plainTextChanges().subscribe(change -> {
                    cancelLoad();
                    debounce.playFromStart();
                }),
                area.viewportDirtyEvents().subscribe(event -> debounce.playFromStart()),
                area.getVisibleParagraphs().observeQuasiChanges(change -> debounce.playFromStart()));
    }

    /** Replaces the document and starts a fresh undo history. */
    public void setText(@NonNull String text) {
        cancelLoad();
        area.replaceText(text);
        area.moveTo(0);
        area.showParagraphAtTop(0);
        area.getUndoManager().forgetHistory();
        area.getUndoManager().mark();
    }

    public String getText() {
        return area.getText();
    }

    public void setEditable(boolean editable) {
        area.setEditable(editable);
    }

    public boolean isEditable() {
        return area.isEditable();
    }

    public BooleanProperty editableProperty() {
        return area.editableProperty();
    }

    public void setFontSize(double pixels) {
        if (!Double.isFinite(pixels) || pixels <= 0) throw new IllegalArgumentException("Invalid font size");
        area.setStyle("-fx-font-size: " + pixels + "px;");
    }

    public void undo() {
        if (isEditable()) area.undo();
    }

    public void redo() {
        if (isEditable()) area.redo();
    }

    public void copy() {
        area.copy();
    }

    public void paste() {
        if (isEditable()) area.paste();
    }

    /**
     * Reads UTF-8 off the application thread and installs the document on success.
     * Editing, replacing the document, closing the editor, or starting another load cancels the pending load.
     */
    public CompletableFuture<Void> load(@NonNull Path path) {
        if (closed) throw new IllegalStateException("G-code editor is closed");
        cancelLoad();
        var completion = new CompletableFuture<Void>();
        Task<String> task = new Task<>() {
            @Override
            protected String call() throws IOException {
                try (var reader = Files.newBufferedReader(path)) {
                    var text = new StringBuilder();
                    var buffer = new char[32 * 1024];
                    int count;
                    while (!isCancelled() && (count = reader.read(buffer)) != -1) text.append(buffer, 0, count);
                    return isCancelled() ? null : text.toString();
                }
            }
        };
        var load = new FileLoad(task, completion);
        task.setOnSucceeded(event -> {
            if (loading != load) return;
            loading = null;
            if (completion.isCancelled()) return;
            setText(task.getValue());
            completion.complete(null);
        });
        task.setOnFailed(event -> {
            if (loading == load) loading = null;
            completion.completeExceptionally(task.getException());
        });
        task.setOnCancelled(event -> {
            if (loading == load) loading = null;
            completion.cancel(false);
        });
        completion.whenComplete((ignored, failure) -> {
            if (completion.isCancelled()) task.cancel();
        });
        loading = load;
        worker.execute(task);
        return completion;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        changes.unsubscribe();
        debounce.stop();
        cancelLoad();
        if (highlighting != null) {
            highlighting.cancel();
            highlighting = null;
        }
        worker.shutdownNow();
        styled.clear();
        area.setLineHighlighterOn(false);
        setCenter(null);
        scrollPane.removeContent();
        area.dispose();
    }

    private void cancelLoad() {
        if (loading == null) return;
        var load = loading;
        loading = null;
        load.completion().cancel(false);
    }

    private void highlightVisible() {
        if (closed || highlighting != null) return;
        int count = area.getVisibleParagraphs().size();
        if (count == 0) return;
        int first = area.visibleParToAllParIndex(0);
        if (first < 0) return;
        int end = Math.min(first + count, area.getParagraphs().size());
        styled.keySet().removeIf(index -> index < first || index >= end);
        var lines = new ArrayList<Line>(end - first);
        for (int index = first; index < end; index++) {
            var paragraph = area.getParagraph(index);
            if (paragraph.length() > 0 && styled.get(index) != paragraph) {
                lines.add(new Line(index, paragraph, paragraph.getText()));
            }
        }
        if (lines.isEmpty()) return;
        Task<List<StyledLine>> task = new Task<>() {
            @Override
            protected List<StyledLine> call() {
                var results = new ArrayList<StyledLine>(lines.size());
                for (var line : lines) {
                    if (isCancelled()) break;
                    results.add(new StyledLine(line, highlighter.highlight(line.text())));
                }
                return results;
            }
        };
        task.setOnSucceeded(event -> {
            highlighting = null;
            if (closed) return;
            applyStyles(task.getValue());
            if (debounce.getStatus() != Animation.Status.RUNNING) debounce.playFromStart();
        });
        task.setOnFailed(event -> {
            log.warn("Cannot highlight G-code", task.getException());
            highlighting = null;
        });
        highlighting = task;
        worker.execute(task);
    }

    private void applyStyles(List<StyledLine> results) {
        for (var result : results) {
            var line = result.line();
            int index = line.index();
            // The immutable paragraph instance guards against edits, replacements, and shifted lines.
            if (index >= area.getParagraphs().size() || area.getParagraph(index) != line.paragraph()) continue;
            if (!result.spans().equals(line.paragraph().getStyleSpans())) area.setStyleSpans(index, 0, result.spans());
            styled.put(index, area.getParagraph(index));
        }
    }
}
