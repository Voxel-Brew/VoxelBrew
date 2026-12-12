package dev.voxelbrew.gui.gcode;

import java.util.ArrayList;
import java.util.List;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/** Tokenizes one G-code line. Comments and argument modes end at the paragraph boundary. */
@RequiredArgsConstructor
public final class GCodeLexer {
    private final @NonNull GCodeCommandRegistry registry;

    @RequiredArgsConstructor
    private static final class Line {
        private final String source;
        private final GCodeCommandRegistry registry;
        private final List<GCodeToken> tokens = new ArrayList<>();
        private GCodeCommandRegistry.Command command;
        private boolean named;
        private boolean firstWord = true;
        private int offset;

        private static boolean digit(char value) {
            return value >= '0' && value <= '9';
        }

        private static boolean letter(char value) {
            return (value >= 'A' && value <= 'Z') || (value >= 'a' && value <= 'z');
        }

        private static boolean comment(char value) {
            return value == ';' || value == '(';
        }

        private List<GCodeToken> scan() {
            while (offset < source.length()) {
                char value = at(offset);
                if (Character.isWhitespace(value)) {
                    offset++;
                } else if (comment(value)) {
                    scanComment(value);
                } else if (value == '*' && (!freeText() || isTextChecksum(offset))) {
                    int end = digits(offset + 1);
                    emit(end == offset + 1 ? GCodeTokenType.INVALID : GCodeTokenType.CHECKSUM, end);
                } else if (freeText()) {
                    emit(GCodeTokenType.TEXT, textEnd());
                } else if (named) {
                    scanNamedArgument();
                } else if (letter(value) || (firstWord && value == '_')) {
                    scanWord(Character.toUpperCase(value));
                } else {
                    emit(GCodeTokenType.INVALID, offset + Character.charCount(source.codePointAt(offset)));
                    firstWord = false;
                }
            }
            return tokens;
        }

        private boolean freeText() {
            return command != null && command.arguments() == GCodeCommandRegistry.Arguments.TEXT;
        }

        private void scanComment(char value) {
            int end = source.length();
            if (value == '(') {
                end = offset + 1;
                int depth = 1;
                while (end < source.length() && depth > 0) {
                    char next = at(end++);
                    if (next == '(') depth++;
                    if (next == ')') depth--;
                }
            }
            emit(GCodeTokenType.COMMENT, end);
        }

        private void scanWord(char letter) {
            if (firstWord && scanLeadingWord(letter)) return;
            emit(GCodeTokenType.PARAMETER, offset + 1);
            int end = numberEnd(offset);
            if (end > offset) emit(GCodeTokenType.NUMBER, end);
            firstWord = false;
        }

        private boolean scanLeadingWord(char letter) {
            int afterLetter = offset + 1;
            int integerEnd = digits(afterLetter);
            if (letter == 'N' && integerEnd > afterLetter) {
                emit(GCodeTokenType.LINE_NUMBER, integerEnd);
                return true;
            }
            boolean commandLetter = letter == 'G' || letter == 'M' || letter == 'T';
            if (commandLetter && integerEnd > afterLetter) {
                scanNumberedCommand(letter, integerEnd);
                return true;
            }
            if (letter(at(afterLetter)) || at(afterLetter) == '_') {
                named = true;
                emitCommand(nameEnd(offset));
                return true;
            }
            if (!commandLetter) return false;
            int end = afterLetter;
            while (at(end) == '+' || at(end) == '-' || at(end) == '.' || digit(at(end))) end++;
            emit(GCodeTokenType.INVALID, end);
            firstWord = false;
            return true;
        }

        private void scanNumberedCommand(char letter, int end) {
            if (letter != 'T' && at(end) == '.') {
                int decimalStart = end + 1;
                end = digits(decimalStart);
                if (end == decimalStart) {
                    emit(GCodeTokenType.INVALID, end);
                    firstWord = false;
                    return;
                }
            }
            emitCommand(end);
        }

        private void scanNamedArgument() {
            int end = nameEnd(offset);
            int equals = skipSpace(end);
            if (end > offset && at(equals) == '=') {
                emit(GCodeTokenType.PARAMETER, end);
                offset = skipSpace(equals + 1);
                int valueEnd = namedValueEnd();
                if (valueEnd > offset) {
                    emit(numberEnd(offset) == valueEnd ? GCodeTokenType.NUMBER : GCodeTokenType.TEXT, valueEnd);
                }
                return;
            }
            emit(GCodeTokenType.TEXT, namedValueEnd());
        }

        private int namedValueEnd() {
            int end = offset;
            char quote = at(end);
            if (quote == '"' || quote == '\'') {
                end++;
                while (end < source.length() && !comment(at(end))) {
                    if (at(end++) == quote) return end;
                }
                return end;
            }
            while (end < source.length() && !Character.isWhitespace(at(end)) && !comment(at(end)) && at(end) != '*') {
                end++;
            }
            return end;
        }

        private int textEnd() {
            int end = offset + 1;
            while (end < source.length() && !comment(at(end)) && !(at(end) == '*' && isTextChecksum(end))) end++;
            while (end > offset + 1 && Character.isWhitespace(at(end - 1))) end--;
            return end;
        }

        private boolean isTextChecksum(int start) {
            int end = digits(start + 1);
            if (end == start + 1) return false;
            int next = skipSpace(end);
            return next == source.length() || comment(at(next));
        }

        private int nameEnd(int start) {
            int end = start;
            while (letter(at(end)) || digit(at(end)) || at(end) == '_') end++;
            return end;
        }

        private int numberEnd(int start) {
            int whole = at(start) == '+' || at(start) == '-' ? start + 1 : start;
            int end = digits(whole);
            if (at(end) != '.') return end == whole ? start : end;
            int fraction = digits(end + 1);
            return end > whole || fraction > end + 1 ? fraction : start;
        }

        private int digits(int start) {
            int end = start;
            while (digit(at(end))) end++;
            return end;
        }

        private int skipSpace(int start) {
            int end = start;
            while (end < source.length() && Character.isWhitespace(at(end))) end++;
            return end;
        }

        private char at(int position) {
            return position < source.length() ? source.charAt(position) : '\0';
        }

        private void emitCommand(int end) {
            command = registry.lookup(source.substring(offset, end));
            emit(GCodeTokenType.COMMAND, end);
            firstWord = false;
        }

        private void emit(GCodeTokenType type, int end) {
            var category = command == null ? GCodeCommandCategory.UNKNOWN : command.category();
            tokens.add(new GCodeToken(type, offset, end - offset, category));
            offset = end;
        }
    }

    public List<GCodeToken> tokenize(@NonNull String paragraph) {
        return new Line(paragraph, registry).scan();
    }
}
