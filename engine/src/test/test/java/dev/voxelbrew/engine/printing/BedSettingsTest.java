package dev.voxelbrew.engine.printing;

import static dev.voxelbrew.engine.printing.BedSettings.Surface.*;
import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class BedSettingsTest {
    @Test
    void legacyDefaultsAndPrinterSpecificPresetsResolve() {
        var defaults = PrintSetup.empty();
        var legacy = BedSettings.read(defaults);
        assertThat(legacy.target(defaults, List.of()).requireCelsius()).isEqualTo(60);
        assertThat(legacy.target(defaults, List.of("PETG")).requireCelsius()).isEqualTo(80);

        var bambu = defaults.withProfile("orca", "bambu-lab-a1-mini", "PLA", defaults.process());
        assertThat(new BedSettings(TEXTURED_PEI, null).target(bambu, List.of()).requireCelsius())
                .isEqualTo(65);
        assertThat(new BedSettings(SUPERTACK, null).target(bambu, List.of()).requireCelsius())
                .isEqualTo(45);
        assertThat(new BedSettings(SUPERTACK, null).target(defaults, List.of()).issue())
                .isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(SUPERTACK, null)
                        .target(bambu, List.of("PETG"))
                        .issue())
                .isEqualTo(BedSettings.Issue.NO_PRESET);
        assertThat(new BedSettings(SUPERTACK, 81).target(bambu, List.of()).issue())
                .isEqualTo(BedSettings.Issue.OUTSIDE_PRINTER_RANGE);
        assertThatThrownBy(() -> BedSettings.parseCelsius("NaN")).isInstanceOf(IllegalArgumentException.class);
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
    }
}
