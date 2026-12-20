package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.userconfig.UserConfigService;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

final class McpDialog {
    static void show(Window owner, McpServerHost server, UserConfigService store, TranslationService text) {
        var dialog = new Dialog<Void>();
        dialog.getDialogPane().setPrefWidth(600);
        dialog.setTitle(text.tryTranslate("mcp.title").orElseThrow());
        var auto = new CheckBox(text.tryTranslate("mcp.autoStart").orElseThrow());
        var port = new TextField("0");
        var connections = new TextField("4");
        var idle = new TextField("30");
        var history = new TextField("100");
        var endpoint = new TextField(server.endpoint());
        endpoint.setEditable(false);
        var token = new RevealPasswordField("mcp-token", server.credential(), false, text);
        var status = new Label();
        status.setWrapText(true);
        var activity = new TextArea(
                server.activity().stream().map(Object::toString).collect(java.util.stream.Collectors.joining("\n")));
        activity.visibleProperty().bind(activity.textProperty().isNotEmpty());
        activity.managedProperty().bind(activity.visibleProperty());
        activity.setEditable(false);
        activity.setPrefRowCount(3);
        try {
            var settings = McpSettings.load(store);
            auto.setSelected(settings.autoStart());
            port.setText(Integer.toString(settings.port()));
            connections.setText(Integer.toString(settings.maxConnections()));
            idle.setText(Integer.toString(settings.idleTimeoutMinutes()));
            history.setText(Integer.toString(settings.activityHistorySize()));
        } catch (Exception failure) {
            status.setText(failure.getMessage());
        }
        var apply = new ButtonType(text.tryTranslate("mcp.apply").orElseThrow(), ButtonBar.ButtonData.APPLY);
        dialog.getDialogPane().getButtonTypes().setAll(apply, ButtonType.CLOSE);
        var start = (Button) dialog.getDialogPane().lookupButton(apply);
        start.setId("mcp-start");
        start.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            try {
                var settings = new McpSettings(
                        auto.isSelected(),
                        Integer.parseInt(port.getText()),
                        Integer.parseInt(connections.getText()),
                        Integer.parseInt(idle.getText()),
                        Integer.parseInt(history.getText()));
                settings.save(store);
                server.start(settings);
                status.setText("");
            } catch (Exception failure) {
                status.setText(failure.getMessage());
            } finally {
                endpoint.setText(server.endpoint());
            }
        });
        var stop = new Button(text.translate("mcp.stop"));
        stop.setId("mcp-stop");
        stop.setOnAction(event -> {
            server.close();
            endpoint.clear();
            status.setText("");
        });
        var copy = new Button(text.translate("mcp.copy"));
        copy.setOnAction(event -> copyToClipboard("{\"url\":\"" + server.endpoint()
                + "\",\"headers\":{\"Authorization\":\"Bearer " + server.credential() + "\"}}"));
        var rotate = new Button(text.translate("mcp.rotate"));
        rotate.setOnAction(event -> {
            server.regenerateToken();
            token.setText(server.credential());
            endpoint.clear();
            status.setText("");
        });
        copy.disableProperty().bind(endpoint.textProperty().isEmpty());
        var configuring = new SimpleBooleanProperty();
        var setupClient = new MenuButton(text.translate("mcp.setupClient"));
        var copyClient = new MenuButton(text.translate("mcp.copyClient"));
        setupClient.setId("mcp-client-setup");
        copyClient.setId("mcp-client-copy");
        setupClient.disableProperty().bind(endpoint.textProperty().isEmpty().or(configuring));
        copyClient.disableProperty().bind(endpoint.textProperty().isEmpty());
        start.disableProperty().bind(configuring);
        stop.disableProperty().bind(endpoint.textProperty().isEmpty().or(configuring));
        rotate.disableProperty().bind(configuring);
        for (var client : McpClientSetup.Client.values()) {
            var setupItem = new MenuItem(client.label());
            setupItem.setOnAction(event -> {
                if (client == McpClientSetup.Client.VS_CODE
                        && !confirmVsCodeToken(dialog.getDialogPane().getScene().getWindow(), text)) return;
                String url = endpoint.getText();
                String credential = server.credential();
                var task = new Task<Boolean>() {
                    @Override
                    protected Boolean call() throws java.io.IOException {
                        return McpClientSetup.forCurrentUser()
                                .configure(client, url, credential)
                                .isPresent();
                    }
                };
                task.setOnSucceeded(done -> {
                    status.setText(text.translate(task.getValue() ? "mcp.clientSaved" : "mcp.clientNotFound"));
                    configuring.set(false);
                });
                task.setOnFailed(done -> {
                    status.setText(text.translate("mcp.clientNotSaved"));
                    configuring.set(false);
                });
                configuring.set(true);
                Thread.startVirtualThread(task);
            });
            var copyItem = new MenuItem(client.label());
            copyItem.setOnAction(event -> {
                if (client == McpClientSetup.Client.VS_CODE
                        && !confirmVsCodeToken(dialog.getDialogPane().getScene().getWindow(), text)) return;
                copyToClipboard(client.snippet(endpoint.getText(), server.credential()));
            });
            setupClient.getItems().add(setupItem);
            copyClient.getItems().add(copyItem);
        }
        var settings = new GridPane();
        settings.setHgap(12);
        settings.setVgap(8);
        settings.addRow(0, new Label(text.tryTranslate("mcp.port").orElseThrow()), port);
        settings.addRow(1, new Label(text.tryTranslate("mcp.connections").orElseThrow()), connections);
        settings.addRow(2, new Label(text.tryTranslate("mcp.idle").orElseThrow()), idle);
        settings.addRow(3, new Label(text.tryTranslate("mcp.history").orElseThrow()), history);
        settings.addRow(4, new Label(text.tryTranslate("mcp.endpoint").orElseThrow()), endpoint);
        settings.addRow(5, new Label(text.tryTranslate("mcp.token").orElseThrow()), token);
        GridPane.setHgrow(token, Priority.ALWAYS);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        dialog.getDialogPane()
                .setContent(new VBox(
                        12,
                        auto,
                        settings,
                        new HBox(8, copy, rotate, stop),
                        new HBox(8, setupClient, copyClient),
                        status,
                        activity));
        Dialogs.show(dialog, owner, text);
    }

    private static boolean confirmVsCodeToken(Window owner, TranslationService text) {
        // The overlay focuses the first default action; leave confirmation non-default.
        var proceed = new ButtonType(text.translate("dialog.ok"), ButtonBar.ButtonData.OTHER);
        var warning = new Alert(
                Alert.AlertType.CONFIRMATION, text.translate("mcp.vscodeSyncWarning"), ButtonType.CANCEL, proceed);
        warning.setTitle(text.translate("mcp.title"));
        warning.setHeaderText(null);
        return Dialogs.show(warning, owner, text).filter(proceed::equals).isPresent();
    }

    private static void copyToClipboard(String content) {
        var clipboard = new ClipboardContent();
        clipboard.putString(content);
        Clipboard.getSystemClipboard().setContent(clipboard);
    }

    private McpDialog() {}
}
