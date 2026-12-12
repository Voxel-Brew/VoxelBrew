package dev.voxelbrew.gui.gcode;

import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

/** Maps a line's lexical ranges to RichTextFX styles, including unstyled gaps. */
@RequiredArgsConstructor
public final class GCodeSyntaxHighlighter {
    private static final Collection<String> PLAIN = List.of();
    private static final Map<GCodeCommandCategory, Collection<String>> COMMANDS =
            categoryStyles("gcode-command-", null);
    private static final Map<GCodeCommandCategory, Collection<String>> PARAMETERS =
            categoryStyles("gcode-parameter-", "gcode-parameter");
    private static final Map<GCodeTokenType, Collection<String>> STYLES = Map.of(
            GCodeTokenType.NUMBER, List.of("gcode-number"),
            GCodeTokenType.COMMENT, List.of("gcode-comment"),
            GCodeTokenType.LINE_NUMBER, List.of("gcode-line-number"),
            GCodeTokenType.CHECKSUM, List.of("gcode-checksum"),
            GCodeTokenType.TEXT, List.of("gcode-text"),
            GCodeTokenType.INVALID, List.of("gcode-invalid"));

    private final @NonNull GCodeLexer lexer;

    private static Map<GCodeCommandCategory, Collection<String>> categoryStyles(String prefix, String common) {
        var styles = new EnumMap<GCodeCommandCategory, Collection<String>>(GCodeCommandCategory.class);
        for (var category : GCodeCommandCategory.values()) {
            String name = prefix + category.getCssName();
            styles.put(category, common == null ? List.of(name) : List.of(common, name));
        }
        return Map.copyOf(styles);
    }

    private static Collection<String> style(GCodeToken token) {
        return switch (token.type()) {
            case COMMAND -> COMMANDS.get(token.category());
            case PARAMETER -> PARAMETERS.get(token.category());
            default -> STYLES.get(token.type());
        };
    }

    public StyleSpans<Collection<String>> highlight(String paragraph) {
        var spans = new StyleSpansBuilder<Collection<String>>();
        int offset = 0;
        for (var token : lexer.tokenize(paragraph)) {
            if (token.offset() > offset) spans.add(PLAIN, token.offset() - offset);
            spans.add(style(token), token.length());
            offset = token.offset() + token.length();
        }
        spans.add(PLAIN, paragraph.length() - offset);
        return spans.create();
    }
}
