package dev.voxelbrew.slicer.orca;

import static org.assertj.core.api.Assertions.assertThat;

import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.printing.SliceProcessOptions;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrcaSlicerBackendTest {
    @Test
    void orcaKeepsPresetDefaultsAndUsesSolidInfillAtFullDensity() {
        var setup = PrintSetup.empty();
        var overrides = new HashMap<String, String>();
        OrcaSlicerBackend.addProcessOptions(overrides, setup, 20);
        assertThat(overrides).isEmpty();

        var options = new SliceProcessOptions(SliceProcessOptions.InfillPattern.GYROID, 0, 7);
        setup = setup.withWorkspaceSettings(options.applyTo(Map.of()));
        OrcaSlicerBackend.addProcessOptions(overrides, setup, 20);
        assertThat(overrides)
                .containsEntry("sparse-infill-pattern", "gyroid")
                .containsEntry("top-shell-layers", "0")
                .containsEntry("top-shell-thickness", "0")
                .containsEntry("bottom-shell-layers", "7")
                .containsEntry("bottom-shell-thickness", "0");

        OrcaSlicerBackend.addProcessOptions(overrides, setup, 100);
        assertThat(overrides).containsEntry("sparse-infill-pattern", "rectilinear");
    }
}
