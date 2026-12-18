package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.ConstructionFeature.Input;
import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Axis;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.CoordinateSystem;
import dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector;
import dev.voxelbrew.api.model.parameters.Expressions;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.sketch.SketchGeometry.Kind;
import dev.voxelbrew.engine.geometry.GeometryException;
import dev.voxelbrew.engine.model.BodyRevolution;
import dev.voxelbrew.engine.model.BodyRevolution.*;
import dev.voxelbrew.engine.sketch.SketchProfiles;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

final class RevolutionEditor extends VBox {
    private static final Vector ORIGIN = new Vector(0, 0, 0);
    private static final String ANGLE = "angle";
    private static final String OPPOSITE_ANGLE = "oppositeAngle";

    private final ComboBox<Source> profile = new ComboBox<>();
    private final ComboBox<BodyRevolution.Axis> axis = new ComboBox<>();
    private final CheckBox project = new CheckBox();
    private final ComboBox<Extent> extent = new ComboBox<>();
    private final ComboBox<Operation> operation = new ComboBox<>();
    private final ComboBox<Feature.BodyRef> target = new ComboBox<>();
    private final Map<Feature.BodyRef, CheckBox> additionalTargets = new LinkedHashMap<>();
    private final DocumentController.Build build;
    private final List<Feature> history;
    private final ParameterSet parameters;
    private final String id;
    private final FormulaField angle;
    private final FormulaField opposite;
    private final PauseTransition previewDelay = new PauseTransition(Duration.millis(150));
    private final Label previewError = new Label();
    private final SimpleBooleanProperty previewValid = new SimpleBooleanProperty();
    private final FilteredList<BodyRevolution.Axis> availableAxes;
    private final Set<BodyRevolution.Axis> rejectedAxes = new HashSet<>();
    private long previewRevision;
    private boolean previewRunning;
    private boolean closed;

    private record Choices(
            Map<Source, String> profiles,
            Map<BodyRevolution.Axis, String> axes,
            Map<Feature.BodyRef, String> targets) {}

    static boolean hasSketchProfile(Feature.Sketch sketch) {
        return !(sketch.profile() instanceof Feature.Constrained constrained)
                || !selectableRegions(constrained).isEmpty();
    }

    private static List<SketchProfiles.Region> selectableRegions(Feature.Constrained constrained) {
        try {
            return SketchProfiles.selectableRegions(constrained.geometry());
        } catch (IllegalArgumentException incomplete) {
            // Open sketches can still supply an axis.
            return List.of();
        }
    }

    private static void addSketch(
            Feature.Sketch sketch,
            String name,
            Map<Source, String> profiles,
            Map<BodyRevolution.Axis, String> axes,
            TranslationService translations) {
        if (!(sketch.profile() instanceof Feature.Constrained constrained)) {
            profiles.put(new SketchProfile(new Feature.ProfileRef(sketch.id(), sketch.profileId())), name);
            return;
        }
        var lines = constrained.geometry().entities().stream()
                .filter(entity -> entity.kind() == Kind.LINE)
                .toList();
        for (int i = 0; i < lines.size(); i++) {
            axes.put(
                    new SketchLine(sketch.id(), lines.get(i).id()),
                    name + " · " + translations.translate("revolve.line", i + 1));
        }
        var regions = selectableRegions(constrained);
        for (int i = 0; i < regions.size(); i++) {
            profiles.put(
                    new SketchProfile(new Feature.ProfileRef(
                            sketch.id(), SketchProfiles.regionProfileId(sketch.profileId(), regions.get(i)))),
                    name + " · " + translations.translate("revolve.region", i + 1));
        }
    }

    private static <T> void configure(ComboBox<T> choice, String id, Map<T, String> labels) {
        choice.setId(id);
        choice.getItems().setAll(labels.keySet());
        UiText.choices(choice, labels::get);
    }

    private static javafx.scene.Node field(String key, javafx.scene.Node control, TranslationService tr) {
        var row = InspectorDetails.field(new Label(tr.translate(key)), control);
        row.managedProperty().bind(row.visibleProperty());
        return row;
    }

    private static String expression(FormulaField field, boolean used) {
        return !used || Expressions.isNumber(field.expression()) ? "" : field.expression();
    }

    private static List<Feature> inputHistory(
            CadDocument document, DocumentController.Build build, boolean editing, String id) {
        var features = build.features().size() == document.features().size() ? build.features() : document.features();
        return editing
                ? features.stream()
                        .takeWhile(feature -> !feature.id().equals(id))
                        .toList()
                : features.subList(0, document.cursor());
    }

    RevolutionEditor(
            String id,
            BodyRevolution original,
            String selectedSketch,
            CadDocument document,
            DocumentController.Build build,
            TranslationService translations) {
        super(6);
        this.id = id;
        parameters = document.parameters();
        this.build = build;
        history = inputHistory(document, build, original != null, id);
        Function<String, String> bodyName =
                body -> build.labels().label(body, document, i -> translations.translate("feature.body", i));
        var choices = choices(original, document, bodyName, translations);
        var targets = choices.targets();
        configure(profile, "revolve-profile", choices.profiles());
        profile.setPromptText(translations.translate("gui.select_a_closed_sketch_profile_first"));
        axis.setId("revolve-axis");
        UiText.choices(axis, choices.axes()::get);
        availableAxes = new FilteredList<>(
                FXCollections.observableArrayList(choices.axes().keySet()));
        axis.setItems(availableAxes);
        configure(target, "revolve-target", targets);
        profile.setValue(
                original == null
                        ? profile.getItems().stream()
                                .filter(choice -> choice instanceof SketchProfile s
                                        && s.profile().sketchId().equals(selectedSketch))
                                .findFirst()
                                .orElse(profile.getItems().stream().findFirst().orElse(null))
                        : original.source());
        target.setValue(
                original == null || original.targets().isEmpty()
                        ? target.getItems().stream().findFirst().orElse(null)
                        : original.targets().getFirst());
        project.setId("revolve-project-axis");
        project.setText(translations.translate("revolve.projectAxis"));
        project.setSelected(original != null && original.projectAxis());
        extent.setId("revolve-extent");
        extent.getItems().setAll(Extent.values());
        UiText.enums(extent, translations, "revolve.");
        extent.setValue(original == null ? Extent.FULL : original.extent());
        operation.setId("revolve-operation");
        operation.getItems().setAll(targets.isEmpty() ? List.of(Operation.NEW_BODY) : List.of(Operation.values()));
        UiText.enums(operation, translations, "revolve.");
        operation.setValue(original == null ? Operation.NEW_BODY : original.operation());
        angle = angleField(ANGLE, original == null || original.angle() == 0 ? 90 : original.angle(), translations);
        opposite = angleField(
                OPPOSITE_ANGLE,
                original == null || original.oppositeAngle() == 0 ? 90 : original.oppositeAngle(),
                translations);
        var angleRow = field("construction.angle", angle, translations);
        var oppositeRow = field("revolve.oppositeAngle", opposite, translations);
        var targetRow = field("gui.input_body", target, translations);
        angleRow.visibleProperty().bind(extent.valueProperty().isNotEqualTo(Extent.FULL));
        oppositeRow.visibleProperty().bind(extent.valueProperty().isEqualTo(Extent.TWO_SIDES));
        targetRow.visibleProperty().bind(operation.valueProperty().isNotEqualTo(Operation.NEW_BODY));
        getChildren()
                .addAll(
                        field("revolve.profile", profile, translations),
                        field("revolve.axis", axis, translations),
                        project,
                        field("revolve.extent", extent, translations),
                        angleRow,
                        oppositeRow,
                        field("extrude.operation", operation, translations),
                        targetRow,
                        additionalTargetRows(targets, original, translations));
        previewError.setId("revolve-preview-error");
        previewError.getStyleClass().add("error");
        previewError.setWrapText(true);
        previewError.visibleProperty().bind(previewError.textProperty().isNotEmpty());
        previewError.managedProperty().bind(previewError.visibleProperty());
        getChildren().add(previewError);
        initializeAxis(original, translations);
    }

    private void initializeAxis(BodyRevolution original, TranslationService translations) {
        axis.setPromptText(translations.translate("geometry.revolve.axis"));
        axis.setValue(original == null ? axis.getItems().get(1) : original.axis());
        if (refreshAxes()) {
            if (original == null) axis.getSelectionModel().selectFirst();
            else previewError.setText(translations.translate(GeometryException.REVOLUTION_ZERO_VOLUME));
        }
    }

    private Choices choices(
            BodyRevolution original,
            CadDocument document,
            Function<String, String> bodyName,
            TranslationService translations) {
        var profiles = new LinkedHashMap<Source, String>();
        var axes = new LinkedHashMap<BodyRevolution.Axis, String>();
        java.util.function.Consumer<Input> addAxis = input ->
                axes.put(new AxisReference(input), ConstructionEditor.inputLabel(input, document, build, translations));
        for (int i = 0; i < 3; i++) {
            addAxis.accept(new Input(Selection.ORIGIN_AXIS, "", "", i, ORIGIN));
        }
        for (var feature : history) {
            String name = document.featureName(feature.id(), feature.id());
            if (feature instanceof Feature.Sketch sketch) addSketch(sketch, name, profiles, axes, translations);
            if (build.construction().get(feature.id()) instanceof Axis) {
                addAxis.accept(new Input(Selection.DATUM, feature.id(), "", 0, ORIGIN));
            } else if (build.construction().get(feature.id()) instanceof CoordinateSystem) {
                for (int i = 1; i <= 3; i++) {
                    addAxis.accept(new Input(Selection.DATUM, feature.id(), "", i, ORIGIN));
                }
            }
        }
        build.constructionInputs().forEach((input, type) -> {
            if (type == 1) profiles.put(new PlanarFace(input), topologyLabel(input, bodyName, translations));
            if (type == 2 || type == 6) {
                axes.put(new AxisReference(input), topologyLabel(input, bodyName, translations));
            }
        });
        var targets = new LinkedHashMap<Feature.BodyRef, String>();
        build.bodies().forEach(body -> targets.put(body.output(), bodyName.apply(body.id())));
        if (original != null) {
            profiles.putIfAbsent(original.source(), sourceLabel(original.source(), bodyName, translations));
            axes.computeIfAbsent(original.axis(), saved -> switch (saved) {
                case SketchLine line -> line.sketchId() + " · " + line.entityId();
                case AxisReference reference ->
                    ConstructionEditor.inputLabel(reference.input(), document, build, translations);
            });
            original.targets().forEach(ref -> targets.putIfAbsent(ref, targetLabel(ref, bodyName)));
        }
        return new Choices(profiles, axes, targets);
    }

    private VBox additionalTargetRows(
            Map<Feature.BodyRef, String> targets, BodyRevolution original, TranslationService translations) {
        var extra = new VBox(4);
        if (targets.size() > 1) {
            extra.getChildren().add(new Label(translations.translate("revolve.additionalTargets")));
            var oldTargets = original == null ? List.<Feature.BodyRef>of() : original.targets();
            targets.forEach((ref, label) -> {
                var check = new CheckBox(label);
                check.setSelected(oldTargets.indexOf(ref) > 0);
                check.visibleProperty().bind(target.valueProperty().isNotEqualTo(ref));
                check.managedProperty().bind(check.visibleProperty());
                additionalTargets.put(ref, check);
                extra.getChildren().add(check);
            });
        }
        extra.visibleProperty()
                .bind(operation
                        .valueProperty()
                        .isEqualTo(Operation.CUT)
                        .or(operation.valueProperty().isEqualTo(Operation.INTERSECT)));
        extra.managedProperty().bind(extra.visibleProperty());
        return extra;
    }

    private String sourceLabel(Source source, Function<String, String> bodyName, TranslationService translations) {
        return switch (source) {
            case SketchProfile sketch -> sketch.profile().sketchId();
            case PlanarFace face -> topologyLabel(face.input(), bodyName, translations);
        };
    }

    private String topologyLabel(Input input, Function<String, String> bodyName, TranslationService tr) {
        var ref = new Feature.BodyRef(input.source(), input.output());
        return targetLabel(ref, bodyName) + " · " + tr.translate("construction.selection." + input.selection()) + " "
                + (input.index() + 1);
    }

    private String targetLabel(Feature.BodyRef ref, Function<String, String> bodyName) {
        String body = build.bodyIds().get(ref);
        return body == null ? ref.featureId() + "/" + ref.outputName() : bodyName.apply(body);
    }

    private FormulaField angleField(String key, double initial, TranslationService tr) {
        var binding = parameters.binding(new ParameterSet.Target(id, key));
        var field = FormulaField.number(
                binding.isEmpty() ? Double.toString(initial) : binding, () -> parameters, ParameterUnit.DEG, tr);
        field.setId("revolve-" + key);
        return field;
    }

    Feature feature() {
        var selected = new ArrayList<Feature.BodyRef>();
        if (operation.getValue() != Operation.NEW_BODY && target.getValue() != null) {
            selected.add(target.getValue());
            if (operation.getValue() != Operation.JOIN) {
                additionalTargets.forEach((ref, check) -> {
                    if (check.isSelected() && !ref.equals(target.getValue())) selected.add(ref);
                });
            }
        }
        if (profile.getValue() == null) throw new IllegalArgumentException(profile.getPromptText());
        if (axis.getValue() == null) throw new IllegalArgumentException(axis.getPromptText());
        return new BodyRevolution(
                        profile.getValue(),
                        axis.getValue(),
                        project.isSelected(),
                        extent.getValue(),
                        extent.getValue() == Extent.FULL ? 0 : angle.value(),
                        extent.getValue() == Extent.TWO_SIDES ? opposite.value() : 0,
                        operation.getValue(),
                        selected)
                .feature(id);
    }

    ParameterSet bindings() {
        return parameters
                .bind(new ParameterSet.Target(id, ANGLE), expression(angle, extent.getValue() != Extent.FULL))
                .bind(
                        new ParameterSet.Target(id, OPPOSITE_ANGLE),
                        expression(opposite, extent.getValue() == Extent.TWO_SIDES));
    }

    void bindApply(Button apply) {
        apply.disableProperty()
                .bind(previewValid
                        .not()
                        .or(profile.valueProperty().isNull())
                        .or(axis.valueProperty().isNull()));
    }

    void startPreview(DocumentController controller, Viewport viewport, boolean editing, TranslationService tr) {
        previewDelay.setOnFinished(event -> updatePreview(controller, viewport, editing, tr));
        javafx.beans.InvalidationListener changed = observable -> {
            previewRevision++;
            previewValid.set(false);
            viewport.showRevolutionPreview(Map.of());
            previewError.setText("");
            previewDelay.playFromStart();
        };
        for (var input : List.of(
                profile.valueProperty(),
                axis.valueProperty(),
                project.selectedProperty(),
                extent.valueProperty(),
                operation.valueProperty(),
                target.valueProperty(),
                angle.textProperty(),
                opposite.textProperty())) {
            input.addListener(changed);
        }
        additionalTargets.values().forEach(check -> check.selectedProperty().addListener(changed));
        javafx.beans.InvalidationListener sweepChanged = observable -> {
            rejectedAxes.clear();
            if (refreshAxes()) previewError.setText(tr.translate(GeometryException.REVOLUTION_ZERO_VOLUME));
        };
        for (var input : List.of(
                profile.valueProperty(),
                project.selectedProperty(),
                extent.valueProperty(),
                angle.textProperty(),
                opposite.textProperty())) {
            input.addListener(sweepChanged);
        }
        previewDelay.playFromStart();
    }

    private boolean refreshAxes() {
        var normal = profileNormal();
        java.util.function.Predicate<BodyRevolution.Axis> usable =
                candidate -> !rejectedAxes.contains(candidate) && !perpendicularOriginAxis(candidate, normal);
        var selected = axis.getValue();
        boolean rejected = selected != null && !usable.test(selected);
        availableAxes.setPredicate(usable);
        axis.setValue(rejected ? null : selected);
        return rejected;
    }

    private Vector profileNormal() {
        return switch (profile.getValue()) {
            case SketchProfile source ->
                history.stream()
                        .filter(feature -> feature.id().equals(source.profile().sketchId()))
                        .map(Feature.Sketch.class::cast)
                        .map(sketch -> {
                            var frame = sketch.plane().frame().matrix();
                            return new Vector(frame[2], frame[6], frame[10]);
                        })
                        .findFirst()
                        .orElse(null);
            case PlanarFace source ->
                build.bodies().stream()
                        .filter(body -> body.output()
                                .equals(new Feature.BodyRef(
                                        source.input().source(), source.input().output())))
                        .flatMap(body -> body.planarFaces().stream())
                        .filter(face -> face.faceIndex() == source.input().index())
                        .map(face -> new Vector(face.nx(), face.ny(), face.nz()))
                        .findFirst()
                        .orElse(null);
            case null -> null;
        };
    }

    private boolean perpendicularOriginAxis(BodyRevolution.Axis candidate, Vector normal) {
        if (normal == null
                || !(candidate instanceof AxisReference reference)
                || reference.input().selection() != Selection.ORIGIN_AXIS) return false;
        double transverse = switch (reference.input().index()) {
            case 0 -> Math.hypot(normal.y(), normal.z());
            case 1 -> Math.hypot(normal.x(), normal.z());
            default -> Math.hypot(normal.x(), normal.y());
        };
        return transverse <= (project.isSelected() ? 1e-9 : 1e-12);
    }

    private void updatePreview(
            DocumentController controller, Viewport viewport, boolean editing, TranslationService tr) {
        if (closed || previewRunning || axis.getValue() == null || profile.getValue() == null) return;
        long revision = previewRevision;
        try {
            var result = controller.previewRevolution(feature(), bindings(), editing);
            previewRunning = true;
            result.whenComplete((preview, failure) -> Platform.runLater(() -> {
                previewRunning = false;
                if (closed) return;
                if (revision != previewRevision) {
                    if (previewDelay.getStatus() != javafx.animation.Animation.Status.RUNNING) {
                        previewDelay.playFromStart();
                    }
                } else if (failure != null) {
                    showPreviewError(tr, failure.getCause() == null ? failure : failure.getCause());
                } else {
                    showPreview(viewport, tr, preview);
                }
            }));
        } catch (IllegalArgumentException | GeometryException invalid) {
            showPreviewError(tr, invalid);
        }
    }

    private void showPreview(Viewport viewport, TranslationService tr, DocumentController.RevolutionPreview preview) {
        var diagnostic = preview.diagnostic();
        if (diagnostic == null) {
            viewport.showRevolutionPreview(preview.meshes());
            previewValid.set(true);
            return;
        }
        if (GeometryException.REVOLUTION_ZERO_VOLUME.equals(diagnostic.messageKey())) {
            rejectedAxes.add(axis.getValue());
            refreshAxes();
        }
        previewError.setText(tr.tryTranslate(diagnostic.messageKey())
                .orElseGet(() -> UiText.sketchProfileIssue(tr, diagnostic.message())));
    }

    private void showPreviewError(TranslationService tr, Throwable failure) {
        if (failure instanceof GeometryException geometry
                && !geometry.getMessageKey().isEmpty()) {
            previewError.setText(tr.translate(geometry.getMessageKey()));
            return;
        }
        previewError.setText(UiText.sketchProfileIssue(tr, java.util.Objects.toString(failure.getMessage(), "")));
    }

    void stopPreview() {
        closed = true;
        previewDelay.stop();
    }

    List<Feature> history() {
        return history;
    }

    void pickDatum(String id) {
        var reference = new AxisReference(new Input(Selection.DATUM, id, "", 0, ORIGIN));
        if (axis.getItems().contains(reference)) axis.setValue(reference);
    }

    boolean pickSketchLine(String id, String entityId) {
        var line = new SketchLine(id, entityId);
        if (!axis.getItems().contains(line)) return false;
        axis.setValue(line);
        return true;
    }

    void pick(String id, int index, Selection selection) {
        if (index < 0) {
            profile.getItems().stream()
                    .filter(item -> item instanceof SketchProfile sketch
                            && sketch.profile().sketchId().equals(id))
                    .findFirst()
                    .ifPresent(profile::setValue);
            return;
        }
        build.bodies().stream().filter(body -> body.id().equals(id)).findFirst().ifPresent(body -> {
            var input = new Input(
                    selection, body.output().featureId(), body.output().outputName(), index, ORIGIN);
            if (selection == Selection.FACE && profile.getItems().contains(new PlanarFace(input))) {
                profile.setValue(new PlanarFace(input));
            } else if (axis.getItems().contains(new AxisReference(input))) {
                axis.setValue(new AxisReference(input));
            }
        });
    }
}
