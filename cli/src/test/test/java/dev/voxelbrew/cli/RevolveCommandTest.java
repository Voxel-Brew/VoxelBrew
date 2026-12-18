package dev.voxelbrew.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.voxelbrew.api.model.ConstructionFeature.Selection;
import dev.voxelbrew.engine.model.BodyRevolution;
import org.junit.jupiter.api.Test;

class RevolveCommandTest {
    @Test
    void axisReferencesFollowTheIndicesPrintedByTopologyInspection() {
        var edge = (BodyRevolution.AxisReference) RevolveCommand.parseAxis("edge:block:body:1");
        assertThat(edge.input().selection()).isEqualTo(Selection.EDGE);
        assertThat(edge.input().index()).isZero();
        var face = (BodyRevolution.AxisReference) RevolveCommand.parseAxis("face:block:body:2");
        assertThat(face.input().selection()).isEqualTo(Selection.FACE);
        assertThat(face.input().index()).isEqualTo(2);
        assertThatIllegalArgumentException().isThrownBy(() -> RevolveCommand.parseAxis("edge:block:body:0"));
    }

    @Test
    void axisReferencesAlsoAcceptTheOriginAndEditableSketchAndDatumReferences() {
        var y = (BodyRevolution.AxisReference) RevolveCommand.parseAxis("y");
        assertThat(y.input().selection()).isEqualTo(Selection.ORIGIN_AXIS);
        assertThat(y.input().index()).isEqualTo(1);
        assertThat(RevolveCommand.parseAxis("sketch:profile:centerline"))
                .isEqualTo(new BodyRevolution.SketchLine("profile", "centerline"));
        var datum = (BodyRevolution.AxisReference) RevolveCommand.parseAxis("datum:coordinates:3");
        assertThat(datum.input().selection()).isEqualTo(Selection.DATUM);
        assertThat(datum.input().source()).isEqualTo("coordinates");
        assertThat(datum.input().index()).isEqualTo(3);
    }
}
