package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.userconfig.UserConfigService;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.robot.Robot;
import javafx.stage.Popup;
import javafx.stage.Screen;

/** Search and pin the commands supplied by the active workspace. */
final class CommandToolbox {
    static void show(
            Parent owner,
            TranslationService text,
            UserConfigService configuration,
            String context,
            List<QuickMenu.Action> commands) {
        var actions = new LinkedHashMap<String, QuickMenu.Action>();
        commands.forEach(action -> actions.putIfAbsent(action.id(), action));
        String preference = "shortcuts.pinned." + context;
        var pins = new TreeSet<>(Arrays.asList(
                configuration.readUserConfig(preference).orElse("").split(",")));
        pins.remove("");

        var popup = new Popup();
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        popup.setConsumeAutoHidingEvents(true);
        var query = new TextField();
        query.setId("command-search-query");
        query.setPromptText(text.translate("toolbox.search"));
        query.setAccessibleText(query.getPromptText());
        var results = new ListView<QuickMenu.Action>();
        results.setId("command-search-results");
        results.setPrefSize(350, 240);
        results.setPlaceholder(new Label(text.translate("toolbox.empty")));
        Runnable refresh = () -> {
            var selected = results.getSelectionModel().getSelectedItem();
            var matches = filter(List.copyOf(actions.values()), pins, query.getText());
            results.getItems().setAll(matches);
            if (selected != null && matches.contains(selected)) {
                results.getSelectionModel().select(selected);
            } else {
                results.getSelectionModel().selectFirst();
            }
        };
        results.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(QuickMenu.Action action, boolean empty) {
                super.updateItem(action, empty);
                setGraphic(empty || action == null ? null : row(action));
            }

            private HBox row(QuickMenu.Action action) {
                var name = new Label(action.label());
                name.setMaxWidth(Double.MAX_VALUE);
                name.disableProperty().bind(action.disabled());
                HBox.setHgrow(name, Priority.ALWAYS);
                var keys = new Label(KeyboardShortcuts.display(action.id()).orElse(""));
                var pin = new Button(pins.contains(action.id()) ? "★" : "☆");
                pin.setId("command-pin-" + action.id());
                pin.setAccessibleText(text.translate(pins.contains(action.id()) ? "toolbox.unpin" : "toolbox.pin"));
                pin.setOnAction(event -> {
                    if (!pins.add(action.id())) pins.remove(action.id());
                    configuration.saveUserConfig(preference, String.join(",", pins));
                    refresh.run();
                    results.refresh();
                    query.requestFocus();
                });
                var row = new HBox(10, name, keys, pin);
                row.setAlignment(Pos.CENTER_LEFT);
                return row;
            }
        });
        Runnable invoke = () -> {
            var action = results.getSelectionModel().getSelectedItem();
            if (action == null || action.disabled().get()) return;
            popup.hide();
            action.invoke().run();
        };
        results.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) invoke.run();
        });
        query.textProperty().addListener((observable, before, after) -> refresh.run());
        refresh.run();

        var root = new VBox(8, query, results);
        root.setId("command-toolbox");
        root.getStyleClass().addAll("root", "quick-menu", owner.getStyleClass().contains("dark") ? "dark" : "light");
        root.getStylesheets().setAll(owner.getStylesheets());
        root.setPadding(new Insets(10));
        root.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            switch (event.getCode()) {
                case UP, DOWN -> {
                    var selection = results.getSelectionModel();
                    if (event.getCode() == KeyCode.UP) selection.selectPrevious();
                    else selection.selectNext();
                    if (selection.getSelectedIndex() >= 0) results.scrollTo(selection.getSelectedIndex());
                }
                case ENTER -> {
                    if (event.getTarget() instanceof Button) return;
                    invoke.run();
                }
                case ESCAPE -> popup.hide();
                default -> {
                    return;
                }
            }
            event.consume();
        });
        // The key press that opens the popup may still produce a typed event.
        var openingKey = new javafx.event.EventHandler<KeyEvent>() {
            @Override
            public void handle(KeyEvent event) {
                if (event.getEventType() == KeyEvent.KEY_TYPED) event.consume();
                root.removeEventFilter(KeyEvent.KEY_PRESSED, this);
                root.removeEventFilter(KeyEvent.KEY_TYPED, this);
            }
        };
        root.addEventFilter(KeyEvent.KEY_PRESSED, openingKey);
        root.addEventFilter(KeyEvent.KEY_TYPED, openingKey);
        var cursor = new Robot().getMousePosition();
        var screen = Screen.getScreensForRectangle(cursor.getX(), cursor.getY(), 1, 1).stream()
                .findFirst()
                .orElse(Screen.getPrimary())
                .getVisualBounds();
        popup.getContent().add(root);
        popup.show(
                owner,
                Math.min(cursor.getX(), screen.getMaxX() - 370),
                Math.min(cursor.getY(), screen.getMaxY() - 305));
        query.requestFocus();
        javafx.application.Platform.runLater(() -> {
            if (popup.isShowing()) query.requestFocus();
        });
    }

    static List<QuickMenu.Action> filter(List<QuickMenu.Action> actions, Set<String> pins, String query) {
        String[] words = query.strip().toLowerCase(Locale.ROOT).split("\\s+");
        return actions.stream()
                .filter(action -> {
                    String label = action.label().toLowerCase(Locale.ROOT);
                    return Arrays.stream(words).allMatch(label::contains);
                })
                .sorted(Comparator.comparing(action -> !pins.contains(action.id())))
                .toList();
    }

    private CommandToolbox() {}
}
