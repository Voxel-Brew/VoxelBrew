package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.printer.internal.FilamentRouting;
import dev.voxelbrew.printer.internal.FilamentRouting.Source;
import java.util.List;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;

final class PrinterFilamentPicker extends VBox {
    private final TranslationService text;
    private final TilePane choices = new TilePane(8, 8);
    private final ToggleGroup group = new ToggleGroup();
    private final Label slicedMaterial = new Label();
    private final Label hint = new Label();
    private final Button refresh;

    PrinterFilamentPicker(TranslationService text, Runnable reload, Runnable selectionChanged) {
        super(8);
        this.text = text;
        setId("printer-filament-source");
        managedProperty().bind(visibleProperty());
        var title = new Label(text.translate("device.filamentSource"));
        title.getStyleClass().add("printer-source-heading");
        title.setLabelFor(choices);
        var gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        var icon = new SVGPath();
        icon.setContent("M13 6A5 5 0 1 0 13 10 M13 2V6H9");
        icon.getStyleClass().add("printer-source-refresh-icon");
        refresh = new Button(text.translate("device.refreshFilamentSources"), icon);
        refresh.setId("printer-refreshFilamentSources");
        refresh.getStyleClass().add("printer-source-refresh");
        UiHelp.describe(refresh, refresh.getText());
        refresh.setOnAction(event -> reload.run());
        var header = new HBox(8, title, gap, refresh);
        header.setAlignment(Pos.CENTER_LEFT);
        choices.setPrefTileWidth(218);
        choices.setTileAlignment(Pos.CENTER_LEFT);
        choices.managedProperty().bind(choices.visibleProperty());
        slicedMaterial.getStyleClass().add("printer-source-hint");
        slicedMaterial.managedProperty().bind(slicedMaterial.visibleProperty());
        hint.setWrapText(true);
        hint.getStyleClass().add("printer-source-hint");
        hint.managedProperty().bind(hint.visibleProperty());
        getChildren().addAll(header, slicedMaterial, choices, hint);
        group.selectedToggleProperty().addListener((o, previous, selected) -> {
            if (selected != null) selectionChanged.run();
        });
    }

    Source selected() {
        var selected = group.getSelectedToggle();
        return selected == null ? null : (Source) selected.getUserData();
    }

    int sourceCount() {
        return choices.getChildren().size();
    }

    void setSources(List<Source> sources, Source selected) {
        group.getToggles().clear();
        choices.getChildren().clear();
        for (var source : sources) {
            var choice = option(source);
            if (sources.size() == 1) {
                choice.getStyleClass().add("printer-source-only");
                choice.setFocusTraversable(false);
            }
            choice.setSelected(source.equals(selected));
            choices.getChildren().add(choice);
        }
        choices.setVisible(!sources.isEmpty());
    }

    boolean hasCompatibleSource(String material) {
        return group.getToggles().stream()
                .anyMatch(choice -> FilamentRouting.matchesMaterial(material, (Source) choice.getUserData()));
    }

    void updateAvailability(boolean locked, boolean routable, String material) {
        slicedMaterial.setText(material.isBlank() ? "" : text.translate("device.slicedForMaterial", material));
        slicedMaterial.setVisible(routable && !material.isBlank());
        choices.setDisable(locked || !routable || sourceCount() < 2);
        refresh.setDisable(locked);
        for (var toggle : group.getToggles()) {
            var choice = (RadioButton) toggle;
            boolean compatible = FilamentRouting.matchesMaterial(material, (Source) choice.getUserData());
            choice.setDisable(!compatible);
            if (!compatible || sourceCount() == 1) {
                choice.setSelected(compatible);
            }
        }
    }

    void setHint(String message) {
        hint.setText(message);
        hint.setVisible(!message.isEmpty());
    }

    private RadioButton option(Source source) {
        String name = sourceName(source);
        String material = source.material().isBlank() ? text.translate("device.unknown") : source.material();
        String color = source.color().isBlank() ? text.translate("device.unknown") : source.color();
        var nameLabel = new Label(name);
        nameLabel.getStyleClass().add("printer-source-name");
        var materialLabel = new Label(material);
        materialLabel.getStyleClass().add("printer-source-material");
        var description = new VBox(1, nameLabel, materialLabel);
        var row = new HBox(9, swatch(source), description);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(0, 0, 0, 7));
        var choice = new RadioButton();
        choice.setGraphic(row);
        choice.setAccessibleText(String.join(", ", name, material, color));
        UiHelp.describe(choice, choice.getAccessibleText());
        choice.setMaxWidth(Double.MAX_VALUE);
        choice.setMinWidth(0);
        choice.getStyleClass().add("printer-source-option");
        choice.setUserData(source);
        choice.setToggleGroup(group);
        return choice;
    }

    private Rectangle swatch(Source source) {
        var swatch = new Rectangle(28, 28, Color.TRANSPARENT);
        swatch.setArcWidth(10);
        swatch.setArcHeight(10);
        swatch.getStyleClass().add("printer-source-swatch");
        if (!source.color().isBlank()) {
            try {
                swatch.setFill(Color.web(source.color()));
            } catch (IllegalArgumentException ignored) {
                // The tooltip retains the printer's color description.
            }
        }
        return swatch;
    }

    private String sourceName(Source source) {
        return switch (source.kind()) {
            case EXTRUDER -> text.translate("device.filamentExtruder");
            case EXTERNAL -> text.translate("device.filamentExternal");
            case TOOLHEAD -> text.translate("device.filamentToolhead", source.slot() + 1);
            case MMU -> text.translate("device.filamentGate", source.slot());
            case AMS ->
                source.unit() >= 128
                        ? text.translate("device.filamentAmsHt", source.unit() - 127)
                        : text.translate("device.filamentAms", source.unit() + 1, source.slot() + 1);
        };
    }
}
