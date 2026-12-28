package dev.voxelbrew.engine.printing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CustomTemperaturesTest {
    @Test
    void preservesCustomSelectionBeforeAnyTemperatureHasBeenEntered() throws Exception {
        var defaults = PrintSetup.empty();
        var petg = defaults.withProfile(defaults.backendId(), defaults.printerId(), "PETG", defaults.process());
        var custom = CustomTemperatures.select(petg, true);
        var setup = custom.withWorkspaceSettings(CustomTemperatures.copySettings(custom, Map.of()));
        var document = new CadDocument("custom-temp", List.of(), 0, setup);
        var reopened = DocumentCodec.decode(DocumentCodec.encode(document)).printSetup();
        assertThat(CustomTemperatures.selected(reopened)).isTrue();
        assertThat(reopened.materialId()).isEqualTo("PETG");
        assertThat(CustomTemperatures.select(reopened, false)).isEqualTo(petg);
    }

    @Test
    void capturingAnImplicitSurfaceDoesNotWriteADefaultToTheProject() {
        var setup = PrintSetup.empty();
        assertThat(CustomTemperatures.copySettings(setup, Map.of())).isEmpty();
        assertThat(CustomTemperatures.select(setup, false)).isEqualTo(setup);
    }

    @Test
    void bedOverrideKeepsTheMaterialPresetSelected() {
        var setup = new BedSettings(BedSettings.Surface.TEXTURED_PEI, 52).apply(PrintSetup.empty());
        assertThat(BedSettings.read(setup).custom()).isTrue();
        assertThat(CustomTemperatures.selected(setup)).isFalse();
    }

    @Test
    void recognisesLegacyOverridesAndRestoresBothPresetsWithoutChangingTheSurface() {
        var surface = BedSettings.Surface.TEXTURED_PEI;
        var setup = NozzleTemperatureFormula.apply(
                new BedSettings(surface, 52).apply(PrintSetup.empty()), "=220 + 5", ParameterSet.empty());
        assertThat(CustomTemperatures.selected(setup)).isTrue();
        var preset = CustomTemperatures.select(setup, false);
        assertThat(CustomTemperatures.selected(preset)).isFalse();
        assertThat(BedSettings.read(preset)).isEqualTo(new BedSettings(surface, null));
        assertThat(NozzleTemperature.read(preset).overrideCelsius()).isNull();
        assertThat(NozzleTemperatureFormula.expression(preset)).isEmpty();
    }
}
