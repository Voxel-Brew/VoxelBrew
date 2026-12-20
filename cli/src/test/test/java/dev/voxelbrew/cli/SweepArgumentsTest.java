package dev.voxelbrew.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.engine.model.BodySweep;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

class SweepArgumentsTest {
    private static BodySweep parse(String... args) {
        var spec = CommandSpec.create();
        SweepArguments.register(spec);
        new CommandLine(spec).parseArgs(args);
        return SweepArguments.definition(spec);
    }

    @Test
    void preservesAnEncodedRegionAndTheSelectedGuideAndTargets() {
        var sweep = parse(
                "--id",
                "sweep",
                "--section",
                "profile:section:profile/region/NTpjdXJ2ZQ",
                "--path",
                "sketch:path:curve",
                "--rail",
                "edge:guide:body:2",
                "--rail-scaling",
                "STRETCH",
                "--distance",
                ".5",
                "--operation",
                "CUT",
                "--target",
                "first:body",
                "--target",
                "second:body");
        assertThat(sweep.section())
                .isEqualTo(new BodySweep.Profile(new Feature.ProfileRef("section", "profile/region/NTpjdXJ2ZQ")));
        assertThat(sweep.settings().distance()).isEqualTo(.5);
        assertThat(sweep.guide())
                .isEqualTo(new BodySweep.Rail(
                        new BodySweep.Edge(new Feature.BodyRef("guide", "body"), 2),
                        1,
                        BodySweep.RailScaling.STRETCH,
                        BodySweep.RailExtent.FULL));
        assertThat(sweep.targets())
                .containsExactly(new Feature.BodyRef("first", "body"), new Feature.BodyRef("second", "body"));
    }

    @Test
    void rejectsConflictingGuidesBeforeEvaluatingTheDocument() {
        assertThatThrownBy(() -> parse(
                        "--id",
                        "sweep",
                        "--section",
                        "profile:section:region",
                        "--path",
                        "sketch:path:curve",
                        "--rail",
                        "sketch:rail:curve",
                        "--surface",
                        "face:box:body:0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Choose one sweep guide");
    }
}
