package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.model.BodyExtrusion.Operation;
import dev.voxelbrew.engine.model.ExtrusionStart;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.scene.control.ComboBox;

/** Keeps the draft's Boolean target choices in sync with its last checked geometry. */
final class ExtrusionBooleanTargets {
    private final ComboBox<DocumentController.Body> target;
    private final AdditionalCutTargets additional;
    private final List<DocumentController.Body> all;
    private final DocumentController controller;
    private final TranslationService translations;
    private Shape shape;
    private CompletableFuture<List<Feature.BodyRef>> request;
    private DocumentController.Body preferred;
    private RuntimeException failure;
    private boolean changing;
    private Runnable refresh = () -> {};

    private record Shape(
            Feature.ProfileRef profile,
            double distance,
            ExtrusionStart start,
            ExtrusionStart.Reference end,
            Operation operation,
            DocumentController.Body requiredTarget) {}

    static String emptyMessage(Operation operation) {
        return operation == Operation.CUT ? "extrude.noCutTarget" : "extrude.noJoinTarget";
    }

    ExtrusionBooleanTargets(
            ComboBox<DocumentController.Body> target,
            AdditionalCutTargets additional,
            DocumentController controller,
            TranslationService translations) {
        this.target = target;
        this.additional = additional;
        this.all = List.copyOf(target.getItems());
        this.controller = controller;
        this.translations = translations;
    }

    void onChange(Runnable refresh) {
        this.refresh = refresh;
        target.setOnAction(event -> primaryChanged());
        additional.onChange(this::changed);
    }

    boolean check(
            Feature.ProfileRef profile,
            double distance,
            ExtrusionStart start,
            ExtrusionStart.Reference end,
            Operation operation,
            DocumentController.Body requiredTarget) {
        var next = new Shape(profile, distance, start, end, operation, requiredTarget);
        if (next.equals(shape)) {
            if (failure != null) throw failure;
            return request == null;
        }

        invalidate();
        shape = next;
        target.setPromptText(translations.translate("gui.rebuilding"));
        var pending = controller.extrusionTargets(profile, distance, start, end, operation);
        request = pending;
        pending.whenComplete((matches, error) -> Platform.runLater(() -> complete(pending, matches, error)));
        return false;
    }

    boolean hasTarget() {
        return target.getValue() != null;
    }

    void invalidate() {
        stop();
        setItems(List.of(), null);
        additional.setDisable(true);
        target.setPromptText("");
    }

    void restore() {
        if (shape == null && target.getItems().equals(all)) return;
        stop();
        setItems(all, null);
        updateAdditional();
        target.setPromptText("");
    }

    private void stop() {
        if (request != null) request.cancel(false);
        request = null;
        shape = null;
        failure = null;
    }

    private void complete(
            CompletableFuture<List<Feature.BodyRef>> pending, List<Feature.BodyRef> matches, Throwable error) {
        if (request != pending) return;
        request = null;
        if (error == null) {
            setItems(
                    all.stream().filter(body -> matches.contains(body.output())).toList(), shape.requiredTarget());
            updateAdditional();
            target.setPromptText(hasTarget() ? "" : translations.translate(emptyMessage(shape.operation())));
        } else {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            failure = new IllegalArgumentException(cause.getMessage(), cause);
        }
        refresh.run();
    }

    private void setItems(List<DocumentController.Body> items, DocumentController.Body requiredTarget) {
        if (target.getValue() != null) preferred = target.getValue();
        changing = true;
        try {
            target.getItems().setAll(items);
            target.setValue(
                    preferred != null && items.contains(preferred)
                            ? preferred
                            : items.stream().findFirst().orElse(null));
            if (requiredTarget != null) target.setValue(items.contains(requiredTarget) ? requiredTarget : null);
        } finally {
            changing = false;
        }
    }

    private void updateAdditional() {
        var compatible = new HashSet<Feature.BodyRef>();
        target.getItems().forEach(body -> compatible.add(body.output()));
        if (target.getValue() != null) compatible.remove(target.getValue().output());
        changing = true;
        try {
            if (shape == null || shape.operation() == Operation.CUT) additional.restrictTo(compatible);
            additional.setDisable(!hasTarget());
        } finally {
            changing = false;
        }
    }

    private void primaryChanged() {
        if (changing) return;
        updateAdditional();
        refresh.run();
    }

    private void changed() {
        if (!changing) refresh.run();
    }
}
