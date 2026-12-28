package dev.voxelbrew.engine.printing;

import static dev.voxelbrew.api.model.printing.BedSettings.Surface.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.printing.BedSettings;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class BedSettingsTest {
    @Test
    void manufacturerSurfacesUseTheirOwnPresetsAndLimits() {
        var defaults = PrintSetup.empty();
        var bambu = defaults.withProfile("orca", "bambu-lab-a1-mini", "PLA", defaults.process());
        var snapmaker = defaults.withProfile("prusa", "snapmaker-u1", "PLA", defaults.process());
        var effect = new BedSettings(GRAPHIC_EFFECT, null);
        assertThat(effect.target(snapmaker, List.of()).requireCelsius()).isEqualTo(60);
        assertThat(effect.target(bambu, List.of()).issue()).isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(GRAPHIC_EFFECT, 80)
                        .target(snapmaker, List.of())
                        .issue())
                .isEqualTo(BedSettings.Issue.OUTSIDE_PRINTER_RANGE);
        assertThat(new BedSettings(HIGH_TEMP, null)
                        .target(bambu, List.of("PETG"))
                        .requireCelsius())
                .isEqualTo(70);
        assertThat(new BedSettings(BAMBU_3D_EFFECT, null)
                        .target(bambu, List.of())
                        .requireCelsius())
                .isEqualTo(60);
        assertThat(new BedSettings(CUSTOM, null).target(bambu, List.of()).issue())
                .isEqualTo(BedSettings.Issue.MISSING_CUSTOM_TEMPERATURE);
    }

    @Test
    void texturedPeiDefaultsAndPrinterSpecificPresetsResolve() {
        var defaults = PrintSetup.empty();
        var defaultBed = BedSettings.read(defaults);
        assertThat(defaultBed.surface()).isEqualTo(TEXTURED_PEI);
        assertThat(defaultBed.target(defaults, List.of()).requireCelsius()).isEqualTo(60);
        assertThat(defaultBed.target(defaults, List.of("PETG")).requireCelsius())
                .isEqualTo(85);

        var bambu = defaults.withProfile("orca", "bambu-lab-a1-mini", "PLA", defaults.process());
        assertThat(new BedSettings(TEXTURED_PEI, null).target(bambu, List.of()).requireCelsius())
                .isEqualTo(65);
        assertThat(new BedSettings(SUPERTACK, null).target(bambu, List.of()).requireCelsius())
                .isEqualTo(45);
        assertThat(new BedSettings(SUPERTACK, null).target(defaults, List.of()).issue())
                .isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(SUPERTACK, null)
                        .target(bambu, List.of("PETG"))
                        .requireCelsius())
                .isEqualTo(70);
        assertThat(new BedSettings(SUPERTACK, null)
                        .target(bambu, List.of("ABS"))
                        .issue())
                .isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(SUPERTACK, 81).target(bambu, List.of()).issue())
                .isEqualTo(BedSettings.Issue.OUTSIDE_PRINTER_RANGE);
        assertThatThrownBy(() -> BedSettings.parseCelsius("NaN")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void additionalFilamentsUseTheMaterialAndPrinterBedPresets() {
        var defaults = PrintSetup.empty();
        var standard = new BedSettings(TEXTURED_PEI, null);
        assertThat(standard.target(defaults, List.of("ABS")).requireCelsius()).isEqualTo(100);
        assertThat(standard.target(defaults, List.of("ASA")).requireCelsius()).isEqualTo(105);
        assertThat(standard.target(defaults, List.of("TPU")).requireCelsius()).isEqualTo(60);

        var mini = defaults.withProfile("orca", "bambu-lab-a1-mini", "PLA", defaults.process());
        var textured = new BedSettings(TEXTURED_PEI, null);
        assertThat(textured.target(mini, List.of("TPU")).requireCelsius()).isEqualTo(30);
        assertThat(textured.target(mini, List.of("ABS")).issue()).isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(SUPERTACK, null).target(mini, List.of("TPU")).issue())
                .isEqualTo(BedSettings.Issue.NO_PRESET);

        var u1 = defaults.withProfile("prusa-slicer", "snapmaker-u1", "ASA", defaults.process());
        assertThat(standard.target(u1, List.of()).requireCelsius()).isEqualTo(100);
        assertThat(new BedSettings(TEXTURED_PEI, 105).target(u1, List.of()).issue())
                .isEqualTo(BedSettings.Issue.OUTSIDE_PRINTER_RANGE);
    }

    @Test
    void oneManualValueResolvesConflictsAndPersistsAcrossPlates() throws Exception {
        var setup = PrintSetup.empty().addPlate("other");
        var materials = List.of("PLA", "PETG");
        var automatic = new BedSettings(TEXTURED_PEI, null);
        assertThat(automatic.target(setup, materials).issue()).isEqualTo(BedSettings.Issue.CONFLICTING_PRESETS);
        var manual = new BedSettings(TEXTURED_PEI, 0);
        var base = new CadDocument("beds", List.of(), 0, automatic.apply(setup));
        var changed = new CadDocument("beds", List.of(), 0, manual.apply(setup));
        assertThat(DocumentCodec.fingerprint(changed)).isNotEqualTo(DocumentCodec.fingerprint(base));
        var reopened = DocumentCodec.decode(DocumentCodec.encode(changed)).printSetup();
        for (var plate : reopened.plates()) {
            var selected = reopened.selectPlate(plate.id());
            assertThat(BedSettings.read(selected)).isEqualTo(manual);
            assertThat(BedSettings.read(selected).target(selected, materials).requireCelsius())
                    .isZero();
        }
        assertThat(BedSettings.read(automatic.apply(reopened))).isEqualTo(automatic);
        var pending = new BedSettings(TEXTURED_PEI, null, true);
        var pendingDocument = new CadDocument("beds", List.of(), 0, pending.apply(setup));
        assertThat(DocumentCodec.fingerprint(pendingDocument)).isNotEqualTo(DocumentCodec.fingerprint(base));
        assertThat(BedSettings.read(DocumentCodec.decode(DocumentCodec.encode(pendingDocument))
                        .printSetup()))
                .isEqualTo(pending);
    }
}
