package dev.voxelbrew.engine.printing;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.parameters.ParameterSet;
import dev.voxelbrew.api.model.parameters.ParameterUnit;
import dev.voxelbrew.api.model.printing.NozzleTemperature;
import dev.voxelbrew.api.model.printing.PrintSetup;
import dev.voxelbrew.engine.model.ModelSession;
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

    @Test
    void formulaFollowsParametersAndRemainsEditableAfterAnInvalidChange() throws Exception {
        var session = new ModelSession(CadDocument.empty());
        var parameters = ParameterSet.empty().put("target", ParameterUnit.NUMBER, "220", "");
        session.setParameters(parameters);
        var document = session.document();
        session.setPrintSetup(
                NozzleTemperatureFormula.apply(document.printSetup(), "=$target + 5", document.parameters()));
        assertThat(NozzleTemperature.read(session.document().printSetup()).overrideCelsius())
                .isEqualTo(225);
        assertThat(NozzleTemperatureFormula.expression(DocumentCodec.decode(DocumentCodec.encode(session.document()))
                        .printSetup()))
                .isEqualTo("=$target + 5");

        session.setParameters(parameters.override("target", "", "230"));
        assertThat(session.document().parameters().value("$vb.slicer.nozzle_temperature", ParameterUnit.NUMBER))
                .isEqualTo(235);
        session.setParameters(parameters.override("target", "", "300"));
        var invalid = session.document();
        assertThat(NozzleTemperatureFormula.expression(invalid.printSetup())).isEqualTo("=$target + 5");
        assertThatThrownBy(() -> NozzleTemperatureFormula.resolve(invalid.printSetup(), invalid.parameters()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 300");
        assertThat(NozzleTemperature.read(
                                NozzleTemperatureFormula.apply(invalid.printSetup(), "", invalid.parameters()))
                        .overrideCelsius())
                .isNull();
    }

    @Test
    void formulaRejectsResultsBelowTheMinimumAndCircularReferences() {
        var setup = PrintSetup.empty();
        var parameters = ParameterSet.empty().put("target", ParameterUnit.NUMBER, "$vb.slicer.nozzle_temperature", "");
        assertThatThrownBy(() -> NozzleTemperatureFormula.apply(setup, "=2 - 2", parameters))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 1 and 300");
        assertThatThrownBy(() -> NozzleTemperatureFormula.apply(setup, "=$target + 5", parameters))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot reference");
    }
}
