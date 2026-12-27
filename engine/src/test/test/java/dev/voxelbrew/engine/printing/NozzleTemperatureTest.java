package dev.voxelbrew.engine.printing;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import java.util.List;
import org.junit.jupiter.api.Test;

class NozzleTemperatureTest {
    @Test
    void overrideSurvivesReopeningAndChangesPrintFingerprint() throws Exception {
        var defaults = PrintSetup.empty().addPlate("other");
        var legacy = NozzleTemperature.read(defaults);
        assertThat(legacy.overrideCelsius()).isNull();
        assertThat(legacy.target(210)).isEqualTo(210);
        assertThat(legacy.target(240)).isEqualTo(240);

        var manual = new NozzleTemperature(230);
        var original = new CadDocument("nozzle", List.of(), 0, defaults);
        var changed = new CadDocument("nozzle", List.of(), 0, manual.apply(defaults));
        assertThat(DocumentCodec.fingerprint(changed)).isNotEqualTo(DocumentCodec.fingerprint(original));
        var saved = DocumentCodec.decode(DocumentCodec.encode(changed));
        assertThat(saved.parameters().value("$vb.slicer.nozzle_temperature", ParameterUnit.NUMBER))
                .isEqualTo(230);
        var reopened = saved.printSetup();
        for (var plate : reopened.plates()) {
            assertThat(NozzleTemperature.read(reopened.selectPlate(plate.id())).target(210))
                    .isEqualTo(230);
        }
        assertThat(legacy.apply(reopened)).isEqualTo(defaults);
    }

    @Test
    void rejectsUnsupportedManualTemperatures() {
        assertThat(NozzleTemperature.parseCelsius(" 230 ")).isEqualTo(230);
        assertThatThrownBy(() -> NozzleTemperature.parseCelsius("230.5")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NozzleTemperature(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NozzleTemperature(301)).isInstanceOf(IllegalArgumentException.class);
    }
}
