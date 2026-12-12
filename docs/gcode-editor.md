# G-code editor

Open **File > G-code Editor…** to view the bundled sample. **Open…** loads a UTF-8 G-code
file. The editor supports the application's light and dark appearance, line numbers, the
usual undo, redo, copy, and paste shortcuts, and a read-only toggle.

Embed `GCodeEditor` in a JavaFX scene on the application thread. Call `setText` or
`load(Path)` to populate it and `getText` to retrieve the document. `load` completes on
the application thread after installing the text. Use `setFontSize` to set the font size
in CSS pixels and `setEditable` to control editing. Call `close` on the application thread
when the component is no longer needed.

The editor inherits the application's `light` or `dark` CSS class from its parent. The
bundled stylesheet defines looked-up colors such as `-gcode-movement` and
`-gcode-temperature`. Override them in a stylesheet targeting the editor. To add firmware
commands, start with `GCodeCommandRegistry.defaults().toBuilder()`, register category and
argument-mode overrides, and pass the built registry to the editor constructor.

RichTextFX virtualizes displayed paragraphs. Syntax parsing runs on a background worker
for visible lines after edits or scrolling. Unchanged visible paragraphs keep their styles.
A paragraph's styles may become visible shortly after it scrolls into view.

RichTextFX retains the whole editable document in heap memory, with additional cost per
paragraph and for styles and undo history. File decoding runs in the background, and
installing a large document still takes time on the JavaFX application thread. Practical
limits depend on heap size, line count, line length, and editing history. Files with
millions of lines or hundreds of megabytes may exceed available memory or cause UI
pauses. Use a streaming viewer for files beyond those limits.
