package dev.voxelbrew.gui.gcode;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class GCodeSyntaxHighlighterTest {
    private final GCodeSyntaxHighlighter highlighter =
            new GCodeSyntaxHighlighter(new GCodeLexer(GCodeCommandRegistry.defaults()));

    @Test
    void mapsEveryCharacterToTheExpectedStyle() {
        var spans = highlighter.highlight("G1 X-2 ; M83");
        assertThat(spans.length()).isEqualTo(12);
        assertThat(spans.stream().map(span -> span.getStyle()).toList())
                .containsExactly(
                        List.of("gcode-command-movement"),
                        List.of(),
                        List.of("gcode-parameter", "gcode-parameter-movement"),
                        List.of("gcode-number"),
                        List.of(),
                        List.of("gcode-comment"));
        assertThat(spans.stream().map(span -> span.getLength())).containsExactly(2, 1, 1, 2, 1, 5);
        assertThat(highlighter.highlight("").length()).isZero();
        assertThat(highlighter.highlight(" \t ").length()).isEqualTo(3);
    }

    @Test
    void highlightsLargeGeneratedToolpathWithinPerformanceBudget() {
        int lines = 250_000;
        long started = System.nanoTime();
        long processed = 0;
        long expected = 0;
        for (int line = 0; line < lines; line++) {
            String text = "G1 X" + line + " Y-50.5 Z0.2 E.125 F1800 ; external perimeter";
            processed += highlighter.highlight(text).length();
            expected += text.length();
        }
        assertThat(processed).isEqualTo(expected);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(15));
    }
}
