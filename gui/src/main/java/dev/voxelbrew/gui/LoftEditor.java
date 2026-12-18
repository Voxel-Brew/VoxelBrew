package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.model.BodyLoft;
import java.util.List;
import java.util.Map;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

final class LoftEditor extends VBox {
    private final ComboBox<BodyLoft.Section> available = new ComboBox<>();
    private final ListView<BodyLoft.Section> sections = new ListView<>();
    private final ComboBox<BodyLoft.Operation> operation = new ComboBox<>();
    private final ListView<Feature.BodyRef> targets = new ListView<>();
    private final CheckBox merge;

    private static <T> ListCell<T> labeledCell(Map<T, String> labels) {
        return new ListCell<>() {
            @Override
            protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : labels.get(item));
            }
        };
    }

    LoftEditor(
            Map<BodyLoft.Section, String> choices,
            Map<Feature.BodyRef, String> bodies,
            List<BodyLoft.Section> initialSections,
            BodyLoft initial,
            TranslationService translations) {
        super(8);
        available.setId("loft-section");
        available.setPromptText(translations.translate("loft.choose_section"));
        available.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(available, Priority.ALWAYS);
        UiText.choices(available, choices::get);
        sections.setId("loft-sections");
        sections.setFixedCellSize(26);
        sections.setPrefHeight(86);
        sections.setCellFactory(view -> labeledCell(choices));
        sections.getItems().setAll(initialSections);

        var add = new Button(translations.translate("loft.add_section"));
        add.setId("loft-add-section");
        add.disableProperty().bind(available.valueProperty().isNull());
        add.setOnAction(event -> addSection(available.getValue()));
        var up = new Button("↑");
        up.setId("loft-move-up");
        up.setAccessibleText(translations.translate("loft.move_up"));
        up.setTooltip(new Tooltip(up.getAccessibleText()));
        up.disableProperty()
                .bind(sections.getSelectionModel().selectedIndexProperty().lessThan(1));
        up.setOnAction(event -> move(-1));
        var down = new Button("↓");
        down.setId("loft-move-down");
        down.setAccessibleText(translations.translate("loft.move_down"));
        down.setTooltip(new Tooltip(down.getAccessibleText()));
        down.setOnAction(event -> move(1));
        var remove = new Button(translations.translate("loft.remove_section"));
        remove.setId("loft-remove-section");
        remove.disableProperty()
                .bind(sections.getSelectionModel().selectedItemProperty().isNull());
        remove.setOnAction(
                event -> sections.getItems().remove(sections.getSelectionModel().getSelectedItem()));
        Runnable refreshSections = () -> {
            down.setDisable(sections.getSelectionModel().getSelectedIndex() < 0
                    || sections.getSelectionModel().getSelectedIndex()
                            >= sections.getItems().size() - 1);
            var options = choices.keySet().stream()
                    .filter(section -> !sections.getItems().contains(section))
                    .toList();
            if (sections.getItems().size() >= BodyLoft.MAX_SECTIONS) options = List.of();
            var current = available.getValue();
            available.getItems().setAll(options);
            available.setValue(current != null && options.contains(current) ? current : null);
        };
        sections.getSelectionModel().selectedIndexProperty().addListener(ignored -> refreshSections.run());
        sections.getItems().addListener((ListChangeListener<BodyLoft.Section>) change -> refreshSections.run());
        refreshSections.run();

        operation.setId("loft-operation");
        operation
                .getItems()
                .setAll(bodies.isEmpty() ? List.of(BodyLoft.Operation.NEW_BODY) : List.of(BodyLoft.Operation.values()));
        UiText.choices(
                operation,
                value -> translations.translate(
                        (value == BodyLoft.Operation.INTERSECT ? "loft." : "extrude.") + value.name()));
        targets.setId("loft-targets");
        targets.setItems(FXCollections.observableArrayList(bodies.keySet()));
        targets.setCellFactory(view -> labeledCell(bodies));
        targets.setFixedCellSize(26);
        targets.setPrefHeight(98);
        var targetLabel = new Label(translations.translate("loft.target_bodies"));
        VBox targetFields = new VBox(4, targetLabel, targets);
        operation.valueProperty().addListener((observable, oldValue, value) -> {
            boolean newBody = value == BodyLoft.Operation.NEW_BODY;
            targetFields.setVisible(!newBody);
            targetFields.setManaged(!newBody);
            var selection = targets.getSelectionModel();
            selection.setSelectionMode(
                    value == BodyLoft.Operation.JOIN ? SelectionMode.SINGLE : SelectionMode.MULTIPLE);
            if (!newBody && selection.isEmpty()) selection.selectFirst();
        });
        operation.setValue(initial == null ? BodyLoft.Operation.NEW_BODY : initial.operation());
        if (initial != null && !initial.targets().isEmpty()) {
            targets.getSelectionModel().clearSelection();
            initial.targets().forEach(targets.getSelectionModel()::select);
        }
        merge = new CheckBox(translations.translate("loft.merge_edges"));
        merge.setId("loft-merge-edges");
        merge.setSelected(initial == null || initial.mergeEdges());
        var hint = new Label(translations.translate("loft.sections_hint"));
        hint.setWrapText(true);
        getChildren()
                .addAll(
                        hint,
                        new HBox(6, available, add),
                        sections,
                        new HBox(6, up, down, remove),
                        InspectorDetails.field(new Label(translations.translate("extrude.operation")), operation),
                        targetFields,
                        merge);
    }

    void onChange(Runnable listener) {
        sections.getItems().addListener((ListChangeListener<BodyLoft.Section>) change -> listener.run());
        targets.getSelectionModel().getSelectedItems().addListener((ListChangeListener<Feature.BodyRef>)
                change -> listener.run());
        operation.valueProperty().addListener(ignored -> listener.run());
        merge.selectedProperty().addListener(ignored -> listener.run());
        listener.run();
    }

    void addSection(BodyLoft.Section section) {
        if (section == null || !available.getItems().contains(section)) return;
        sections.getItems().add(section);
        sections.getSelectionModel().select(section);
    }

    boolean canApply() {
        if (sections.getItems().size() < 2 || operation.getValue() == null) return false;
        int selectedTargets = targets.getSelectionModel().getSelectedItems().size();
        return switch (operation.getValue()) {
            case NEW_BODY -> true;
            case JOIN -> selectedTargets == 1;
            case CUT, INTERSECT -> selectedTargets > 0;
        };
    }

    BodyLoft definition() {
        return new BodyLoft(
                sections.getItems(),
                operation.getValue(),
                operation.getValue() == BodyLoft.Operation.NEW_BODY
                        ? List.of()
                        : targets.getSelectionModel().getSelectedItems(),
                merge.isSelected());
    }

    private void move(int direction) {
        int index = sections.getSelectionModel().getSelectedIndex();
        var ordered = new java.util.ArrayList<>(sections.getItems());
        java.util.Collections.swap(ordered, index, index + direction);
        sections.getItems().setAll(ordered);
        sections.getSelectionModel().select(index + direction);
    }
}
