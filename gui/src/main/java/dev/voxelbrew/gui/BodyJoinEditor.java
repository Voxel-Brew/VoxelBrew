package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.engine.model.BodyJoin;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

final class BodyJoinEditor extends VBox {
    private final Map<DocumentController.Body, CheckBox> choices = new LinkedHashMap<>();
    private final CheckBox keepOriginals;

    BodyJoinEditor(
            List<DocumentController.Body> bodies,
            String selected,
            Function<String, String> bodyLabel,
            TranslationService translations) {
        super(8);
        var hint = new Label(translations.translate("join.choose_bodies"));
        hint.setWrapText(true);
        var list = new VBox(4);
        list.setId("join-bodies");
        for (var body : bodies) {
            var choice = new CheckBox(bodyLabel.apply(body.id()));
            choice.setSelected(body.id().equals(selected));
            choice.setWrapText(true);
            choices.put(body, choice);
            list.getChildren().add(choice);
        }
        keepOriginals = new CheckBox(translations.translate("join.keep_originals"));
        keepOriginals.setId("join-keep-originals");
        keepOriginals.setWrapText(true);
        getChildren().addAll(hint, list, keepOriginals);
    }

    void toggle(String id) {
        choices.forEach((body, choice) -> {
            if (body.id().equals(id)) choice.setSelected(!choice.isSelected());
        });
    }

    void onSelectionChanged(Runnable listener) {
        choices.values().forEach(choice -> choice.selectedProperty().addListener(ignored -> listener.run()));
        listener.run();
    }

    Set<String> selectedIds() {
        return selectedBodies().stream().map(DocumentController.Body::id).collect(Collectors.toSet());
    }

    BodyJoin definition() {
        return new BodyJoin(
                selectedBodies().stream().map(DocumentController.Body::output).toList(), keepOriginals.isSelected());
    }

    private List<DocumentController.Body> selectedBodies() {
        return choices.entrySet().stream()
                .filter(entry -> entry.getValue().isSelected())
                .map(Map.Entry::getKey)
                .toList();
    }
}
