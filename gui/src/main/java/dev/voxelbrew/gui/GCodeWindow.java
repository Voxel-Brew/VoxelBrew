package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.gui.gcode.GCodeEditor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToolBar;
import javafx.scene.layout.BorderPane;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import lombok.extern.slf4j.Slf4j;

@Slf4j
final class GCodeWindow extends Stage {
    private final GCodeEditor editor = new GCodeEditor();
    private final Label status = new Label();

    GCodeWindow(Window owner, TranslationService translations, boolean dark) {
        initOwner(owner);
        setTitle(translations.translate("gcode.editor"));
        var chooser = new FileChooser();
        chooser.setTitle(translations.translate("gcode.open"));
        chooser.getExtensionFilters()
                .addAll(
                        new FileChooser.ExtensionFilter(
                                translations.translate("gcode.files"), "*.gcode", "*.gco", "*.gc"),
                        new FileChooser.ExtensionFilter(translations.translate("gcode.allFiles"), "*"));

        var open = new Button(translations.translate("action.open"));
        open.setOnAction(event -> {
            var file = chooser.showOpenDialog(this);
            if (file == null) return;
            var loading = editor.load(file.toPath());
            status.setText(translations.translate("gcode.loading", file.getName()));
            loading.whenComplete((ignored, failure) -> {
                if (failure == null) {
                    status.setText(file.getName());
                } else if (failure instanceof CancellationException) {
                    status.setText("");
                } else {
                    log.warn("Cannot open G-code file {}", file, failure);
                    status.setText(translations.translate("gcode.loadFailed", file.getName()));
                }
            });
        });
        var sample = new Button(translations.translate("gcode.sample"));
        sample.setOnAction(event -> showSample(translations));
        var readOnly = new CheckBox(translations.translate("gcode.readOnly"));
        readOnly.selectedProperty().addListener((observable, before, selected) -> editor.setEditable(!selected));

        var root = new BorderPane(editor, new ToolBar(open, sample, readOnly, status), null, null, null);
        root.setId("gcode-window");
        root.getStylesheets()
                .add(Objects.requireNonNull(getClass().getResource("workbench.css"))
                        .toExternalForm());
        setScene(new Scene(root, 820, 560));
        setDark(dark);
        setOnHidden(event -> editor.close());
        showSample(translations);
    }

    void setDark(boolean dark) {
        var classes = getScene().getRoot().getStyleClass();
        classes.removeAll("light", "dark");
        classes.add(dark ? "dark" : "light");
    }

    private void showSample(TranslationService translations) {
        try (var sample = Objects.requireNonNull(getClass().getResourceAsStream("gcode/example.gcode"))) {
            editor.setText(new String(sample.readAllBytes(), StandardCharsets.UTF_8));
            status.setText("");
        } catch (IOException failure) {
            log.warn("Cannot read bundled G-code sample", failure);
            status.setText(translations.translate("gcode.sampleFailed"));
        }
    }
}
