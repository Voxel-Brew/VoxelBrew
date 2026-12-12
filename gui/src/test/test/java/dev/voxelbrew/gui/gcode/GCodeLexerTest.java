package dev.voxelbrew.gui.gcode;

import static dev.voxelbrew.gui.gcode.GCodeTokenType.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GCodeLexerTest {
    private final GCodeLexer lexer = new GCodeLexer(GCodeCommandRegistry.defaults());

    private static List<String> spellings(String line, List<GCodeToken> tokens) {
        return tokens.stream()
                .map(token -> line.substring(token.offset(), token.offset() + token.length()))
                .toList();
    }

    @ParameterizedTest
    @CsvSource({
        "G0,MOVEMENT",
        "g01,MOVEMENT",
        "G2,ARC",
        "G3,ARC",
        "G90,POSITIONING",
        "G91,POSITIONING",
        "G92,POSITIONING",
        "G28,CALIBRATION",
        "G29,CALIBRATION",
        "M82,EXTRUSION",
        "M83,EXTRUSION",
        "M221,EXTRUSION",
        "M104,TEMPERATURE",
        "M109,TEMPERATURE",
        "M140,TEMPERATURE",
        "M190,TEMPERATURE",
        "M141,TEMPERATURE",
        "M191,TEMPERATURE",
        "M106,COOLING",
        "M107,COOLING",
        "M201,SPEED",
        "M203,SPEED",
        "M204,SPEED",
        "M205,SPEED",
        "M220,SPEED",
        "t23,TOOL",
        "G4,SYNCHRONIZATION",
        "M400,SYNCHRONIZATION",
        "M17,MACHINE",
        "M18,MACHINE",
        "M84,MACHINE",
        "M112,MACHINE",
        "G38.2,OTHER",
        "M115,OTHER",
        "M92345,UNKNOWN",
        "G999.25,UNKNOWN",
        "MY_MACRO,UNKNOWN"
    })
    void classifiesCommands(String command, GCodeCommandCategory expected) {
        assertThat(lexer.tokenize(command)).containsExactly(new GCodeToken(COMMAND, 0, command.length(), expected));
    }

    @Test
    void recognizesAllParameterLettersAndCompactNumericFormats() {
        String letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        String compact = "g1" + letters + " x-10.25y+20.5e.125f1800z1.r-.5";
        var tokens = lexer.tokenize(compact);
        assertThat(tokens.stream().filter(token -> token.type() == PARAMETER))
                .hasSize(letters.length() + 6)
                .allSatisfy(token -> assertThat(token.category()).isEqualTo(GCodeCommandCategory.MOVEMENT));
        assertThat(spellings(compact, tokens.subList(1, 27)))
                .containsExactlyElementsOf(letters.chars()
                        .mapToObj(value -> String.valueOf((char) value))
                        .toList());
        assertThat(spellings(
                        compact,
                        tokens.stream().filter(token -> token.type() == NUMBER).toList()))
                .containsExactly("-10.25", "+20.5", ".125", "1800", "1.", "-.5");
        assertThat(lexer.tokenize("M109 T1 S220"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, PARAMETER, NUMBER, PARAMETER, NUMBER);
        assertThat(lexer.tokenize("G28 X Y"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, PARAMETER, PARAMETER);
        assertThat(lexer.tokenize("G1X100Y50E2.5F1800"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, PARAMETER, NUMBER, PARAMETER, NUMBER, PARAMETER, NUMBER, PARAMETER, NUMBER);
    }

    @Test
    void usesSourceOffsetsForCommentsParametersLineNumberAndChecksum() {
        String line = " n123 g1X10 (M84; 🙂)Y-2*42 ; T4";
        var move = GCodeCommandCategory.MOVEMENT;
        assertThat(lexer.tokenize(line))
                .containsExactly(
                        new GCodeToken(LINE_NUMBER, 1, 4, GCodeCommandCategory.UNKNOWN),
                        new GCodeToken(COMMAND, 6, 2, move),
                        new GCodeToken(PARAMETER, 8, 1, move),
                        new GCodeToken(NUMBER, 9, 2, move),
                        new GCodeToken(COMMENT, 12, 9, move),
                        new GCodeToken(PARAMETER, 21, 1, move),
                        new GCodeToken(NUMBER, 22, 2, move),
                        new GCodeToken(CHECKSUM, 24, 3, move),
                        new GCodeToken(COMMENT, 28, 4, move));
        assertThat(lexer.tokenize(";LAYER:42")).extracting(GCodeToken::type).containsExactly(COMMENT);
        assertThat(lexer.tokenize("(before (M83)) G1 (unfinished"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMENT, COMMAND, COMMENT);
    }

    @Test
    void freeTextDoesNotIntroduceCommandsOrParameters() {
        String line = "N1 M117 Printing G1 X20 (G90) M104 *42 ; done";
        var tokens = lexer.tokenize(line);
        assertThat(tokens)
                .extracting(GCodeToken::type)
                .containsExactly(LINE_NUMBER, COMMAND, TEXT, COMMENT, TEXT, CHECKSUM, COMMENT);
        assertThat(spellings(line, tokens))
                .containsExactly("N1", "M117", "Printing G1 X20", "(G90)", "M104", "*42", "; done");
    }

    @Test
    void recognizesNamedParametersAndSupportsDialectExtensions() {
        String line = "set_pressure_advance ADVANCE=0.04 EXTRUDER=extruder";
        assertThat(lexer.tokenize(line))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, PARAMETER, NUMBER, PARAMETER, TEXT);
        assertThat(spellings(line, lexer.tokenize(line)))
                .containsExactly("set_pressure_advance", "ADVANCE", "0.04", "EXTRUDER", "extruder");
        var dialect = GCodeCommandRegistry.defaults().toBuilder()
                .register(GCodeCommandCategory.CALIBRATION, "M975.2")
                .register(GCodeCommandCategory.MACHINE, GCodeCommandRegistry.Arguments.TEXT, "SHOW_MESSAGE")
                .build();
        var extended = new GCodeLexer(dialect);
        assertThat(extended.tokenize("M975.2"))
                .extracting(GCodeToken::category)
                .containsExactly(GCodeCommandCategory.CALIBRATION);
        assertThat(extended.tokenize("show_message M117 X22"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, TEXT);
        assertThat(lexer.tokenize("M975.2"))
                .extracting(GCodeToken::category)
                .containsExactly(GCodeCommandCategory.UNKNOWN);
    }

    @Test
    void makesProgressOnMalformedAndIncompleteInput() {
        assertThat(lexer.tokenize("")).isEmpty();
        assertThat(lexer.tokenize("  \t")).isEmpty();
        assertThat(lexer.tokenize("M")).extracting(GCodeToken::type).containsExactly(INVALID);
        assertThat(lexer.tokenize("G38. X+ ? * (partial"))
                .extracting(GCodeToken::type)
                .containsExactly(INVALID, PARAMETER, INVALID, INVALID, INVALID, COMMENT);
        assertThat(lexer.tokenize("SET_PRESSURE_ADVANCE ADVANCE= ; partial"))
                .extracting(GCodeToken::type)
                .containsExactly(COMMAND, PARAMETER, COMMENT);
    }
}
