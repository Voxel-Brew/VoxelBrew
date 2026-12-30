package dev.voxelbrew.engine.persistence;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.TimelineGroup;
import dev.voxelbrew.api.model.printing.PrintArtifact;
import dev.voxelbrew.api.model.sketch.SketchGeometry;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import dev.voxelbrew.engine.sketch.SketchConstraints;
import dev.voxelbrew.engine.sketch.Sketches;
import dev.voxelbrew.util.Version;
import dev.voxelbrew.util.update.ReleaseVersion;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

@SuppressWarnings("deprecation")
class DocumentVersionTest {
    private static DocumentProto.Document message(byte[] bytes) throws Exception {
        return DocumentProto.Document.parseFrom(Arrays.copyOfRange(bytes, 44, bytes.length));
    }

    private static byte[] envelope(DocumentProto.Document message) throws Exception {
        byte[] payload = message.toByteArray();
        return ByteBuffer.allocate(44 + payload.length)
                .put(new byte[] {'J', 'C', 'A', 'D', 13, 37, 13, 37})
                .putInt(payload.length)
                .put(MessageDigest.getInstance("SHA-256").digest(payload))
                .put(payload)
                .array();
    }

    @Test
    void derivesOnlyExactPreviewsAndPreservesOriginalBytesAcrossSaves() throws Exception {
        var lines = List.of("; łódź", "", "G1 X1");
        for (String end : List.of("\n", "\r\n", "\r")) {
            for (String tail : List.of("", end)) {
                var artifact = PrintArtifact.of(
                        "gcode",
                        (String.join(end, lines) + tail).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Map.of("printer", "example"));
                var document = CadDocument.empty()
                        .withGcode(Map.of("exact", lines, "different", List.of("G28"), "onlyLines", lines))
                        .withPrintArtifacts(Map.of("exact", artifact, "different", artifact, "onlyBytes", artifact));
                var bytes = DocumentCodec.encode(document);
                var encoded = message(bytes);
                assertThat(encoded.getSchemaVersion()).isEqualTo(14);
                assertThat(encoded.getGcodeMap()).containsOnlyKeys("different", "onlyLines");
                assertThat(encoded.getPrintArtifactsOrThrow("exact").getDeriveGcode())
                        .isTrue();
                assertThat(encoded.getPrintArtifactsOrThrow("onlyBytes").getDeriveGcode())
                        .isFalse();
                var loaded = DocumentCodec.decode(bytes);
                assertThat(loaded).isEqualTo(document);
                assertThat(DocumentCodec.decode(DocumentCodec.encode(loaded))).isEqualTo(document);
                assertThat(DocumentCodec.decodeJson(DocumentCodec.encodeJson(document)))
                        .isEqualTo(document);
            }
        }
    }

    @Test
    void rejectsConflictingPreviewSourcesAndKeepsNonUtf8Bytes() throws Exception {
        var input = CadDocument.empty().withGcode(Map.of("plate", List.of("G28")));
        var exact = PrintArtifact.of("gcode", new byte[] {71, 50, 56}, Map.of());
        var encoded = message(DocumentCodec.encode(input.withPrintArtifacts(Map.of("plate", exact))));
        var conflict = encoded.toBuilder()
                .putGcode("plate", DocumentProto.Gcode.getDefaultInstance())
                .build();
        assertThatThrownBy(() -> DocumentCodec.decode(envelope(conflict))).isInstanceOf(DocumentFormatException.class);
        assertThatThrownBy(() -> DocumentCodec.decode(
                        envelope(encoded.toBuilder().setSchemaVersion(13).build())))
                .isInstanceOf(DocumentFormatException.class);
        var invalid = PrintArtifact.of("gcode", new byte[] {(byte) 0xff}, Map.of());
        var original = input.withPrintArtifacts(Map.of("plate", invalid));
        assertThat(message(DocumentCodec.encode(original)).getSchemaVersion()).isEqualTo(11);
        assertThat(DocumentCodec.decode(DocumentCodec.encode(original))).isEqualTo(original);
    }

    @Test
    void usesTheCurrentMagicAndRejectsThePreviousSignature() throws Exception {
        var document = CadDocument.empty();
        byte[] bytes = DocumentCodec.encode(document);
        assertThat(Arrays.copyOf(bytes, 8)).containsExactly(new byte[] {'J', 'C', 'A', 'D', 13, 37, 13, 37});
        assertThat(DocumentCodec.decode(bytes)).isEqualTo(document);
        byte[] previous = {'J', 'C', 'A', 'D', 13, 10, 26, 10};
        System.arraycopy(previous, 0, bytes, 0, previous.length);
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                                () -> DocumentCodec.decode(bytes), DocumentFormatException.class)
                        .getMessage()
                        .contains("magic mismatch"))
                .isTrue();
    }

    @Test
    void savesTheRuntimeVersionWithoutAddingItToCadIdentity() throws Exception {
        var document = CadDocument.empty();
        byte[] bytes = DocumentCodec.encode(document);
        var message = message(bytes);
        assertThat(message.getApplicationVersion()).isEqualTo(Version.version());
        assertThat(DocumentCodec.decode(bytes)).isEqualTo(document);
        var identity = message.toBuilder()
                .clearApplicationVersion()
                .setPrintSetup(message.getPrintSetup().toBuilder()
                        .putWorkspaceSettings("process.build-surface", "textured-pei"))
                .build();
        assertThat(DocumentCodec.fingerprint(document))
                .isEqualTo(java.util.HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())));
        bytes[bytes.length - 1] ^= 1;
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                                () -> DocumentCodec.decode(bytes), DocumentFormatException.class)
                        .getMessage()
                        .contains("checksum"))
                .isTrue();
    }

    @Test
    void olderSchemasAreRejectedAndCurrentSchemaPreservesOlderWriterMetadata() throws Exception {
        var original = CadDocument.empty();
        var current = message(DocumentCodec.encode(original));
        for (int schema = 1; schema <= DocumentCodec.SCHEMA_VERSION; schema++) {
            for (String version : List.of("", "0.0.0", Version.version())) {
                byte[] old = envelope(current.toBuilder()
                        .setSchemaVersion(schema)
                        .setApplicationVersion(version)
                        .build());
                byte[] before = old.clone();
                if (schema != DocumentCodec.SCHEMA_VERSION) {
                    assertThatThrownBy(() -> DocumentCodec.decode(old)).isInstanceOf(DocumentFormatException.class);
                    continue;
                }
                var document = DocumentCodec.decode(old);
                assertThat(document).isEqualTo(original);
                assertThat(old).containsExactly(before);
                var upgraded = message(DocumentCodec.encode(document));
                assertThat(upgraded.getSchemaVersion()).isEqualTo(DocumentCodec.SCHEMA_VERSION);
                assertThat(upgraded.getApplicationVersion()).isEqualTo(Version.version());
                assertThat(DocumentCodec.fingerprint(document)).isEqualTo(DocumentCodec.fingerprint(original));
            }
        }
    }

    @Test
    void roundTripsGroupsAndKeepsTheUngroupedSchemaVersions() throws Exception {
        var a = Sketches.entity("inner", SketchGeometry.Kind.CIRCLE, false, 0, 0, 3);
        var b = Sketches.entity("outer", SketchGeometry.Kind.CIRCLE, false, 0, 0, 8);
        var circles = new SketchGeometry(List.of(a, b), List.of(), List.of());
        circles = circles.add(SketchConstraints.referenceDimension(
                circles, "gap", SketchGeometry.Type.DISTANCE, List.of(a.ref(), b.ref())));
        var plane = Feature.Plane.origin("XY");
        var reference = new Feature.Sketch("a", "a", plane, new Feature.Constrained(circles));
        var rectangle = new Feature.Rectangle(0, 0, 10, 10);
        var standard = new CadDocument("doc", List.of(new Feature.Sketch("a", "a", plane, rectangle)), 0);
        var artifact = PrintArtifact.of("gcode.3mf", new byte[] {1, 2, 3}, Map.of());
        var printed =
                standard.withGcode(Map.of("plate", List.of("G1 X1"))).withPrintArtifacts(Map.of("plate", artifact));
        List<Feature> features = List.of(
                reference,
                new Feature.Sketch("b", "b", plane, rectangle),
                new Feature.Sketch("c", "c", plane, rectangle),
                new Feature.Sketch("d", "d", plane, rectangle));
        var measured = new CadDocument("doc", features, 2).withPrintArtifacts(Map.of("plate", artifact));
        var grouped = measured.withTimelineGroups(List.of(
                new TimelineGroup("pair", "Housing", TimelineGroup.Color.BLUE, "a", "b", true),
                new TimelineGroup("single", "Clearance", TimelineGroup.Color.ORANGE, "c", "c", false)));

        int version = 10;
        for (var document : List.of(standard, printed, measured, grouped)) {
            byte[] binary = DocumentCodec.encode(document, 42);
            assertThat(message(binary).getSchemaVersion()).isEqualTo(version++);
            var restored = DocumentCodec.decode(binary);
            assertThat(restored).isEqualTo(document);
            assertThat(restored.parameters().builtins().fileVersion()).isEqualTo(42);
            assertThat(DocumentCodec.decodeJson(DocumentCodec.encodeJson(document)))
                    .isEqualTo(document);
        }
        assertThat(DocumentCodec.fingerprint(grouped)).isEqualTo(DocumentCodec.fingerprint(measured));
    }

    @Test
    void rejectsMalformedGroupRecordsWithoutChangingTheInput() throws Exception {
        var sketch = new Feature.Sketch("a", "a", Feature.Plane.origin("XY"), new Feature.Rectangle(0, 0, 10, 10));
        var document = new CadDocument("doc", List.of(sketch), 0)
                .withTimelineGroups(
                        List.of(new TimelineGroup("one", "Housing", TimelineGroup.Color.TEAL, "a", "a", false)));
        var valid = message(DocumentCodec.encode(document));
        List<DocumentProto.Document> malformed = List.of(
                valid.toBuilder().setSchemaVersion(12).build(),
                valid.toBuilder()
                        .addTimelineGroups(
                                valid.getTimelineGroups(0).toBuilder().setId("overlap"))
                        .build(),
                valid.toBuilder()
                        .setTimelineGroups(
                                0, valid.getTimelineGroups(0).toBuilder().setColor("MAUVE"))
                        .build(),
                valid.toBuilder()
                        .setTimelineGroups(
                                0, valid.getTimelineGroups(0).toBuilder().setLastFeatureId("missing"))
                        .build());
        for (var message : malformed) {
            byte[] original = envelope(message);
            byte[] input = original.clone();
            assertThatThrownBy(() -> DocumentCodec.decode(input)).isInstanceOf(DocumentFormatException.class);
            assertThat(input).containsExactly(original);
        }
    }

    @Test
    void newerMajorMinorPatchAndFinalReleaseAreRejected() throws Exception {
        var current = ReleaseVersion.parse(Version.version());
        var future = new java.util.ArrayList<String>();
        future.add((current.major() + 1) + ".0.0");
        future.add(current.major() + "." + (current.minor() + 1) + ".0");
        future.add(current.major() + "." + current.minor() + "." + (current.patch() + 1));
        if (current.snapshot()) future.add(Version.version().replace("-SNAPSHOT", ""));
        var message = message(DocumentCodec.encode(CadDocument.empty()));
        for (String version : future) {
            byte[] bytes =
                    envelope(message.toBuilder().setApplicationVersion(version).build());
            var error = org.assertj.core.api.Assertions.catchThrowableOfType(
                    () -> DocumentCodec.decode(bytes), DocumentFormatException.class);
            assertThat(error.getMessage().contains("VoxelBrew " + version)).isTrue();
            assertThat(error.getMessage().contains("supported version " + Version.version()))
                    .isTrue();
            assertThat(error.getMessage().contains("Update VoxelBrew")).isTrue();
        }
    }

    @Test
    void malformedWriterVersionsAreNotTreatedAsLegacy() throws Exception {
        var message = message(DocumentCodec.encode(CadDocument.empty()));
        for (String version : List.of(" ", "1.2", "v1.2.3", "01.2.3", "-1.0.0", "1.2.3-rc1", "65535.0.0")) {
            byte[] bytes =
                    envelope(message.toBuilder().setApplicationVersion(version).build());
            var error = org.assertj.core.api.Assertions.catchThrowableOfType(
                    () -> DocumentCodec.decode(bytes), DocumentFormatException.class);
            assertThat(error.getMessage().contains("Invalid .vxb application version"))
                    .as(() -> "Unexpected diagnostic for writer version '" + version + "': " + error.getMessage())
                    .isTrue();
        }
    }
}
