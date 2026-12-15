package dev.voxelbrew.engine.construction;

import static dev.voxelbrew.api.model.construction.ConstructionGeometry.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.ConstructionFeature;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.construction.ConstructionTools;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.engine.parameters.FeatureDimensions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConstructionFrameTest {
    @Test
    void constructionPointCoordinatesReevaluateWithTheirLengthParameters() {
        var input =
                new ConstructionFeature.Input(ConstructionFeature.Selection.POSITION, "", "", 0, new Vector(1, 2, 3));
        var feature = new ConstructionFeature("point", ConstructionTools.Tool.POINT_VERTEX, List.of(input), 0, false);
        var target = new ParameterSet.Target(feature.id(), FeatureDimensions.constructionPositionField(0, 1));
        var parameters =
                ParameterSet.empty().put("width", ParameterUnit.CM, "4", "").bind(target, "width / 2");
        var resolved = (ConstructionFeature)
                FeatureDimensions.resolve(feature, List.of(feature), parameters, parameters.values());
        assertThat(ConstructionEvaluator.evaluate(resolved, Map.of(), ref -> null))
                .isEqualTo(new Point(new Vector(1, 20, 3)));
        var changed = parameters.put("width", ParameterUnit.CM, "6", "");
        var rebuilt =
                (ConstructionFeature) FeatureDimensions.resolve(feature, List.of(feature), changed, changed.values());
        assertThat(ConstructionEvaluator.evaluate(rebuilt, Map.of(), ref -> null))
                .isEqualTo(new Point(new Vector(1, 30, 3)));
    }

    @Test
    void principalPlanesPreserveCoordinateSystemOrientationAndOriginPlaneConventions() {
        var frame = Transform.translation(3, 4, 5).compose(Transform.rotation(17, 23, 37));
        var names = List.of("YZ", "XZ", "XY");
        for (int i = 0; i < names.size(); i++) {
            var input = new ConstructionFeature.Input(
                    ConstructionFeature.Selection.DATUM, "frame", "", 4 + i, new Vector(0, 0, 0));
            var feature =
                    new ConstructionFeature("plane", ConstructionTools.Tool.OFFSET_PLANE, List.of(input), 0, false);
            var plane = (Plane)
                    ConstructionEvaluator.evaluate(feature, Map.of("frame", new CoordinateSystem(frame)), ref -> null);
            assertThat(plane.frame().matrix())
                    .usingComparatorWithPrecision(1e-9)
                    .containsExactly(
                            frame.compose(Feature.Plane.origin(names.get(i)).frame())
                                    .matrix());
            var origin = new ConstructionFeature(
                    "origin",
                    ConstructionTools.Tool.OFFSET_PLANE,
                    List.of(ConstructionFeature.Input.originPlane(i)),
                    0,
                    false);
            var originPlane = (Plane) ConstructionEvaluator.evaluate(origin, Map.of(), ref -> null);
            assertThat(originPlane.frame().matrix())
                    .usingComparatorWithPrecision(1e-9)
                    .containsExactly(Feature.Plane.origin(names.get(i)).frame().matrix());
        }
    }
}
