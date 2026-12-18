package dev.voxelbrew.gui;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.geometry.Bounds;
import dev.voxelbrew.api.model.mesh.MeshData;
import dev.voxelbrew.engine.model.BodyExtrusion;
import dev.voxelbrew.engine.sketch.Sketches;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import javafx.beans.property.ReadOnlyLongProperty;
import javafx.beans.property.ReadOnlyLongWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Point3D;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.*;
import javafx.scene.text.Text;
import javafx.scene.transform.Affine;
import javafx.scene.transform.Rotate;
import javafx.scene.transform.Translate;
import lombok.NonNull;

/** Z-up CAD coordinates map to FX (x,-z,y); camera orbit never changes model coordinates. */
public final class Viewport extends StackPane {
    private final Group bodies = new Group(),
            outlines = new Group(),
            sketches = new Group(),
            aids = new Group(),
            revolutionPreview = new Group(),
            world = new Group();
    private final Rotate tilt = new Rotate(ViewOrientation.HOME.tilt(), Rotate.X_AXIS);
    private final Rotate orbit = new Rotate(ViewOrientation.HOME.orbit(), Rotate.Y_AXIS);
    private final Translate center = new Translate(), pan = new Translate();

    private final PerspectiveCamera camera = new PerspectiveCamera(true);
    private final MeshView groundGrid = new MeshView();
    private final List<GridAxis> axes = List.of(
            new GridAxis("x", toView(1, 0, 0), "#bb6666"),
            new GridAxis("y", toView(0, 1, 0), "#55a184"),
            new GridAxis("z", toView(0, 0, 1), "#5b86d6"));

    private final Map<String, MeshView> bodyViews = new LinkedHashMap<>();
    private final Map<String, DocumentController.Body> shownBodies = new LinkedHashMap<>();
    private final Set<String> hiddenPlanes = new HashSet<>();
    private final Set<String> hiddenBodies = new HashSet<>();
    private final Map<String, Boolean> sketchVisibilityOverrides = new HashMap<>();
    private final Set<String> availableSketches = new HashSet<>();
    private final Set<String> visibleSketches = new HashSet<>();
    private final ReadOnlyLongWrapper visibilityRevision = new ReadOnlyLongWrapper();
    private final java.util.Set<String> dirtyEdges = new java.util.HashSet<>();

    private final Map<String, MeshView> edgeViews = new LinkedHashMap<>();

    private final Map<String, TechnicalEdges> edgeData = new LinkedHashMap<>();

    private final SubScene scene;

    private final ReadOnlyObjectWrapper<ViewOrientation> orientation =
            new ReadOnlyObjectWrapper<>(ViewOrientation.HOME);

    private final ViewCube viewCube;
    private final DrawingDimensions drawingDimensions;

    private final TranslationService translations;

    private final javafx.scene.layout.Pane planeLabels = new javafx.scene.layout.Pane();
    private final Map<GridAxis, Text> axisLabels = new LinkedHashMap<>();

    private final Map<javafx.scene.control.Label, Point3D> originLabels = new LinkedHashMap<>();

    private final java.util.ArrayList<SketchPick> sketchPicks = new java.util.ArrayList<>();
    private final Map<SketchDisplay, SketchOverlay> constrainedOverlays = new LinkedHashMap<>();

    private final Group handle = new Group();
    private final Group analysisOverlay = new Group();
    private final Map<String, Group> analysisBodies = new LinkedHashMap<>();
    private final Map<String, SweepHandle> sweepHandles = new LinkedHashMap<>();
    private final Group profileHighlights = new Group();
    private final javafx.scene.canvas.Canvas sketchCanvas = new javafx.scene.canvas.Canvas();

    private final Group planeTargets = new Group(), faceHighlight = new Group(), selectedEdges = new Group();

    private final Map<String, double[]> edgeSamples = new LinkedHashMap<>();

    private final ConstructionView construction = new ConstructionView(), constructionPreview = new ConstructionView();

    private Rendering.Style rendering = Rendering.Style.SHADED;
    private List<Path> profileCurves = List.of();

    private boolean dark, edgesPending;
    private boolean showViewCube = true;

    private boolean showDrawingDimensions;
    private Bounds modelBounds;
    private String selectedEdgeBody;

    private Map<String, MeshData> currentMeshes = Map.of();

    private double lastX, lastY;

    private boolean primaryOrbit;
    private Point3D orbitPivot;

    private double distance = 180;
    private CameraView beforeProfileEdit;

    private BiConsumer<String, Integer> selection = (id, face) -> {};

    private BiConsumer<String, Integer> edgeSelection = (id, edge) -> {};
    private java.util.function.BiPredicate<String, String> sketchEntitySelection = (id, entity) -> false;

    private boolean edgePickEnabled;

    private String selected;
    private java.util.Set<String> highlightedBodies = java.util.Set.of();

    private List<Feature> shownSketches = List.of();

    private String shownSketchSelection;

    private SketchPick pressedSketch;
    private java.util.function.BiPredicate<String, String> sweepSketchPick;
    private SweepAnalysis analysisMode = SweepAnalysis.NONE;
    private SweepAnalysis.ReflectionView reflectionView;
    private Map<String, dev.voxelbrew.engine.geometry.SurfaceAnalysis> analysisData = Map.of();

    private Map<String, Group> shownPlanes = Map.of();
    private Consumer<Point3D> planeClick;

    private double planeZ;

    private Consumer<MouseEvent> extrusionPick;
    private java.util.function.BiPredicate<DocumentController.Body, Integer> extrusionStartFacePick;
    private java.util.function.Predicate<String> extrusionStartDatumPick;
    private java.util.Set<String> extrusionStartSourceBodies = java.util.Set.of();

    private double handleDistance;

    private Point3D handleAnchor, handleSketchAnchor, handleNormal;

    private BiConsumer<String, Integer> planeHover;

    private String highlightedBody;

    private int highlightedFace = -1;

    private Map<String, dev.voxelbrew.api.model.BodyStyle> bodyStyles = Map.of();

    enum VisibilityKind {
        BODY,
        SKETCH,
        PLANE
    }

    private record SketchPick(String featureId, String entityId, Point3D a, Point3D b) {}

    private record SketchDisplay(String id, boolean selected, boolean outline) {}

    private record SketchOverlay(Group group, List<SketchPick> picks) {}

    private record CameraView(ViewOrientation orientation, Point3D center, Point3D pan, double distance) {}

    private final class SweepHandle {
        private final Sphere tip = new Sphere(.8, 12);
        private final DoubleConsumer change;
        private double[] trace;
        private double fraction;

        private SweepHandle(String id, Color color, DoubleConsumer change) {
            this.change = change;
            tip.setId(id);
            tip.setMaterial(new PhongMaterial(color));
            tip.setDepthTest(DepthTest.DISABLE);
            tip.setOnMousePressed(MouseEvent::consume);
            tip.setOnMouseReleased(MouseEvent::consume);
            tip.setOnMouseDragged(this::drag);
        }

        private void position(double[] points, double next) {
            trace = points;
            fraction = next;
            double index = (trace.length / 3.0 - 1) * fraction;
            int segment = Math.min((int) index, trace.length / 3 - 2);
            var a = point(segment);
            var b = point(segment + 1);
            var p = a.add(b.subtract(a).multiply(index - segment));
            var view = toView(p.getX(), p.getY(), p.getZ());
            tip.setTranslateX(view.getX());
            tip.setTranslateY(view.getY());
            tip.setTranslateZ(view.getZ());
        }

        private Point3D point(int index) {
            int offset = index * 3;
            return new Point3D(trace[offset], trace[offset + 1], trace[offset + 2]);
        }

        private void drag(MouseEvent event) {
            int segments = trace.length / 3 - 1;
            double best = Double.POSITIVE_INFINITY;
            double next = fraction;
            var cursor = new javafx.geometry.Point2D(event.getScreenX(), event.getScreenY());
            for (int i = 0; i < segments; i++) {
                var a = modelToScreen(point(i));
                var b = modelToScreen(point(i + 1));
                if (a == null || b == null) continue;
                var span = b.subtract(a);
                double length = span.dotProduct(span);
                if (length < 1e-6) continue;
                double t = Math.clamp(cursor.subtract(a).dotProduct(span) / length, 0, 1);
                double gap = cursor.distance(a.add(span.multiply(t)));
                if (gap < best) {
                    best = gap;
                    next = (i + t) / segments;
                }
            }
            next = Math.clamp(next, 0.0001, 1);
            if (next != fraction) {
                position(trace, next);
                change.accept(next);
            }
            event.consume();
        }
    }

    public static Point3D toView(double x, double y, double z) {
        return new Point3D(x, -z, y);
    }

    public static Point3D toModel(Point3D p) {
        return new Point3D(p.getX(), p.getZ(), -p.getY());
    }

    /** Convert a CAD placement to FX axes without changing handedness or millimeter scale. */
    static Affine viewTransform(dev.voxelbrew.api.model.Transform frame) {
        var m = frame.matrix();
        return new Affine(m[0], -m[2], m[1], m[3], -m[8], m[10], -m[9], -m[11], m[4], -m[6], m[5], m[7]);
    }

    private static Point3D sketchPoint(Feature.Plane plane, dev.voxelbrew.api.model.sketch.SketchGeometry.Vec point) {
        var model = plane.frame().apply(point.x(), point.y(), plane.offsetZ() + .04);
        return new Point3D(model[0], model[1], model[2]);
    }

    private static Point3D transformPoint(Transform transform, Point3D point) {
        var result = transform.apply(point.getX(), point.getY(), point.getZ());
        return new Point3D(result[0], result[1], result[2]);
    }

    static Cylinder line(Point3D a, Point3D b, double radius, Color color) {
        Point3D delta = b.subtract(a), middle = a.midpoint(b);
        var line = new Cylinder(radius, delta.magnitude(), 6);
        line.setMaterial(new PhongMaterial(color));
        line.setTranslateX(middle.getX());
        line.setTranslateY(middle.getY());
        line.setTranslateZ(middle.getZ());
        Point3D axis = Rotate.Y_AXIS.crossProduct(delta);
        double angle = Rotate.Y_AXIS.angle(delta);
        if (axis.magnitude() > 1e-9) line.getTransforms().add(new Rotate(angle, axis));
        return line;
    }

    private static void pickOriginTarget(Node target, Runnable choose) {
        target.setCursor(Cursor.HAND);
        target.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                choose.run();
                e.consume();
            }
        });
    }

    private static MeshView meshView(MeshData data) {
        var mesh = new TriangleMesh();
        float[] points = new float[data.vertexCount() * 3];
        for (int v = 0; v < data.vertexCount(); v++) {
            var p = toView(data.coordinate(v, 0), data.coordinate(v, 1), data.coordinate(v, 2));
            points[3 * v] = (float) p.getX();
            points[3 * v + 1] = (float) p.getY();
            points[3 * v + 2] = (float) p.getZ();
        }
        int[] faces = new int[data.triangleCount() * 6];
        for (int t = 0; t < data.triangleCount(); t++) {
            for (int c = 0; c < 3; c++) faces[6 * t + 2 * c] = data.vertexIndex(t, c);
        }
        mesh.getPoints().setAll(points);
        mesh.getTexCoords().setAll(0, 0);
        mesh.getFaces().setAll(faces);
        mesh.getFaceSmoothingGroups().setAll(new int[data.triangleCount()]);
        var result = new MeshView(mesh);
        result.setCullFace(CullFace.BACK);
        result.setMaterial(new PhongMaterial(Color.web("#91a8b9")));
        return result;
    }

    private static void addProfileHighlight(
            Group group, dev.voxelbrew.api.model.sketch.SketchGeometry geometry, double offset) {
        try {
            group.getChildren()
                    .add(profileHighlight(
                            dev.voxelbrew.engine.sketch.SketchProfiles.profileContours(geometry), offset));
        } catch (IllegalArgumentException incompleteProfile) {
            // An open sketch still displays its curves.
        }
    }

    private static Path profileHighlight(
            List<List<dev.voxelbrew.api.model.sketch.SketchGeometry.Vec>> rings, double offset) {
        var fill = new Path();
        for (var ring : rings) {
            var first = ring.getFirst();
            fill.getElements().add(new MoveTo(first.x(), first.y()));
            for (var point : ring.subList(1, ring.size())) {
                fill.getElements().add(new LineTo(point.x(), point.y()));
            }
            fill.getElements().add(new ClosePath());
        }
        fill.setFillRule(FillRule.EVEN_ODD);
        fill.setStroke(null);
        fill.setFill(Color.web("#eead48", 0.52));
        fill.setMouseTransparent(true);
        fill.getStyleClass().add("sketch-profile-highlight");
        fill.getTransforms().add(new Rotate(90, Rotate.X_AXIS));
        fill.setTranslateY(-offset - 0.035);
        return fill;
    }

    private static List<SketchStrokes.Segment> sketchSegments(
            List<dev.voxelbrew.api.model.sketch.SketchGeometry.Entity> curves, boolean construction) {
        var segments = new java.util.ArrayList<SketchStrokes.Segment>();
        for (var curve : curves) {
            var points = curve.sample();
            for (int i = 1; i < points.size(); i++) {
                if (construction && i % 4 >= 2) continue;
                var a = points.get(i - 1);
                var b = points.get(i);
                if (a.distance(b) < 1e-9) continue;
                segments.add(new SketchStrokes.Segment(a, b));
            }
        }
        return segments;
    }

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "The viewport shares the window's translation service.")
    public Viewport(TranslationService translations) {
        this.translations = translations;
        setId("viewport");
        setMinSize(300, 250);
        world.getChildren()
                .addAll(
                        aids,
                        bodies,
                        analysisOverlay,
                        outlines,
                        revolutionPreview,
                        profileHighlights,
                        sketches,
                        handle,
                        planeTargets,
                        faceHighlight,
                        selectedEdges,
                        construction,
                        constructionPreview);
        outlines.setMouseTransparent(true);
        revolutionPreview.setMouseTransparent(true);
        revolutionPreview.setId("revolution-preview");
        outlines.setDepthTest(DepthTest.ENABLE);
        faceHighlight.setMouseTransparent(true);
        faceHighlight.setDepthTest(DepthTest.DISABLE);
        selectedEdges.setMouseTransparent(true);
        selectedEdges.setDepthTest(DepthTest.DISABLE);
        constructionPreview.setDepthTest(DepthTest.DISABLE);
        constructionPreview.setId("construction-draft");
        world.getTransforms().addAll(pan, tilt, orbit, center);
        scene = new SubScene(
                new Group(world, new AmbientLight(Color.WHITE)), 800, 600, true, SceneAntialiasing.BALANCED);
        scene.setId("viewport-scene");
        scene.setCamera(camera);
        camera.setNearClip(0.01);
        camera.setFarClip(100000);
        camera.setTranslateZ(-distance);
        camera.setFieldOfView(35);
        scene.widthProperty().bind(widthProperty());
        scene.heightProperty().bind(heightProperty());
        planeLabels.setPickOnBounds(false);
        var axisOverlay = new javafx.scene.layout.Pane();
        axisOverlay.setMouseTransparent(true);
        axisOverlay.visibleProperty().bind(aids.visibleProperty());
        for (var axis : axes) {
            var label = new Text(axis.getAccessibleText());
            label.setId(axis.getId() + "-label");
            label.setManaged(false);
            label.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
            label.setFill(((PhongMaterial) axis.getMaterial()).getDiffuseColor());
            axisLabels.put(axis, label);
            axisOverlay.getChildren().add(label);
        }
        sketchCanvas.setManaged(false);
        sketchCanvas.setMouseTransparent(true);
        drawingDimensions = new DrawingDimensions(translations.currentLocale());
        getChildren().addAll(scene, sketchCanvas, drawingDimensions, axisOverlay, planeLabels);
        world.localToSceneTransformProperty().addListener((o, a, b) -> {
            positionPlaneLabels();
            requestLayout();
            scheduleEdges();
        });
        camera.translateZProperty().addListener((o, a, b) -> {
            positionPlaneLabels();
            requestLayout();
            scheduleEdges();
        });
        scene.heightProperty().addListener((o, a, b) -> scheduleEdges());
        viewCube =
                new ViewCube(this::setOrientation, this::orbitBy, this::home, () -> fit(currentMeshes), translations);
        StackPane.setAlignment(viewCube, Pos.TOP_RIGHT);
        StackPane.setMargin(viewCube, new Insets(8));
        getChildren().add(viewCube);
        setDark(false);
        grid();
        installPanHandlers();
        scene.setOnMousePressed(this::beginOrbit);
        scene.setOnMouseDragged(e -> {
            double dx = e.getSceneX() - lastX, dy = e.getSceneY() - lastY;
            lastX = e.getSceneX();
            lastY = e.getSceneY();
            if (primaryOrbit && e.isPrimaryButtonDown() && planeClick == null && !e.isStillSincePress()) {
                scene.setCursor(Cursor.CLOSED_HAND);
                orbitAtPress(dx, dy);
                e.consume();
            }
        });
        scene.setOnMouseReleased(e -> {
            primaryOrbit = false;
            orbitPivot = null;
            scene.setCursor(Cursor.DEFAULT);
        });
        scene.setOnScroll(e -> {
            distance = Math.clamp(distance * Math.exp(-e.getDeltaY() * 0.0015), 2, 100000);
            camera.setTranslateZ(-distance);
            e.consume();
        });
        scene.addEventFilter(MouseEvent.MOUSE_CLICKED, this::pickSketchOnClick);
    }

    private void pickSketchOnClick(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || !e.isStillSincePress()) return;
        if (extrusionStartFacePick != null && pickExtrusionReference(e)) return;
        if (extrusionPick != null) {
            extrusionPick.accept(e);
            e.consume();
        } else if (planeClick != null) {
            var local = scene.screenToLocal(e.getScreenX(), e.getScreenY());
            var point = pointOnPlane(local.getX(), local.getY(), planeZ);
            if (point != null) planeClick.accept(point);
            e.consume();
        } else if (pressedSketch != null) {
            var picked = pressedSketch;
            pressedSketch = null;
            if (!pickSketchEntity(picked.featureId(), picked.entityId())) {
                selection.accept(picked.featureId(), -1);
            }
            e.consume();
        }
    }

    private boolean pickExtrusionReference(MouseEvent event) {
        var pick = event.getPickResult();
        var node = pick.getIntersectedNode();
        if (node instanceof MeshView view && view.getParent() == bodies && pick.getIntersectedFace() >= 0) {
            var body = shownBodies.get(view.getId().substring("body-".length()));
            if (body != null && extrusionStartFacePick.test(body, body.mesh().faceIndex(pick.getIntersectedFace()))) {
                event.consume();
                return true;
            }
        }
        for (var hit = node; hit != null; hit = hit.getParent()) {
            if (hit == planeTargets || hit == handle) return true;
            if (hit.getParent() == construction
                    && hit.getId() != null
                    && extrusionStartDatumPick.test(hit.getId().substring("construction-".length()))) {
                event.consume();
                return true;
            }
        }
        return false;
    }

    QuickMenu quickMenu(
            Parent theme,
            java.util.function.Supplier<QuickMenu.Content> content,
            java.util.function.Supplier<List<QuickMenu.Action>> workspaces) {
        return new QuickMenu(
                scene,
                KeyboardShortcuts.Scope.DESIGN,
                theme,
                translations,
                content,
                workspaces,
                (dx, dy) -> {
                    primaryOrbit = false;
                    pressedSketch = null;
                    pan.setX(pan.getX() + dx * distance / 700);
                    pan.setY(pan.getY() + dy * distance / 700);
                },
                target -> true);
    }

    private boolean isNavigationBackground(Node picked) {
        for (Node node = picked; node != null; node = node.getParent()) {
            if (node == bodies || node == sketches || node == handle || node == planeTargets) return false;
        }
        return true;
    }

    /** Thin visible curves remain pickable despite native mouse rounding and viewport resizing. */
    private SketchPick nearbySketch(double x, double y) {
        return nearbySketchCurve(x, y, (sketch, entity) -> true);
    }

    private SketchPick nearbySketchCurve(double x, double y, java.util.function.BiPredicate<String, String> eligible) {
        if (sketches.isMouseTransparent() || !sketches.isVisible()) return null;
        double nearest = 4 * 4; // logical screen pixels, independent of zoom and CAD millimeters
        SketchPick picked = null;
        for (var candidate : sketchPicks) {
            if (!eligible.test(candidate.featureId(), candidate.entityId())) continue;
            if (!inFrontOfCamera(candidate.a()) || !inFrontOfCamera(candidate.b())) continue;
            var a = modelToScreen(candidate.a());
            var b = modelToScreen(candidate.b());
            if (a == null || b == null) continue;
            double dx = b.getX() - a.getX(), dy = b.getY() - a.getY();
            double lengthSquared = dx * dx + dy * dy;
            double t = lengthSquared == 0
                    ? 0
                    : Math.clamp(((x - a.getX()) * dx + (y - a.getY()) * dy) / lengthSquared, 0, 1);
            double px = x - a.getX() - t * dx, py = y - a.getY() - t * dy;
            double squared = px * px + py * py;
            if (squared < nearest) {
                nearest = squared;
                picked = candidate;
            }
        }
        return picked;
    }

    private boolean inFrontOfCamera(Point3D model) {
        var point = camera.sceneToLocal(world.localToScene(toView(model.getX(), model.getY(), model.getZ())));
        return point.getZ() >= camera.getNearClip() && point.getZ() <= camera.getFarClip();
    }

    public void onSelection(BiConsumer<String, Integer> listener) {
        selection = listener;
    }

    public void onEdgeSelection(BiConsumer<String, Integer> listener) {
        edgeSelection = listener;
    }

    void pickSweepSketch(java.util.function.BiPredicate<String, String> picker) {
        sweepSketchPick = picker;
    }

    void onSketchEntitySelection(java.util.function.BiPredicate<String, String> listener) {
        sketchEntitySelection = listener;
    }

    public void pickEdges(boolean enabled) {
        edgePickEnabled = enabled;
    }

    public void highlightSelectedEdges(String body, java.util.Set<Integer> indices) {
        selectedEdgeBody = body;
        selectedEdges.setVisible(!hiddenBodies.contains(body));
        selectedEdges.getChildren().clear();
        var samples = edgeSamples.get(body);
        if (samples == null) return;
        for (int i = 4; i < samples.length; i += 4) {
            if (samples[i] != samples[i - 4] || !indices.contains((int) samples[i])) continue;
            var a = toView(samples[i - 3], samples[i - 2], samples[i - 1]);
            var b = toView(samples[i + 1], samples[i + 2], samples[i + 3]);
            if (a.distance(b) > 1e-9) selectedEdges.getChildren().add(line(a, b, .2, Color.web("#f3ad3d")));
        }
    }

    private int nearbyEdge(double[] samples, java.util.List<Integer> allowed, double x, double y) {
        int closest = -1;
        double best = 7 * 7;
        for (int i = 4; i < samples.length; i += 4) {
            if (samples[i] != samples[i - 4]) continue;
            if (!allowed.contains((int) samples[i])) continue;
            var a = modelToScreen(new Point3D(samples[i - 3], samples[i - 2], samples[i - 1]));
            var b = modelToScreen(new Point3D(samples[i + 1], samples[i + 2], samples[i + 3]));
            if (a == null || b == null) continue;
            double dx = b.getX() - a.getX(), dy = b.getY() - a.getY();
            double length = dx * dx + dy * dy;
            double t = length == 0 ? 0 : Math.clamp(((x - a.getX()) * dx + (y - a.getY()) * dy) / length, 0, 1);
            double squared = Math.pow(x - a.getX() - t * dx, 2) + Math.pow(y - a.getY() - t * dy, 2);
            if (squared < best) {
                best = squared;
                closest = (int) samples[i];
            }
        }
        return closest;
    }

    public void showConstruction(
            java.util.Map<String, dev.voxelbrew.api.model.construction.ConstructionGeometry.Datum> values,
            Consumer<String> selected) {
        shownPlanes = construction.show(values, selected);
        applyPlaneVisibility();
    }

    public void previewConstruction(dev.voxelbrew.api.model.construction.ConstructionGeometry.Datum value) {
        constructionPreview.preview(value);
    }

    void showRevolutionPreview(Map<String, MeshData> results) {
        var visible = results.entrySet().stream()
                .filter(entry -> !hiddenBodies.contains(entry.getKey()))
                .map(entry -> {
                    var view = meshView(entry.getValue());
                    view.setId("revolution-preview-" + entry.getKey());
                    view.setMaterial(new PhongMaterial(Color.web("#efb865")));
                    return view;
                })
                .toList();
        revolutionPreview.getChildren().setAll(visible);
        // Keep the source topology pickable while showing the result in its place.
        bodyViews.forEach((id, view) -> view.setOpacity(results.containsKey(id) ? 0 : 1));
        edgeViews.forEach((id, view) -> view.setOpacity(results.containsKey(id) ? 0 : 1));
    }

    void showConstructionTargets(IntPredicate planes, IntPredicate axis, IntConsumer pickPlane, IntConsumer pickAxis) {
        stopPlaneSelection();
        var planeNames = List.of("YZ", "XZ", "XY");
        showOriginPlaneTargets(
                name -> planes.test(planeNames.indexOf(name)),
                plane -> {
                    var name = plane.id().substring("origin-".length()).toUpperCase(java.util.Locale.ROOT);
                    pickPlane.accept(planeNames.indexOf(name));
                },
                "construction.select");
        for (int i = 0; i < axes.size(); i++) {
            int index = i;
            if (!axis.test(index)) continue;
            var gridAxis = axes.get(index);
            var name = gridAxis.getAccessibleText();
            var color = ((PhongMaterial) gridAxis.getMaterial()).getDiffuseColor();
            var end = new Point3D(i == 0 ? 34 : 0, i == 1 ? 34 : 0, i == 2 ? 34 : 0);
            var target = line(Point3D.ZERO, toView(end.getX(), end.getY(), end.getZ()), .55, color);
            target.setId("construction-axis-" + name.toLowerCase(java.util.Locale.ROOT));
            pickOriginTarget(target, () -> pickAxis.accept(index));
            planeTargets.getChildren().add(target);
            originLabel(
                    name,
                    target.getId() + "-label",
                    "#" + color.toString().substring(2, 8),
                    end,
                    () -> pickAxis.accept(index));
        }
        requestLayout();
    }

    private javafx.scene.control.Label originLabel(
            String name, String id, String color, Point3D anchor, Runnable choose) {
        var label = new javafx.scene.control.Label(name);
        label.setId(id);
        label.getStyleClass().add("sketch-plane-label");
        label.setStyle("-fx-border-color: " + color + ";");
        label.setManaged(false);
        pickOriginTarget(label, choose);
        originLabels.put(label, anchor);
        planeLabels.getChildren().add(label);
        return label;
    }

    public void drawOnPlane(double z, Consumer<Point3D> listener) {
        planeZ = z;
        planeClick = listener;
    }

    public void stopDrawing() {
        planeClick = null;
    }

    public void pickSketchPlane(Consumer<Feature.Plane> choose, BiConsumer<String, Integer> hover) {
        stopPlaneSelection();
        planeHover = hover;
        sketches.setMouseTransparent(true);
        home();
        showOriginPlaneTargets(name -> true, choose, "help.choose-plane");
    }

    void pickExtrusionStartPlane(
            java.util.function.Predicate<String> originAvailable,
            Consumer<Feature.Plane> origin,
            java.util.function.Predicate<String> datum,
            java.util.function.BiPredicate<DocumentController.Body, Integer> face,
            BiConsumer<String, Integer> hover,
            java.util.Set<String> sourceBodies) {
        stopPlaneSelection();
        extrusionStartFacePick = face;
        extrusionStartDatumPick = datum;
        extrusionStartSourceBodies = java.util.Set.copyOf(sourceBodies);
        planeHover = hover;
        pressedSketch = null;
        bodyViews.forEach((id, view) -> view.setMouseTransparent(!sourceBodies.contains(id)));
        showOriginPlaneTargets(originAvailable, origin, "help.choose-plane");
    }

    private void showOriginPlaneTargets(
            java.util.function.Predicate<String> originAvailable, Consumer<Feature.Plane> choose, String helpKey) {
        String[] names = {"XY", "XZ", "YZ"};
        String[] colors = {"#df9e35", "#5297d8", "#42a783"};
        for (int i = 0; i < names.length; i++) {
            if (!originAvailable.test(names[i])) continue;
            var plane = Feature.Plane.origin(names[i]);
            var color = Color.web(colors[i]);
            var mesh = new TriangleMesh();
            mesh.getPoints().setAll(2, 0, 2, 30, 0, 2, 30, 0, 30, 2, 0, 30);
            mesh.getTexCoords().setAll(0, 0);
            mesh.getFaces().setAll(0, 0, 1, 0, 2, 0, 0, 0, 2, 0, 3, 0);
            var face = new MeshView(mesh);
            face.setCullFace(CullFace.NONE);
            face.setId("sketch-plane-" + names[i].toLowerCase(java.util.Locale.ROOT));
            face.setMaterial(new PhongMaterial(color.deriveColor(0, 1, 1, .32)));
            var group = new Group(face);
            group.getTransforms().add(viewTransform(plane.frame()));
            Point3D[] corners = {
                new Point3D(2, 0, 2), new Point3D(30, 0, 2), new Point3D(30, 0, 30), new Point3D(2, 0, 30)
            };
            for (int c = 0; c < 4; c++) {
                var edge = line(corners[c], corners[(c + 1) % 4], .10, color);
                edge.setMouseTransparent(true);
                group.getChildren().add(edge);
            }
            var p = plane.frame().apply(16, 16, 0);
            var label = originLabel(
                    names[i],
                    "sketch-plane-label-" + names[i].toLowerCase(java.util.Locale.ROOT),
                    colors[i],
                    new Point3D(p[0], p[1], p[2]),
                    () -> choose.accept(plane));
            UiHelp.describe(label, translations.translate(helpKey));
            face.setOnMouseEntered(e -> face.setMaterial(new PhongMaterial(color.deriveColor(0, 1, 1, .70))));
            face.setOnMouseExited(e -> face.setMaterial(new PhongMaterial(color.deriveColor(0, 1, 1, .32))));
            pickOriginTarget(face, () -> choose.accept(plane));
            planeTargets.getChildren().add(group);
        }
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        positionPlaneLabels();
        updateGrid();
        drawProfile();
        drawDimensions();
        updateSweepReflections();
    }

    private void drawDimensions() {
        boolean visible = showDrawingDimensions && rendering == Rendering.Style.TECHNICAL && beforeProfileEdit == null;
        drawingDimensions.setVisible(visible);
        if (!visible) return;
        var body = selected == null || hiddenBodies.contains(selected) ? null : shownBodies.get(selected);
        var bounds = body == null || body.mesh().vertexCount() == 0 ? modelBounds : body.bounds();
        var cube = viewCube.getBoundsInParent();
        drawingDimensions.resize(scene.getWidth(), scene.getHeight());
        drawingDimensions.draw(
                bounds,
                orientation.get(),
                model -> {
                    if (!inFrontOfCamera(model)) return null;
                    var screen = modelToScreen(model);
                    return screen == null ? null : drawingDimensions.screenToLocal(screen);
                },
                viewCube.isVisible()
                        ? new Rectangle2D(cube.getMinX(), cube.getMinY(), cube.getWidth(), cube.getHeight())
                        : Rectangle2D.EMPTY);
    }

    private void drawProfile() {
        boolean visible =
                !profileCurves.isEmpty() || !profileHighlights.getChildren().isEmpty();
        sketchCanvas.setVisible(visible);
        if (!visible) return;
        sketchCanvas.setWidth(scene.getWidth());
        sketchCanvas.setHeight(scene.getHeight());
        var gc = sketchCanvas.getGraphicsContext2D();
        gc.clearRect(0, 0, scene.getWidth(), scene.getHeight());
        double focalLength = scene.getHeight() / (2 * Math.tan(Math.toRadians(camera.getFieldOfView() / 2)));
        for (var node : profileHighlights.getChildren()) {
            if (node.isVisible()) drawProfilePath((Path) node, focalLength);
        }
        profileCurves.forEach(path -> drawProfilePath(path, focalLength));
    }

    // Project vector geometry before drawing so line width and antialiasing are in screen pixels.
    private void drawProfilePath(Path path, double focalLength) {
        var projection = path.getLocalToSceneTransform();
        var gc = sketchCanvas.getGraphicsContext2D();
        gc.beginPath();
        for (var element : path.getElements()) {
            boolean start = element instanceof MoveTo;
            Point3D point;
            if (element instanceof MoveTo move) {
                point = projection.transform(move.getX(), move.getY(), 0);
            } else if (element instanceof LineTo line) {
                point = projection.transform(line.getX(), line.getY(), 0);
            } else {
                gc.closePath();
                continue;
            }
            double depth = distance + point.getZ();
            if (depth < camera.getNearClip()) return;
            double x = scene.getWidth() / 2 + point.getX() * focalLength / depth;
            double y = scene.getHeight() / 2 + point.getY() * focalLength / depth;
            if (start) gc.moveTo(x, y);
            else gc.lineTo(x, y);
        }
        if (path.getFill() != null) {
            gc.setFillRule(path.getFillRule());
            gc.setFill(path.getFill());
            gc.fill();
        } else {
            gc.setStroke(path.getStroke());
            gc.setLineWidth(1.5);
            gc.stroke();
        }
    }

    private void positionPlaneLabels() {
        originLabels.forEach((label, pointInModel) -> {
            var screen = modelToScreen(pointInModel);
            if (screen == null) {
                label.setVisible(false);
                return;
            }
            var point = screenToLocal(screen);
            label.autosize();
            label.setVisible(point != null
                    && point.getX() >= 0
                    && point.getX() <= getWidth()
                    && point.getY() >= 0
                    && point.getY() <= getHeight());
            if (point != null) {
                label.relocate(point.getX() - label.getWidth() / 2, point.getY() - label.getHeight() / 2);
            }
        });
    }

    public void stopPlaneSelection() {
        planeTargets.getChildren().clear();
        originLabels.clear();
        planeLabels.getChildren().clear();
        highlightFace(null, -1);
        planeHover = null;
        extrusionStartFacePick = null;
        extrusionStartDatumPick = null;
        extrusionStartSourceBodies = java.util.Set.of();
        bodyViews.values().forEach(view -> view.setMouseTransparent(false));
        sketches.setMouseTransparent(false);
    }

    public void highlightFace(String body, int face) {
        if (java.util.Objects.equals(body, highlightedBody) && face == highlightedFace) return;
        highlightedBody = body;
        highlightedFace = face;
        faceHighlight.setVisible(!hiddenBodies.contains(body));
        faceHighlight.getChildren().clear();
        if (body == null) return;
        var data = currentMeshes.get(body);
        if (data == null || face < 0) return;
        var indices = new java.util.ArrayList<Integer>();
        for (int t = 0; t < data.triangleCount(); t++) {
            if (data.faceIndex(t) == face) {
                for (int c = 0; c < 3; c++) {
                    indices.add(data.vertexIndex(t, c));
                }
            }
        }
        if (indices.isEmpty()) return;
        var overlay = meshView(new MeshData(
                data.vertices(), indices.stream().mapToInt(Integer::intValue).toArray(), new int[indices.size() / 3]));
        overlay.setMaterial(new PhongMaterial(Color.web("#efa93e", .55)));
        overlay.setCullFace(CullFace.NONE);
        faceHighlight.getChildren().add(overlay);
    }

    javafx.geometry.Point2D modelToScreen(Point3D point) {
        return world.localToScreen(toView(point.getX(), point.getY(), point.getZ()));
    }

    javafx.geometry.Point2D handleScreenPosition() {
        return handle.getChildren().isEmpty()
                ? null
                : handle.getChildren().getLast().localToScreen(Point3D.ZERO);
    }

    public Point3D pointOnPlane(double x, double y, double z) {
        return pointOnPlane(x, y, z, Transform.IDENTITY);
    }

    private Point3D pointOnPlane(double x, double y, double z, Transform worldToPlane) {
        double scale = 2
                * Math.tan(dev.voxelbrew.api.model.units.Measurements.radians(camera.getFieldOfView() / 2))
                / scene.getHeight();
        Point3D a = toModel(world.parentToLocal(new Point3D(0, 0, -distance)));
        Point3D b = toModel(world.parentToLocal(
                new Point3D((x - scene.getWidth() / 2) * scale, (y - scene.getHeight() / 2) * scale, 1 - distance)));
        a = transformPoint(worldToPlane, a);
        b = transformPoint(worldToPlane, b);
        Point3D direction = b.subtract(a);
        if (Math.abs(direction.getZ()) < 1e-10) return null;
        double t = (z - a.getZ()) / direction.getZ();
        return t > 0 ? a.add(direction.multiply(t)) : null;
    }

    public void showSketches(List<Feature> features, String selectedSketch) {
        sketches.setDepthTest(planeClick == null && beforeProfileEdit == null ? DepthTest.INHERIT : DepthTest.DISABLE);
        if (shownSketches.equals(features)) {
            if (java.util.Objects.equals(shownSketchSelection, selectedSketch)) return;
        } else {
            constrainedOverlays.clear();
        }
        shownSketches = List.copyOf(features);
        shownSketchSelection = selectedSketch;
        renderSketches();
    }

    private void renderSketches() {
        var features = shownSketches;
        var selectedSketch = shownSketchSelection;
        sketches.getChildren().clear();
        availableSketches.clear();
        visibleSketches.clear();
        sketchPicks.clear();
        pressedSketch = null;
        String sourceSketch = features.stream()
                .filter(f -> f.id().equals(selectedSketch))
                .filter(BodyExtrusion::matches)
                .map(f -> BodyExtrusion.from(f).extrusion().profile().sketchId())
                .findFirst()
                .orElse(null);
        var consumed = consumedSketches(features);
        for (var feature : features) {
            if (feature instanceof Feature.Sketch sketch) {
                availableSketches.add(sketch.id());
                boolean outline = beforeProfileEdit != null || sketch.id().equals(sourceSketch);
                boolean autoVisible =
                        !consumed.contains(sketch.id()) || sketch.id().equals(selectedSketch) || outline;
                if (beforeProfileEdit == null && !sketchVisibilityOverrides.getOrDefault(sketch.id(), autoVisible)) {
                    continue;
                }
                visibleSketches.add(sketch.id());
                if (sketch.profile() instanceof Feature.Constrained constrained) {
                    var display = new SketchDisplay(sketch.id(), sketch.id().equals(selectedSketch), outline);
                    var overlay = constrainedOverlays.computeIfAbsent(
                            display, key -> constrainedOverlay(sketch, constrained.geometry(), key));
                    overlay.group().setId("sketch-overlay-" + sketch.id());
                    sketches.getChildren().add(overlay.group());
                    sketchPicks.addAll(overlay.picks());
                    continue;
                }
                showProfile(sketch, selectedSketch, outline);
            }
        }
        profileCurves = sketches.lookupAll(".sketch-curves").stream()
                .filter(Path.class::isInstance)
                .map(Path.class::cast)
                .toList();
        visibilityChanged();
        requestLayout();
    }

    ReadOnlyLongProperty visibilityRevisionProperty() {
        return visibilityRevision.getReadOnlyProperty();
    }

    private void visibilityChanged() {
        visibilityRevision.set(visibilityRevision.get() + 1);
    }

    private Set<String> availableIds(VisibilityKind kind) {
        return switch (kind) {
            case BODY -> shownBodies.keySet();
            case SKETCH -> availableSketches;
            case PLANE -> shownPlanes.keySet();
        };
    }

    boolean canToggleVisibility(VisibilityKind kind, String id) {
        var ids = availableIds(kind);
        return (kind != VisibilityKind.SKETCH || beforeProfileEdit == null)
                && (id == null ? !ids.isEmpty() : ids.contains(id));
    }

    boolean modelItemVisible(VisibilityKind kind, String id) {
        if (kind == VisibilityKind.SKETCH) {
            return id == null ? !visibleSketches.isEmpty() : visibleSketches.contains(id);
        }
        var ids = availableIds(kind);
        var hidden = kind == VisibilityKind.BODY ? hiddenBodies : hiddenPlanes;
        return id == null ? !hidden.containsAll(ids) : ids.contains(id) && !hidden.contains(id);
    }

    void toggleVisibility(VisibilityKind kind, String id) {
        if (!canToggleVisibility(kind, id)) return;
        boolean show = !modelItemVisible(kind, id);
        var ids = id == null ? availableIds(kind) : Set.of(id);
        if (kind == VisibilityKind.SKETCH) {
            ids.forEach(key -> sketchVisibilityOverrides.put(key, show));
            renderSketches();
            return;
        }
        var hidden = kind == VisibilityKind.BODY ? hiddenBodies : hiddenPlanes;
        if (show) hidden.removeAll(ids);
        else hidden.addAll(ids);
        if (kind == VisibilityKind.BODY) applyBodyVisibility();
        else applyPlaneVisibility();
    }

    private void applyPlaneVisibility() {
        shownPlanes.forEach((id, node) -> node.setVisible(!hiddenPlanes.contains(id)));
        visibilityChanged();
    }

    void captureModelVisibility(Map<String, String> settings, String prefix) {
        hiddenBodies.forEach(id -> settings.put(prefix + "body." + id, "false"));
        hiddenPlanes.forEach(id -> settings.put(prefix + "plane." + id, "false"));
        sketchVisibilityOverrides.forEach((id, show) -> settings.put(prefix + "sketch." + id, show.toString()));
    }

    void restoreModelVisibility(Map<String, String> settings, String prefix) {
        hiddenBodies.clear();
        hiddenPlanes.clear();
        sketchVisibilityOverrides.clear();
        String bodyPrefix = prefix + "body.";
        String planePrefix = prefix + "plane.";
        String sketchPrefix = prefix + "sketch.";
        settings.forEach((key, value) -> {
            if (key.startsWith(bodyPrefix) && value.equals("false")) {
                hiddenBodies.add(key.substring(bodyPrefix.length()));
            } else if (key.startsWith(planePrefix) && value.equals("false")) {
                hiddenPlanes.add(key.substring(planePrefix.length()));
            } else if (key.startsWith(sketchPrefix) && (value.equals("true") || value.equals("false"))) {
                sketchVisibilityOverrides.put(key.substring(sketchPrefix.length()), Boolean.valueOf(value));
            }
        });
        applyBodyVisibility();
        applyPlaneVisibility();
        renderSketches();
    }

    private java.util.Set<String> consumedSketches(List<Feature> features) {
        if (rendering != Rendering.Style.TECHNICAL) return java.util.Set.of();
        var consumed = new java.util.HashSet<String>();
        for (var feature : features) {
            if (BodyExtrusion.matches(feature)) {
                consumed.add(BodyExtrusion.from(feature).extrusion().profile().sketchId());
            } else if (dev.voxelbrew.engine.model.CutTargets.through(feature)) {
                var cut = dev.voxelbrew.engine.model.CutTargets.firstThroughCut(feature);
                consumed.add(cut.profile().sketchId());
            }
        }
        return consumed;
    }

    private SketchOverlay constrainedOverlay(
            Feature.Sketch sketch, dev.voxelbrew.api.model.sketch.SketchGeometry geometry, SketchDisplay display) {
        boolean chosen = display.selected();
        var group = new Group();
        var picks = new java.util.ArrayList<SketchPick>();
        group.getTransforms().add(viewTransform(sketch.plane().frame()));
        if (chosen) addProfileHighlight(group, geometry, sketch.plane().offsetZ());
        for (var entity : geometry.entities()) {
            if (Sketches.projected(entity.id())) continue;
            java.util.List<dev.voxelbrew.api.model.sketch.SketchGeometry.Entity> curves;
            try {
                curves = geometry.curves(entity);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            var segments = sketchSegments(curves, entity.construction());
            if (!segments.isEmpty()) {
                String stroke = entity.construction() ? "#8795a3" : "#2d839f";
                if (display.outline()) {
                    var path = new Path();
                    for (var segment : segments) {
                        path.getElements()
                                .addAll(
                                        new MoveTo(segment.a().x(), segment.a().y()),
                                        new LineTo(segment.b().x(), segment.b().y()));
                    }
                    group.getChildren().add(profileOutline(path, sketch.plane(), stroke));
                    continue;
                }
                for (var segment : segments) {
                    picks.add(new SketchPick(
                            sketch.id(),
                            entity.id(),
                            sketchPoint(sketch.plane(), segment.a()),
                            sketchPoint(sketch.plane(), segment.b())));
                }
                var view = meshView(SketchStrokes.mesh(segments, sketch.plane().offsetZ() + .04, chosen ? .14 : .075));
                view.getStyleClass().add("sketch-curves");
                view.setMaterial(new PhongMaterial(Color.web(chosen ? "#dc8d18" : stroke)));
                view.setUserData(entity.id());
                group.getChildren().add(view);
            }
        }
        group.setOnMouseClicked(e -> selectSketchGeometry(e, sketch.id()));
        return new SketchOverlay(group, List.copyOf(picks));
    }

    private void selectSketchGeometry(MouseEvent event, String sketchId) {
        if (event.getButton() != MouseButton.PRIMARY || !event.isStillSincePress()) return;
        var target = event.getPickResult().getIntersectedNode();
        if (target == null || !(target.getUserData() instanceof String entity) || !pickSketchEntity(sketchId, entity)) {
            selection.accept(sketchId, -1);
        }
        event.consume();
    }

    private boolean pickSketchEntity(String sketch, String entity) {
        return (sweepSketchPick != null && sweepSketchPick.test(sketch, entity))
                || sketchEntitySelection.test(sketch, entity);
    }

    private Path profileOutline(Path path, Feature.Plane plane, String stroke) {
        path.setFill(null);
        path.setStroke(Color.web(stroke));
        path.setDepthTest(DepthTest.DISABLE);
        path.getTransforms().add(new Rotate(90, Rotate.X_AXIS));
        path.setOpacity(0);
        path.setTranslateY(-plane.offsetZ());
        path.setMouseTransparent(true);
        path.getStyleClass().add("sketch-curves");
        return path;
    }

    void pickExtrusionRegion(Feature.Plane plane, Consumer<Point3D> pick) {
        var inverse = plane.placement().inverse();
        extrusionPick = event -> {
            var local = scene.screenToLocal(event.getScreenX(), event.getScreenY());
            var point = pointOnPlane(local.getX(), local.getY(), 0, inverse);
            if (point != null) pick.accept(point);
        };
    }

    void pickRibProfile(RibEditor editor) {
        extrusionPick = event -> {
            for (var node = event.getPickResult().getIntersectedNode(); node != null; node = node.getParent()) {
                if (node == handle) return;
            }
            var picked = nearbySketchCurve(event.getScreenX(), event.getScreenY(), editor::canPick);
            if (picked != null) {
                editor.pick(picked.featureId(), picked.entityId());
            } else if (event.getPickResult().getIntersectedNode() instanceof MeshView view
                    && view.getParent() == bodies) {
                var body = shownBodies.get(view.getId().substring("body-".length()));
                if (body != null) editor.pickTarget(body.output());
            }
        };
    }

    void toggleViewCube() {
        showViewCube = !showViewCube;
        viewCube.setVisible(showViewCube && beforeProfileEdit == null);
        requestLayout();
    }

    void isolateProfile(boolean isolate) {
        if (isolate == (beforeProfileEdit != null)) return;
        if (isolate) {
            beforeProfileEdit = new CameraView(
                    orientation.get(),
                    new Point3D(center.getX(), center.getY(), center.getZ()),
                    new Point3D(pan.getX(), pan.getY(), pan.getZ()),
                    distance);
        } else {
            var saved = beforeProfileEdit;
            beforeProfileEdit = null;
            setOrientation(saved.orientation());
            positionCamera(saved.center(), saved.pan(), saved.distance());
        }
        shownSketches = List.of();
        availableSketches.clear();
        visibleSketches.clear();
        constrainedOverlays.clear();
        sketches.getChildren().clear();
        sketchPicks.clear();
        profileCurves = List.of();
        aids.setVisible(!isolate && rendering != Rendering.Style.TECHNICAL);
        viewCube.setVisible(!isolate && showViewCube);
        bodies.setMouseTransparent(isolate);
        construction.setVisible(!isolate);
        visibilityChanged();
        requestLayout();
    }

    void frameProfile(Feature.Sketch sketch) {
        var frame = sketch.plane().frame().matrix();
        var direction = ViewOrientation.lookingFrom(frame[2], frame[6], frame[10]);
        profileHighlights.getTransforms().setAll(viewTransform(sketch.plane().frame()));
        setOrientation(direction);
        var bounds = sketches.getBoundsInLocal();
        if (bounds.isEmpty()) return;
        var middle = new Point3D(bounds.getCenterX(), bounds.getCenterY(), bounds.getCenterZ());
        var projected = tilt.createConcatenation(orbit).transform(bounds);
        double aspect = Math.max(1, scene.getWidth()) / Math.max(1, scene.getHeight());
        double span = Math.max(projected.getHeight(), projected.getWidth() / aspect);
        positionCamera(
                middle.multiply(-1),
                Point3D.ZERO,
                Math.max(2, .6 * span / Math.tan(Math.toRadians(camera.getFieldOfView() / 2))));
    }

    private void positionCamera(Point3D translation, Point3D offset, double depth) {
        center.setX(translation.getX());
        center.setY(translation.getY());
        center.setZ(translation.getZ());
        pan.setX(offset.getX());
        pan.setY(offset.getY());
        pan.setZ(offset.getZ());
        distance = depth;
        camera.setTranslateZ(-depth);
    }

    Path editingHighlight(Feature.Plane plane, List<List<dev.voxelbrew.api.model.sketch.SketchGeometry.Vec>> rings) {
        var path = profileHighlight(rings, plane.offsetZ());
        path.setOpacity(0);
        path.visibleProperty().addListener(observable -> requestLayout());
        profileHighlights.getChildren().add(path);
        requestLayout();
        return path;
    }

    void editingWholeHighlight(
            Feature.Sketch sketch,
            dev.voxelbrew.api.model.sketch.SketchGeometry geometry,
            javafx.beans.value.ObservableBooleanValue whole) {
        try {
            editingHighlight(sketch.plane(), dev.voxelbrew.engine.sketch.SketchProfiles.profileContours(geometry))
                    .visibleProperty()
                    .bind(whole);
        } catch (IllegalArgumentException incomplete) {
            // Individual regions can still be selected when the entire sketch cannot form a profile.
        }
    }

    void showExtrusionHandle(boolean visible) {
        handle.setVisible(visible);
    }

    public void clearHandle() {
        handle.setVisible(true);
        extrusionPick = null;
        profileHighlights.getChildren().clear();
        requestLayout();
        handle.getChildren().clear();
        sweepHandles.clear();
    }

    void sweepHandle(String id, double[] trace, double fraction, Color color, DoubleConsumer change) {
        if (trace.length < 6) {
            var removed = sweepHandles.remove(id);
            if (removed != null) handle.getChildren().remove(removed.tip);
            return;
        }
        var marker = sweepHandles.computeIfAbsent(id, key -> {
            var created = new SweepHandle(key, color, change);
            handle.getChildren().add(created.tip);
            return created;
        });
        marker.position(trace, fraction);
    }

    public void updateExtrusionDistance(double value) {
        handleDistance = value;
        if (handle.getChildren().isEmpty()) return;
        var tip = handle.getChildren().getLast();
        double end = value + Math.copySign(5, value);
        var endpoint = handleAnchor.add(handleNormal.multiply(end));
        tip.setTranslateX(endpoint.getX());
        tip.setTranslateY(endpoint.getY());
        tip.setTranslateZ(endpoint.getZ());
        var shaft = line(handleAnchor, endpoint, .35, Color.web("#f3ad3d"));
        shaft.setMouseTransparent(true);
        handle.getChildren().set(0, shaft);
    }

    void updateExtrusionHandle(double displacement, double distance) {
        if (handle.getChildren().isEmpty()) return;
        handleAnchor = handleSketchAnchor.add(handleNormal.multiply(displacement));
        updateExtrusionDistance(distance);
    }

    public void extrusionHandle(Feature.Sketch sketch, double value, DoubleConsumer preview, Runnable accept) {
        if (!handle.getChildren().isEmpty()) return;
        double x, y;
        if (sketch.profile() instanceof Feature.Rectangle r) {
            x = r.x() + r.width() / 2;
            y = r.y() + r.height() / 2;
        } else if (sketch.profile() instanceof Feature.Circle c) {
            x = c.centerX();
            y = c.centerY();
        } else {
            var geometry = ((Feature.Constrained) sketch.profile()).geometry();
            var points = geometry.entities().stream()
                    .flatMap(e -> geometry.curves(e).stream())
                    .flatMap(e -> e.sample().stream())
                    .toList();
            x = points.stream()
                    .mapToDouble(dev.voxelbrew.api.model.sketch.SketchGeometry.Vec::x)
                    .average()
                    .orElse(0);
            y = points.stream()
                    .mapToDouble(dev.voxelbrew.api.model.sketch.SketchGeometry.Vec::y)
                    .average()
                    .orElse(0);
        }
        distanceHandle(sketch.plane(), x, y, value, "extrusion-handle", preview, accept);
    }

    void ribHandle(RibEditor.Profile profile, double value, boolean reversed, DoubleConsumer update) {
        handle.getChildren().clear();
        profileHighlights.getChildren().clear();
        requestLayout();
        if (profile == null) return;
        var plane = profile.sketch().plane();
        var geometry = ((Feature.Constrained) profile.sketch().profile()).geometry();
        var path = new Path();
        for (var id : profile.open().entities()) {
            var points = geometry.entity(id).sample();
            var first = points.getFirst();
            path.getElements().add(new MoveTo(first.x(), first.y()));
            for (var point : points.subList(1, points.size())) {
                path.getElements().add(new LineTo(point.x(), point.y()));
            }
        }
        profileHighlights.getTransforms().setAll(viewTransform(plane.frame()));
        profileHighlights.getChildren().add(profileOutline(path, plane, "#dc8d18"));
        ribDirection(profile, reversed);
        var point = profile.open().handle();
        distanceHandle(profile.sketch().plane(), point.x(), point.y(), value, "rib-thickness-handle", update, () -> {});
    }

    void ribDirection(RibEditor.Profile profile, boolean reversed) {
        profileHighlights.getChildren().removeIf(node -> "rib-sweep-arrow".equals(node.getId()));
        if (profile == null) return;
        var chain = profile.open();
        var delta = chain.end().minus(chain.start());
        double span = Math.hypot(delta.x(), delta.y());
        double length = Math.clamp(span * .22, 3, 18);
        double scale = (reversed ? -length : length) / span;
        double dx = delta.y() * scale, dy = -delta.x() * scale;
        var anchor = chain.handle();
        double x = anchor.x(), y = anchor.y();
        var arrow = new Path(
                new MoveTo(x, y),
                new LineTo(x + dx, y + dy),
                new MoveTo(x + .72 * dx - .16 * dy, y + .72 * dy + .16 * dx),
                new LineTo(x + dx, y + dy),
                new LineTo(x + .72 * dx + .16 * dy, y + .72 * dy - .16 * dx));
        arrow.setId("rib-sweep-arrow");
        profileHighlights
                .getChildren()
                .add(profileOutline(arrow, profile.sketch().plane(), "#dc8d18"));
        requestLayout();
    }

    private void distanceHandle(
            Feature.Plane plane, double x, double y, double value, String id, DoubleConsumer preview, Runnable accept) {
        var point = plane.placement().apply(x, y, 0);
        var matrix = plane.frame().matrix();
        var anchor = toView(point[0], point[1], point[2]);
        handleSketchAnchor = anchor;
        handleAnchor = anchor;
        handleNormal = toView(matrix[2], matrix[6], matrix[10]);
        var tip = new Sphere(1.5, 12);
        tip.setId(id);
        tip.setMaterial(new PhongMaterial(Color.web("#f3ad3d")));
        var shaft = line(
                anchor, anchor.add(handleNormal.multiply(value + Math.copySign(5, value))), 0.35, Color.web("#f3ad3d"));
        shaft.setMouseTransparent(true);
        final double[] start = new double[5];
        tip.setOnMousePressed(e -> {
            start[0] = e.getScreenX();
            start[1] = e.getScreenY();
            start[2] = handleDistance;
            var a = world.localToScreen(handleAnchor);
            var b = world.localToScreen(handleAnchor.add(handleNormal));
            start[3] = b.getX() - a.getX();
            start[4] = b.getY() - a.getY();
            if (Math.hypot(start[3], start[4]) < .1) {
                start[3] = 0;
                start[4] = -Math.max(scene.getHeight(), 1) / distance;
            }
            e.consume();
        });
        tip.setOnMouseDragged(e -> {
            double next = start[2]
                    + ((e.getScreenX() - start[0]) * start[3] + (e.getScreenY() - start[1]) * start[4])
                            / (start[3] * start[3] + start[4] * start[4]);
            if (Math.abs(next) < 0.01) next = 0.01;
            updateExtrusionDistance(next);
            preview.accept(next);
            e.consume();
        });
        tip.setOnMouseReleased(e -> {
            accept.run();
            e.consume();
        });
        handle.getChildren().addAll(shaft, tip);
        updateExtrusionDistance(value);
    }

    public void setDark(boolean dark) {
        this.dark = dark;
        var background = Color.web(dark ? "#1e1f22" : "#f2f3f5");
        scene.setFill(rendering == Rendering.Style.TECHNICAL ? Color.WHITE : background);
        viewCube.setDark(dark);
    }

    Rendering.Style rendering() {
        return rendering;
    }

    boolean drawingDimensionsShown() {
        return showDrawingDimensions;
    }

    void showDrawingDimensions(boolean show) {
        showDrawingDimensions = show;
        requestLayout();
    }

    void setRendering(@NonNull Rendering.Style style) {
        rendering = style;
        boolean technical = style == Rendering.Style.TECHNICAL;
        aids.setVisible(!technical && beforeProfileEdit == null);
        requestLayout();
        setDark(dark);
        select(selected);
        var previousSketches = shownSketches;
        shownSketches = List.of();
        showSketches(previousSketches, shownSketchSelection);
        scheduleEdges();
    }

    public void showBodies(List<DocumentController.Body> evaluated) {
        var meshes = new LinkedHashMap<String, MeshData>();
        evaluated.forEach(body -> meshes.put(body.id(), body.mesh()));
        currentMeshes = Map.copyOf(meshes);
        shownBodies.keySet().retainAll(meshes.keySet());
        bodyViews.keySet().retainAll(meshes.keySet());
        edgeViews.keySet().retainAll(meshes.keySet());
        edgeData.keySet().retainAll(meshes.keySet());
        edgeSamples.keySet().retainAll(meshes.keySet());
        selectedEdges.getChildren().clear();
        for (var body : evaluated) {
            if (shownBodies.put(body.id(), body) == body) continue;
            edgeData.put(body.id(), body.edges());
            edgeSamples.put(body.id(), body.edgeSamples());
            var mesh = new TriangleMesh();
            mesh.getTexCoords().setAll(0, 0);
            var edges = new MeshView(mesh);
            edges.setId("outline-" + body.id());
            edges.setCullFace(CullFace.NONE);
            edgeViews.put(body.id(), edges);
            dirtyEdges.add(body.id());
            bodyViews.put(body.id(), bodyView(body));
        }
        bodies.getChildren().setAll(meshes.keySet().stream().map(bodyViews::get).toList());
        outlines.getChildren()
                .setAll(meshes.keySet().stream().map(edgeViews::get).toList());
        applyBodyVisibility();
        select(selected);
        queueEdges();
    }

    Feature.BodyRef displayedBodyOutput(String id) {
        var body = shownBodies.get(id);
        return body == null ? null : body.output();
    }

    private void applyBodyVisibility() {
        bodyViews.forEach((id, view) -> view.setVisible(!hiddenBodies.contains(id) && !analysisBodies.containsKey(id)));
        edgeViews.forEach((id, view) -> view.setVisible(!hiddenBodies.contains(id) && !analysisBodies.containsKey(id)));
        analysisBodies.forEach((id, view) -> view.setVisible(!hiddenBodies.contains(id)));
        faceHighlight.setVisible(!hiddenBodies.contains(highlightedBody));
        selectedEdges.setVisible(!hiddenBodies.contains(selectedEdgeBody));
        modelBounds = shownBodies.values().stream()
                .filter(body -> !hiddenBodies.contains(body.id()) && body.mesh().vertexCount() > 0)
                .map(DocumentController.Body::bounds)
                .reduce(DrawingDimensions::union)
                .orElse(null);
        visibilityChanged();
        requestLayout();
    }

    private MeshView bodyView(DocumentController.Body body) {
        var id = body.id();
        var data = body.mesh();
        MeshView view = meshView(data);
        view.setId("body-" + id);
        view.setMouseTransparent(extrusionStartFacePick != null && !extrusionStartSourceBodies.contains(id));
        view.setOnMouseMoved(e -> {
            if (planeHover != null) {
                int triangle = e.getPickResult().getIntersectedFace();
                planeHover.accept(id, triangle >= 0 ? data.faceIndex(triangle) : -1);
            }
        });
        view.setOnMouseExited(e -> highlightFace(null, -1));
        view.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                int triangle = e.getPickResult().getIntersectedFace();
                if (edgePickEnabled) {
                    int edge = nearbyEdge(
                            body.edgeSamples(),
                            triangle < 0 ? java.util.List.of() : body.edgesOnFace(data.faceIndex(triangle)),
                            e.getScreenX(),
                            e.getScreenY());
                    if (edge > 0) {
                        edgeSelection.accept(id, edge);
                        e.consume();
                        return;
                    }
                }
                selection.accept(id, triangle >= 0 ? data.faceIndex(triangle) : -1);
                e.consume();
            }
        });
        return view;
    }

    private void scheduleEdges() {
        dirtyEdges.addAll(edgeData.keySet());
        queueEdges();
    }

    private void queueEdges() {
        if (edgesPending || dirtyEdges.isEmpty()) return;
        edgesPending = true;
        // Coalesce the tilt/orbit/pan/fit transform changes into one update per UI pulse.
        javafx.application.Platform.runLater(() -> {
            edgesPending = false;
            updateEdges();
            dirtyEdges.clear();
        });
    }

    private void updateEdges() {
        if (scene.getHeight() <= 0) return;
        // Preserve useful depth precision at the current zoom. The fixed 0.01 mm near
        // plane otherwise makes coplanar outlines speckle on large/distant parts.
        camera.setNearClip(Math.max(.01, distance / 1000));
        var eye = world.parentToLocal(new Point3D(0, 0, -distance));
        var modelEye = toModel(eye);
        var sight = new TechnicalEdges.Point(modelEye.getX(), modelEye.getY(), modelEye.getZ());
        var forward = world.parentToLocal(new Point3D(0, 0, 1 - distance))
                .subtract(eye)
                .normalize();
        double pixelScale = 2 * Math.tan(Math.toRadians(camera.getFieldOfView() / 2)) / scene.getHeight();
        edgeData.forEach((id, data) -> {
            if (!dirtyEdges.contains(id)) return;
            var visible = data.edges().stream()
                    .filter(edge -> edge.visibleFrom(sight))
                    .toList();
            var points = new float[visible.size() * 12];
            var faces = new int[visible.size() * 12];
            int count = 0;
            for (var edge : visible) {
                var a = toView(edge.a().x(), edge.a().y(), edge.a().z());
                var b = toView(edge.b().x(), edge.b().y(), edge.b().z());
                var middle = a.midpoint(b);
                double depth = middle.subtract(eye).dotProduct(forward);
                if (depth <= camera.getNearClip()) continue;
                var side = b.subtract(a).crossProduct(eye.subtract(middle));
                if (side.magnitude() < 1e-12) continue;
                double radius = depth * pixelScale * .75;
                side = side.normalize().multiply(radius);
                // A roughly one-pixel bias prevents coplanar z-fighting; the body depth
                // buffer
                // still conceals rear edges, including edges behind other bodies.
                a = a.add(eye.subtract(a).normalize().multiply(radius * 1.5));
                b = b.add(eye.subtract(b).normalize().multiply(radius * 1.5));
                Point3D[] quad = {a.add(side), a.subtract(side), b.add(side), b.subtract(side)};
                for (int v = 0; v < 4; v++) {
                    points[count * 12 + v * 3] = (float) quad[v].getX();
                    points[count * 12 + v * 3 + 1] = (float) quad[v].getY();
                    points[count * 12 + v * 3 + 2] = (float) quad[v].getZ();
                }
                int[] corners = {0, 1, 2, 2, 1, 3};
                for (int c = 0; c < 6; c++) faces[count * 12 + c * 2] = count * 4 + corners[c];
                count++;
            }
            var mesh = (TriangleMesh) edgeViews.get(id).getMesh();
            mesh.getPoints().setAll(java.util.Arrays.copyOf(points, count * 12));
            mesh.getFaces().setAll(java.util.Arrays.copyOf(faces, count * 12));
        });
    }

    public void select(String id) {
        selected = id;
        if (showDrawingDimensions && rendering == Rendering.Style.TECHNICAL) requestLayout();
        bodyViews.forEach((key, view) -> {
            var base = Color.web(bodyStyles
                    .getOrDefault(key, dev.voxelbrew.api.model.BodyStyle.DEFAULT)
                    .color());
            var material = new PhongMaterial(key.equals(id) ? base.interpolate(Color.web("#edae49"), 0.3) : base);
            material.setSpecularColor(key.equals(id) ? Color.web("#fff1ba") : Color.WHITE);
            material.setSpecularPower(key.equals(id) ? 64 : 32);
            if (rendering == Rendering.Style.TECHNICAL) {
                material = new PhongMaterial(key.equals(id) ? Color.web("#fff7e6") : Color.WHITE);
                material.setSpecularColor(Color.BLACK);
            }
            if (highlightedBodies.contains(key)) material.setDiffuseColor(Color.web("#efb865"));
            view.setMaterial(material);
        });
        edgeViews.forEach((key, view) -> view.setMaterial(new PhongMaterial(
                key.equals(id) || highlightedBodies.contains(key) ? Color.web("#a86600") : Color.web("#202124"))));
    }

    void highlightBodies(java.util.Set<String> ids) {
        if (highlightedBodies.equals(ids)) return;
        highlightedBodies = java.util.Set.copyOf(ids);
        select(selected);
    }

    void sweepAnalysis(SweepAnalysis mode, Map<String, dev.voxelbrew.engine.geometry.SurfaceAnalysis> data) {
        if (analysisMode == mode && analysisData.equals(data)) return;
        analysisMode = mode;
        analysisData = Map.copyOf(data);
        analysisBodies.clear();
        if (mode != SweepAnalysis.NONE) {
            double maximum = 0;
            if (mode == SweepAnalysis.CURVATURE) {
                for (var body : data.values()) {
                    var values = body.vertices();
                    for (int i = dev.voxelbrew.engine.geometry.SurfaceAnalysis.CURVATURE;
                            i < values.length;
                            i += dev.voxelbrew.engine.geometry.SurfaceAnalysis.VERTEX_STRIDE) {
                        maximum = Math.max(maximum, values[i]);
                    }
                }
            }
            double scale = maximum;
            data.forEach((id, body) -> analysisBodies.put(id, mode.overlay(body, scale)));
        }
        analysisOverlay.getChildren().setAll(analysisBodies.values());
        reflectionView = null;
        updateSweepReflections();
        applyBodyVisibility();
    }

    private void updateSweepReflections() {
        if (analysisMode != SweepAnalysis.ZEBRA || analysisBodies.isEmpty()) return;
        var eye = world.parentToLocal(camera.localToParent(Point3D.ZERO));
        var right = world.parentToLocal(camera.localToParent(new Point3D(1, 0, 0)));
        var next = new SweepAnalysis.ReflectionView(eye, right.subtract(eye).normalize());
        if (next.equals(reflectionView)) return;
        reflectionView = next;
        analysisBodies.values().forEach(overlay -> SweepAnalysis.updateReflection(overlay, next));
    }

    public void setBodyStyles(Map<String, dev.voxelbrew.api.model.BodyStyle> styles) {
        if (bodyStyles.equals(styles)) return;
        bodyStyles = Map.copyOf(styles);
        select(selected);
    }

    public void fit(Map<String, MeshData> meshes) {
        if (beforeProfileEdit != null
                && shownSketches.size() == 1
                && shownSketches.getFirst() instanceof Feature.Sketch sketch) {
            frameProfile(sketch);
            return;
        }
        if (meshes.isEmpty()) {
            center.setX(-30);
            center.setY(0);
            center.setZ(-20);
            distance = 180;
        } else {
            double[] min = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY},
                    max = {-1e99, -1e99, -1e99};
            for (var mesh : meshes.values()) {
                for (int v = 0; v < mesh.vertexCount(); v++) {
                    for (int a = 0; a < 3; a++) {
                        double x = mesh.coordinate(v, a);
                        min[a] = Math.min(min[a], x);
                        max[a] = Math.max(max[a], x);
                    }
                }
            }
            var p = toView((min[0] + max[0]) / 2, (min[1] + max[1]) / 2, (min[2] + max[2]) / 2);
            center.setX(-p.getX());
            center.setY(-p.getY());
            center.setZ(-p.getZ());
            distance = Math.max(20, Math.max(Math.max(max[0] - min[0], max[1] - min[1]), max[2] - min[2]) * 3.2);
        }
        pan.setX(0);
        pan.setY(0);
        pan.setZ(0);
        camera.setTranslateZ(-distance);
    }

    public void standardView(String name) {
        setOrientation(ViewOrientation.named(name));
    }

    ReadOnlyObjectProperty<ViewOrientation> orientationProperty() {
        return orientation.getReadOnlyProperty();
    }

    private void setOrientation(ViewOrientation value) {
        tilt.setAngle(value.tilt());
        orbit.setAngle(value.orbit());
        viewCube.setOrientation(value);
        orientation.set(value);
    }

    private void orbitBy(double dx, double dy) {
        setOrientation(orientation.get().dragged(dx, dy));
    }

    private void orbitAtPress(double dx, double dy) {
        if (orbitPivot == null) {
            orbitBy(dx, dy);
            return;
        }
        var before = world.localToParent(orbitPivot);
        orbitBy(dx, dy);
        // Keep the pivot at the same camera-space position, including its perspective depth.
        var correction = before.subtract(world.localToParent(orbitPivot));
        pan.setX(pan.getX() + correction.getX());
        pan.setY(pan.getY() + correction.getY());
        pan.setZ(pan.getZ() + correction.getZ());
    }

    private void home() {
        setOrientation(ViewOrientation.HOME);
        fit(currentMeshes);
    }

    private void grid() {
        groundGrid.setMaterial(new PhongMaterial(Color.web("#8795a3")));
        groundGrid.setCullFace(CullFace.NONE);
        groundGrid.setManaged(false);
        aids.getChildren().add(groundGrid);
        aids.getChildren().addAll(axes);
        aids.setMouseTransparent(true);
    }

    private void updateGrid() {
        if (!aids.isVisible() || scene.getHeight() <= 0 || scene.getWidth() <= 0) return;
        double slope = Math.tan(Math.toRadians(camera.getFieldOfView() / 2));
        double slopeX = slope * scene.getWidth() / scene.getHeight();
        var occupied = new java.util.ArrayList<javafx.geometry.Bounds>();
        if (viewCube.isVisible()) occupied.add(viewCube.getBoundsInParent());
        for (var axis : axes) {
            var ends = axis.update(
                    world.getLocalToParentTransform(),
                    distance,
                    slopeX,
                    slope,
                    scene.getHeight(),
                    camera.getNearClip(),
                    camera.getFarClip());
            var label = axisLabels.get(axis);
            label.setVisible(false);
            var size = label.getLayoutBounds();
            if (scene.getWidth() < size.getWidth() + 12 || scene.getHeight() < size.getHeight() + 12) continue;
            for (var end : ends) {
                double x = Math.clamp(end.getX() + 4, 6, scene.getWidth() - size.getWidth() - 6);
                double y = Math.clamp(end.getY() - size.getHeight() - 4, 6, scene.getHeight() - size.getHeight() - 6);
                label.relocate(x, y);
                var bounds = label.getBoundsInParent();
                if (occupied.stream().anyMatch(bounds::intersects)) continue;
                occupied.add(bounds);
                label.setVisible(true);
                break;
            }
        }
        groundGrid.setMesh(GroundGrid.mesh(
                world::parentToLocal,
                distance,
                slopeX,
                slope,
                scene.getHeight(),
                camera.getNearClip(),
                camera.getFarClip()));
    }

    private void installPanHandlers() {
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getButton() != MouseButton.SECONDARY) return;
            lastX = e.getSceneX();
            lastY = e.getSceneY();
            primaryOrbit = false;
            pressedSketch = null;
            requestFocus();
            scene.setCursor(Cursor.CLOSED_HAND);
            e.consume();
        });
        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            if (!e.isSecondaryButtonDown()) return;
            pan.setX(pan.getX() + (e.getSceneX() - lastX) * distance / 700);
            pan.setY(pan.getY() + (e.getSceneY() - lastY) * distance / 700);
            lastX = e.getSceneX();
            lastY = e.getSceneY();
            e.consume();
        });
        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (e.getButton() != MouseButton.SECONDARY) return;
            scene.setCursor(Cursor.DEFAULT);
            e.consume();
        });
    }

    private void beginOrbit(MouseEvent e) {
        lastX = e.getSceneX();
        lastY = e.getSceneY();
        var pick = e.getPickResult();
        var picked = pick.getIntersectedNode();
        boolean background = isNavigationBackground(picked);
        boolean primaryNavigation = e.getButton() == MouseButton.PRIMARY && planeClick == null;
        boolean designerOrbit = beforeProfileEdit == null && extrusionPick == null;
        boolean body = designerOrbit && picked != null && picked.getParent() == bodies;
        pressedSketch = primaryNavigation && background ? nearbySketch(e.getScreenX(), e.getScreenY()) : null;
        primaryOrbit = primaryNavigation && (background || body) && pressedSketch == null;
        orbitPivot = null;
        if (primaryOrbit && designerOrbit) {
            orbitPivot = body ? picked.localToParent(pick.getIntersectedPoint()) : backgroundOrbitPivot(e);
        }
        requestFocus();
    }

    private Point3D backgroundOrbitPivot(MouseEvent event) {
        var point = scene.screenToLocal(event.getScreenX(), event.getScreenY());
        double depth = distance + pan.getZ();
        if (depth <= camera.getNearClip()) depth = distance;
        double scale = 2 * depth * Math.tan(Math.toRadians(camera.getFieldOfView() / 2)) / scene.getHeight();
        return world.parentToLocal(new Point3D(
                (point.getX() - scene.getWidth() / 2) * scale,
                (point.getY() - scene.getHeight() / 2) * scale,
                depth - distance));
    }

    private void showProfile(Feature.Sketch sketch, String selectedSketch, boolean showOutline) {
        double[] xy;
        if (sketch.profile() instanceof Feature.Rectangle r) {
            xy = new double[] {
                r.x(), r.y(), r.x() + r.width(), r.y(), r.x() + r.width(), r.y() + r.height(), r.x(), r.y() + r.height()
            };
        } else {
            var c = (Feature.Circle) sketch.profile();
            xy = new double[128];
            for (int n = 0; n < 64; n++) {
                xy[2 * n] = c.centerX() + c.diameter() / 2 * Math.cos(2 * Math.PI * n / 64);
                xy[2 * n + 1] = c.centerY() + c.diameter() / 2 * Math.sin(2 * Math.PI * n / 64);
            }
        }
        int count = xy.length / 2;
        float[] points = new float[count * 3];
        for (int i = 0; i < count; i++) {
            var p = toView(xy[2 * i], xy[2 * i + 1], sketch.plane().offsetZ() + 0.035);
            points[3 * i] = (float) p.getX();
            points[3 * i + 1] = (float) p.getY();
            points[3 * i + 2] = (float) p.getZ();
        }
        var mesh = new TriangleMesh();
        mesh.getPoints().setAll(points);
        mesh.getTexCoords().setAll(0, 0);
        int[] faces = new int[(count - 2) * 6];
        for (int i = 0; i < count - 2; i++) {
            faces[6 * i] = 0;
            faces[6 * i + 2] = i + 1;
            faces[6 * i + 4] = i + 2;
        }
        mesh.getFaces().setAll(faces);
        var profile = new MeshView(mesh);
        profile.setCullFace(CullFace.NONE);
        boolean chosen = sketch.id().equals(selectedSketch);
        profile.setMaterial(new PhongMaterial(Color.web(chosen ? "#eead48" : "#388eae", chosen ? 0.52 : 0.18)));
        profile.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                selection.accept(sketch.id(), -1);
                e.consume();
            }
        });
        var group = new Group(profile);
        group.setId("sketch-overlay-" + sketch.id());
        group.getTransforms().add(viewTransform(sketch.plane().frame()));
        sketches.getChildren().add(group);
        if (showOutline) {
            var outline = new Path();
            outline.getElements().add(new MoveTo(xy[0], xy[1]));
            for (int i = 1; i < count; i++) {
                outline.getElements().add(new LineTo(xy[2 * i], xy[2 * i + 1]));
            }
            outline.getElements().add(new ClosePath());
            group.getChildren().add(profileOutline(outline, sketch.plane(), "#2d839f"));
            return;
        }
        for (int i = 0; i < count; i++) {
            var line = line(
                    toView(xy[2 * i], xy[2 * i + 1], sketch.plane().offsetZ() + 0.04),
                    toView(
                            xy[2 * ((i + 1) % count)],
                            xy[2 * ((i + 1) % count) + 1],
                            sketch.plane().offsetZ() + 0.04),
                    chosen ? 0.14 : 0.065,
                    chosen ? Color.web("#dc8d18") : Color.web("#2d839f"));
            line.setMouseTransparent(true);
            group.getChildren().add(line);
        }
    }
}
