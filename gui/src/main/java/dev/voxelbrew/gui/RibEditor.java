package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.model.Rib;
import dev.voxelbrew.engine.sketch.SketchProfiles.OpenProfile;
import java.util.List;
import java.util.Map;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

final class RibEditor extends VBox {
    private final ComboBox<Profile> profile = new ComboBox<>();
    private final ComboBox<Feature.BodyRef> target = new ComboBox<>();
    private final ComboBox<Rib.ThicknessDirection> direction = new ComboBox<>();
    private final ComboBox<Boolean> fixedDepth = new ComboBox<>();
    private final FormulaField thickness;
    private final ParameterSet.Target thicknessTarget;
    private final ParameterSet.Target depthTarget;
    private final ParameterSet parameters;
    private final FormulaField depth;
    private final CheckBox reversed = new CheckBox();
    private final TranslationService text;

    record Profile(Feature.Sketch sketch, OpenProfile open, String label) {
        Feature.ProfileRef ref() {
            return new Feature.ProfileRef(sketch.id(), open.id());
        }
    }

    RibEditor(
            String id,
            List<Profile> profiles,
            Map<Feature.BodyRef, String> targets,
            Rib initial,
            ParameterSet parameters,
            TranslationService text) {
        super(6);
        this.parameters = parameters;
        this.text = text;
        thicknessTarget = new ParameterSet.Target(id, "thickness");
        depthTarget = new ParameterSet.Target(id, "depth");
        profile.setId("rib-profile");
        profile.getItems().setAll(profiles);
        UiText.choices(profile, Profile::label);
        profile.setValue(profiles.stream()
                .filter(p -> p.ref().equals(initial.profile()))
                .findFirst()
                .orElse(null));

        target.setId("rib-target");
        target.getItems().setAll(targets.keySet());
        UiText.choices(target, targets::get);
        target.setValue(initial.target());

        direction.setId("rib-thickness-direction");
        direction.getItems().setAll(Rib.ThicknessDirection.values());
        UiText.choices(direction, this::thicknessSide);
        direction.setValue(initial.thicknessDirection());

        thickness = dimensionField(thicknessTarget, initial.thickness());
        depth = dimensionField(depthTarget, initial.depth() == null ? 10 : initial.depth());
        fixedDepth.setId("rib-extent");
        fixedDepth.getItems().setAll(false, true);
        UiText.choices(fixedDepth, value -> text.translate(value ? "rib.distance" : "rib.to_next"));
        fixedDepth.setValue(initial.depth() != null);

        reversed.setId("rib-reverse");
        reversed.setText(text.translate("rib.reverse"));
        reversed.setSelected(initial.reversed());
        var hint = new Label(text.translate("rib.workflow_hint"));
        hint.setWrapText(true);
        var depthRow = InspectorDetails.field(new Label(text.translate("rib.depth")), depth);
        depthRow.visibleProperty().bind(fixedDepth.valueProperty().isEqualTo(true));
        depthRow.managedProperty().bind(depthRow.visibleProperty());
        getChildren()
                .addAll(
                        hint,
                        InspectorDetails.field(new Label(text.translate("rib.profile")), profile),
                        InspectorDetails.field(new Label(text.translate("gui.input_body")), target),
                        reversed,
                        InspectorDetails.field(new Label(text.translate("rib.thickness_direction")), direction),
                        InspectorDetails.field(new Label(text.translate("rib.thickness")), thickness),
                        InspectorDetails.field(new Label(text.translate("rib.extent")), fixedDepth),
                        depthRow);
    }

    private FormulaField dimensionField(ParameterSet.Target target, double initial) {
        var binding = parameters.binding(target);
        var field = FormulaField.number(
                binding.isEmpty() ? Double.toString(initial) : binding, () -> parameters, ParameterUnit.MM, text);
        field.setId("rib-" + target.field());
        return field;
    }

    private String thicknessSide(Rib.ThicknessDirection side) {
        return switch (side) {
            case SYMMETRIC -> text.translate("rib.symmetric");
            case FROM_TOP -> text.translate("rib.one_side") + " · " + text.translate("rib.from_top");
            case FROM_BOTTOM -> text.translate("rib.one_side") + " · " + text.translate("rib.from_bottom");
        };
    }

    String previewFailure(String issue) {
        if (issue.contains("no next face")) {
            return text.translate("rib.no_next_face");
        }
        if (issue.contains("planar limit surfaces") || issue.contains("could not sweep a rib limit face")) {
            return text.translate("rib.curved_limit");
        }
        if (issue.contains("exactly one solid") || issue.contains("could not join rib")) {
            return text.translate("rib.disconnected");
        }
        return text.translate("rib.preview_error", issue);
    }

    void pickTarget(Feature.BodyRef body) {
        if (target.getItems().contains(body)) target.setValue(body);
    }

    void pick(String sketch, String entity) {
        profile.getItems().stream()
                .filter(p ->
                        p.sketch().id().equals(sketch) && p.open().entities().contains(entity))
                .findFirst()
                .ifPresent(profile::setValue);
    }

    boolean canPick(String sketch, String entity) {
        return profile.getItems().stream()
                .anyMatch(p ->
                        p.sketch().id().equals(sketch) && p.open().entities().contains(entity));
    }

    Profile profile() {
        return profile.getValue();
    }

    void onProfileChanged(Runnable update) {
        profile.valueProperty().addListener((observable, old, next) -> update.run());
    }

    void onReverse(Runnable update) {
        reversed.selectedProperty().addListener(observable -> update.run());
    }

    void onChanged(Runnable update) {
        for (var input : List.of(
                profile.valueProperty(),
                target.valueProperty(),
                direction.valueProperty(),
                thickness.textProperty(),
                fixedDepth.valueProperty(),
                depth.textProperty(),
                reversed.selectedProperty())) {
            input.addListener(observable -> update.run());
        }
    }

    double thickness() {
        return thickness.value();
    }

    ParameterSet bindings() {
        return parameters
                .bind(thicknessTarget, binding(thickness))
                .bind(depthTarget, fixedDepth.getValue() ? binding(depth) : "");
    }

    private String binding(FormulaField field) {
        String expression = field.expression();
        return Expressions.isNumber(expression) ? "" : expression;
    }

    void thickness(double value) {
        thickness.setText(Double.toString(Math.max(.01, Math.round(value * handleDirection() * 1000) / 1000.0)));
    }

    double handleDirection() {
        return direction.getValue() == Rib.ThicknessDirection.FROM_TOP ? -1 : 1;
    }

    boolean reversed() {
        return reversed.isSelected();
    }

    Rib definition() {
        return new Rib(
                profile().ref(),
                target.getValue(),
                thickness(),
                direction.getValue(),
                reversed(),
                fixedDepth.getValue() ? depth.value() : null);
    }
}
