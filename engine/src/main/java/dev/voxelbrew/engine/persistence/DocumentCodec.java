package dev.voxelbrew.engine.persistence;

import com.google.protobuf.Message;
import dev.voxelbrew.api.model.BodyInstance;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.TimelineGroup;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.util.Version;
import dev.voxelbrew.util.update.ReleaseVersion;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;

/**
 * In-memory CAD document schema, integrity envelope and stable revision fingerprint. File readers
 * and writers live in the import/export projects.
 */
public final class DocumentCodec {
    public static final int SCHEMA_VERSION = 10;
    public static final int LATEST_SCHEMA_VERSION = 14;
    private static final int DERIVED_GCODE_SCHEMA_VERSION = 14;
    private static final int TIMELINE_SCHEMA_VERSION = 13;
    private static final int REFERENCE_DIMENSION_SCHEMA_VERSION = 12;
    private static final int PRINT_ARTIFACT_SCHEMA_VERSION = 11;
    private static final byte[] MAGIC = {'J', 'C', 'A', 'D', 13, 37, 13, 37};
    private static final int HEADER = 44;
    private static final int MAX_PAYLOAD = 128 * 1024 * 1024;

    public static final int MAX_ENCODED_BYTES = MAX_PAYLOAD + HEADER;

    public static CadDocument decode(byte[] bytes) throws IOException {
        byte[] payload = verifiedPayload(bytes);
        try {
            DocumentProto.Document message = DocumentProto.Document.parseFrom(payload);
            if (message.getSchemaVersion() < SCHEMA_VERSION || message.getSchemaVersion() > LATEST_SCHEMA_VERSION) {
                throw new DocumentFormatException("Unsupported .vxb schema "
                        + message.getSchemaVersion()
                        + "; supported version is "
                        + LATEST_SCHEMA_VERSION
                        + ". File is read-only; no write performed.");
            }
            if (message.getTimelineGroupsCount() > 0 && message.getSchemaVersion() < TIMELINE_SCHEMA_VERSION) {
                throw new DocumentFormatException("Timeline groups require .vxb schema 13");
            }
            requireSupportedApplicationVersion(message.getApplicationVersion());
            if (unknownFields(message)) {
                throw new DocumentFormatException(
                        "Document contains unsupported fields; file is read-only to prevent data loss");
            }
            if (message.getUnits() != DocumentProto.Units.MILLIMETERS) {
                throw new DocumentFormatException("Unsupported document units; expected MILLIMETERS");
            }
            var document = new CadDocument(
                    message.getDocumentId(),
                    message.getFeaturesList().stream()
                            .map(DocumentCodec::fromProto)
                            .toList(),
                    message.getCursor(),
                    message.hasPrintSetup() ? fromProto(message.getPrintSetup()) : PrintSetup.empty(),
                    message.hasParameters()
                            ? ParameterCodec.fromProto(message.getParameters())
                                    .withUuidGenerator(new dev.voxelbrew.api.model.UuidGenerator(message.getNextUuid()))
                            : dev.voxelbrew.api.model.parameters.ParameterSet.empty()
                                    .withUuidGenerator(
                                            new dev.voxelbrew.api.model.UuidGenerator(message.getNextUuid())),
                    message.getBodyStylesMap().entrySet().stream()
                            .collect(java.util.stream.Collectors.toMap(
                                    java.util.Map.Entry::getKey,
                                    e -> new dev.voxelbrew.api.model.BodyStyle(
                                            e.getValue().getMaterial(),
                                            e.getValue().getColor()))),
                    message.getBodyNamesMap(),
                    message.getFeatureNamesMap(),
                    readGcode(message),
                    message.getPrintArtifactsMap().entrySet().stream()
                            .collect(java.util.stream.Collectors.toMap(
                                    java.util.Map.Entry::getKey,
                                    e -> new dev.voxelbrew.api.model.printing.PrintArtifact(
                                            e.getValue().getFormat(),
                                                    java.util.Base64.getEncoder()
                                                            .encodeToString(e.getValue()
                                                                    .getPayload()
                                                                    .toByteArray()),
                                            e.getValue().getSha256(),
                                                    e.getValue().getMetadataMap()))),
                    message.getTimelineGroupsList().stream()
                            .map(group -> new TimelineGroup(
                                    group.getId(),
                                    group.getName(),
                                    TimelineGroup.Color.valueOf(group.getColor()),
                                    group.getFirstFeatureId(),
                                    group.getLastFeatureId(),
                                    group.getRolled()))
                            .toList());
            document.parameters().builtins().fileVersion(message.getFileVersion());
            return document;
        } catch (DocumentFormatException failure) {
            throw failure;
        } catch (IOException | IllegalArgumentException failure) {
            throw new DocumentFormatException("Invalid .vxb feature definitions: " + failure.getMessage(), failure);
        }
    }

    private static byte[] verifiedPayload(byte[] bytes) throws IOException {
        int size = bytes.length;
        if (size < HEADER || size > MAX_PAYLOAD + HEADER) {
            throw new DocumentFormatException(
                    "Invalid or truncated .vxb file: expected a complete header and <=128 MiB payload");
        }
        bytes = bytes.clone();
        if (!Arrays.equals(MAGIC, Arrays.copyOf(bytes, MAGIC.length))) {
            throw new DocumentFormatException("Not a VoxelBrew .vxb file (magic mismatch)");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        buffer.position(8);
        int length = buffer.getInt();
        if (length < 1 || length > MAX_PAYLOAD || length != bytes.length - HEADER) {
            throw new DocumentFormatException("Truncated or damaged .vxb payload: length does not match the header");
        }
        byte[] expectedHash = new byte[32];
        buffer.get(expectedHash);
        byte[] payload = new byte[length];
        buffer.get(payload);
        if (!MessageDigest.isEqual(expectedHash, sha256(payload))) {
            throw new DocumentFormatException("Damaged .vxb file: payload checksum mismatch");
        }
        return payload;
    }

    /** Parses strict ProtoJSON, applying the same schema, size and domain validation as VXB. */
    public static CadDocument decodeJson(String json) throws IOException {
        var message = DocumentProto.Document.newBuilder();
        try {
            com.google.protobuf.util.JsonFormat.parser().merge(json, message);
            byte[] payload = message.build().toByteArray();
            if (payload.length > MAX_PAYLOAD) throw new DocumentFormatException("Document exceeds 128 MiB limit");
            return decode(ByteBuffer.allocate(HEADER + payload.length)
                    .put(MAGIC)
                    .putInt(payload.length)
                    .put(sha256(payload))
                    .put(payload)
                    .array());
        } catch (DocumentFormatException failure) {
            throw failure;
        } catch (IOException | IllegalArgumentException failure) {
            throw new DocumentFormatException("Invalid JSON document: " + failure.getMessage(), failure);
        }
    }

    /** Encodes the shared document schema without accessing the filesystem. */
    public static byte[] encode(CadDocument document) throws IOException {
        return encode(document, document.parameters().builtins().fileVersion());
    }

    /** Complete, readable ProtoJSON representation of the persisted document schema. */
    public static String encodeJson(CadDocument document) throws IOException {
        decode(encode(document));
        return com.google.protobuf.util.JsonFormat.printer()
                .print(toProto(document).toBuilder()
                        .setFileVersion(document.parameters().builtins().fileVersion())
                        .setApplicationVersion(Version.version())
                        .build());
    }

    public static byte[] encode(CadDocument document, long fileVersion) throws IOException {
        byte[] payload = toProto(document).toBuilder()
                .setFileVersion(fileVersion)
                .setApplicationVersion(Version.version())
                .build()
                .toByteArray();
        if (payload.length > MAX_PAYLOAD) {
            throw new IOException("Document exceeds 128 MiB limit");
        }
        ByteBuffer bytes = ByteBuffer.allocate(HEADER + payload.length)
                .put(MAGIC)
                .putInt(payload.length)
                .put(sha256(payload))
                .put(payload);
        return bytes.array();
    }

    private static void requireSupportedApplicationVersion(String savedVersion) throws DocumentFormatException {
        // Legacy documents have no writer version. Their schema still determines how to read them.
        if (savedVersion.isEmpty()) return;
        ReleaseVersion saved;
        try {
            saved = ReleaseVersion.parse(savedVersion);
            if (!saved.toString().equals(savedVersion)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw new DocumentFormatException(
                    "Invalid .vxb application version; expected A.B.C or A.B.C-SNAPSHOT", invalid);
        }
        String supportedVersion = Version.version();
        if (saved.compareTo(ReleaseVersion.parse(supportedVersion)) > 0) {
            throw new DocumentFormatException("This file was saved by VoxelBrew "
                    + savedVersion
                    + ", which is newer than supported version "
                    + supportedVersion
                    + ". Update VoxelBrew to open it. No changes were made.");
        }
    }

    private static Feature fromProto(DocumentProto.Feature feature) {
        String id = feature.getId();
        return switch (feature.getDefinitionCase()) {
            case SKETCH -> {
                var sketch = feature.getSketch();
                var plane = plane(sketch.getPlane());
                Feature.Profile profile = switch (sketch.getProfileCase()) {
                    case RECTANGLE -> {
                        var r = sketch.getRectangle();
                        yield new Feature.Rectangle(r.getX(), r.getY(), r.getWidth(), r.getHeight());
                    }
                    case CIRCLE -> {
                        var c = sketch.getCircle();
                        yield new Feature.Circle(c.getCenterX(), c.getCenterY(), c.getDiameter());
                    }
                    case CONSTRAINED -> new Feature.Constrained(SketchCodec.fromProto(sketch.getConstrained()));
                    case PROFILE_NOT_SET ->
                        throw new IllegalArgumentException("Feature '" + id + "': missing sketch profile");
                };
                yield new Feature.Sketch(id, sketch.getProfileId(), plane, profile);
            }
            case EXTRUDE ->
                new Feature.Extrude(
                        id,
                        profileRef(feature.getExtrude().getProfile()),
                        feature.getExtrude().getDistance());
            case THROUGH_CUT ->
                new Feature.ThroughCut(
                        id,
                        profileRef(feature.getThroughCut().getProfile()),
                        new Feature.BodyRef(
                                feature.getThroughCut().getBody().getFeatureId(),
                                feature.getThroughCut().getBody().getOutputName()));
            case SPLIT_BODY -> {
                var s = feature.getSplitBody();
                yield new Feature.SplitBody(
                        id,
                        new Feature.BodyRef(
                                s.getBody().getFeatureId(), s.getBody().getOutputName()),
                        new Feature.SplitPlane(s.getNormalX(), s.getNormalY(), s.getNormalZ(), s.getOffset()));
            }
            case EDGE_FINISH -> {
                var f = feature.getEdgeFinish();
                yield new Feature.EdgeFinish(
                        id,
                        new Feature.BodyRef(
                                f.getBody().getFeatureId(), f.getBody().getOutputName()),
                        f.getKind() == DocumentProto.EdgeFinish.Kind.CHAMFER
                                ? Feature.EdgeFinish.Kind.CHAMFER
                                : Feature.EdgeFinish.Kind.FILLET,
                        f.getSize(),
                        f.getEdgesList());
            }
            case SHELL -> {
                var s = feature.getShell();
                yield new Feature.Shell(
                        id,
                        new Feature.BodyRef(
                                s.getBody().getFeatureId(), s.getBody().getOutputName()),
                        s.getThickness(),
                        s.getRemovedFace());
            }
            case CUSTOM -> {
                var custom = feature.getCustom();
                yield new Feature.Custom(
                        id,
                        custom.getProviderId(),
                        custom.getType(),
                        custom.getPayloadVersion(),
                        custom.getPayload().toByteArray());
            }
            case CONSTRUCTION -> {
                var value = feature.getConstruction();
                yield new dev.voxelbrew.api.model.ConstructionFeature(
                        feature.getId(),
                        dev.voxelbrew.api.model.construction.ConstructionTools.Tool.valueOf(value.getTool()),
                        value.getInputsList().stream()
                                .map(i -> new dev.voxelbrew.api.model.ConstructionFeature.Input(
                                        dev.voxelbrew.api.model.ConstructionFeature.Selection.valueOf(i.getSelection()),
                                        i.getSource(),
                                        i.getOutput(),
                                        i.getIndex(),
                                        new dev.voxelbrew.api.model.construction.ConstructionGeometry.Vector(
                                                i.getX(), i.getY(), i.getZ())))
                                .toList(),
                        value.getValue(),
                        value.getAlternate());
            }
            case DEFINITION_NOT_SET ->
                throw new IllegalArgumentException("Feature '" + id + "': missing or unsupported feature definition");
        };
    }

    /** Includes CAD definitions and print setup, excluding timeline groups, writer version and derived output. */
    public static String fingerprint(CadDocument document) {
        var definition = toProto(document.withGcode(java.util.Map.of())).toBuilder()
                .clearFileVersion()
                .clearTimelineGroups()
                .setSchemaVersion(SCHEMA_VERSION);
        var projectGcode = dev.voxelbrew.util.preferences.PrinterProfileGcode.projectSettings(
                document.printSetup().workspaceSettings());
        var processSettings = dev.voxelbrew.engine.printing.SliceProcessOptions.read(document.printSetup());
        var bedSettings = dev.voxelbrew.api.model.printing.BedSettings.read(document.printSetup());
        definition.setPrintSetup(definition.getPrintSetup().toBuilder()
                .clearWorkspaceSettings()
                .putAllWorkspaceSettings(dev.voxelbrew.engine.printing.NozzleTemperatureFormula.copySettings(
                        document.printSetup(), bedSettings.applyTo(processSettings.applyTo(projectGcode)))));
        return java.util.HexFormat.of().formatHex(sha256(definition.build().toByteArray()));
    }

    private static java.util.Map<String, List<String>> readGcode(DocumentProto.Document message) throws IOException {
        var jobs = new java.util.HashMap<String, List<String>>();
        message.getGcodeMap().forEach((plate, job) -> jobs.put(plate, job.getLinesList()));
        for (var entry : message.getPrintArtifactsMap().entrySet()) {
            var artifact = entry.getValue();
            if (!artifact.getDeriveGcode()) continue;
            if (message.getSchemaVersion() < DERIVED_GCODE_SCHEMA_VERSION
                    || !"gcode".equals(artifact.getFormat())
                    || jobs.containsKey(entry.getKey())) {
                throw new DocumentFormatException("Invalid derived G-code for plate " + entry.getKey());
            }
            var lines = new java.util.ArrayList<String>();
            try (var reader = previewReader(artifact.getPayload())) {
                for (String line; (line = reader.readLine()) != null; ) lines.add(line);
            } catch (IOException failure) {
                throw new DocumentFormatException("Invalid UTF-8 in derived G-code", failure);
            }
            jobs.put(entry.getKey(), lines);
        }
        return jobs;
    }

    private static java.io.BufferedReader previewReader(com.google.protobuf.ByteString payload) {
        return new java.io.BufferedReader(new java.io.InputStreamReader(
                payload.newInput(), java.nio.charset.StandardCharsets.UTF_8.newDecoder()));
    }

    private static boolean matchesPreview(com.google.protobuf.ByteString payload, List<String> lines) {
        if (lines == null) return false;
        try (var reader = previewReader(payload)) {
            var expected = lines.iterator();
            for (String line; (line = reader.readLine()) != null; ) {
                if (!expected.hasNext() || !line.equals(expected.next())) return false;
            }
            return !expected.hasNext();
        } catch (IOException invalidText) {
            // Preserve both representations when decoding would be lossy.
            return false;
        }
    }

    private static int schemaVersion(CadDocument document) {
        if (!document.timelineGroups().isEmpty()) return TIMELINE_SCHEMA_VERSION;
        for (var feature : document.features()) {
            if (feature instanceof Feature.Sketch sketch
                    && sketch.profile() instanceof Feature.Constrained constrained
                    && constrained.geometry().constraints().stream()
                            .anyMatch(dev.voxelbrew.engine.sketch.SketchConstraints::referenceDimension)) {
                return REFERENCE_DIMENSION_SCHEMA_VERSION;
            }
        }
        return document.printArtifacts().isEmpty() ? SCHEMA_VERSION : PRINT_ARTIFACT_SCHEMA_VERSION;
    }

    private static DocumentProto.Document toProto(CadDocument document) {
        var message = DocumentProto.Document.newBuilder()
                .setSchemaVersion(schemaVersion(document))
                .setFileVersion(document.parameters().builtins().fileVersion())
                .setNextUuid(document.uuidGenerator().nextValue())
                .setDocumentId(document.id())
                .setUnits(DocumentProto.Units.MILLIMETERS)
                .setCursor(document.cursor())
                .setPrintSetup(toProto(document.printSetup()))
                .setParameters(ParameterCodec.toProto(document.parameters()));
        document.features().forEach(feature -> message.addFeatures(toProto(feature)));
        document.timelineGroups()
                .forEach(group -> message.addTimelineGroups(DocumentProto.TimelineGroup.newBuilder()
                        .setId(group.id())
                        .setName(group.name())
                        .setColor(group.color().name())
                        .setFirstFeatureId(group.firstFeatureId())
                        .setLastFeatureId(group.lastFeatureId())
                        .setRolled(group.rolled())));
        document.printArtifacts().entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByKey())
                .forEach(entry -> {
                    var artifact = entry.getValue();
                    var payload = com.google.protobuf.ByteString.copyFrom(artifact.bytes());
                    boolean derive = "gcode".equals(artifact.format())
                            && matchesPreview(payload, document.gcode().get(entry.getKey()));
                    if (derive) message.setSchemaVersion(DERIVED_GCODE_SCHEMA_VERSION);
                    message.putPrintArtifacts(
                            entry.getKey(),
                            DocumentProto.PrintArtifact.newBuilder()
                                    .setFormat(artifact.format())
                                    .setPayload(payload)
                                    .setDeriveGcode(derive)
                                    .setSha256(artifact.sha256())
                                    .putAllMetadata(artifact.metadata())
                                    .build());
                });
        document.gcode().entrySet().stream()
                .filter(entry -> !message.containsPrintArtifacts(entry.getKey())
                        || !message.getPrintArtifactsOrThrow(entry.getKey()).getDeriveGcode())
                .sorted(java.util.Map.Entry.comparingByKey())
                .forEach(entry -> message.putGcode(
                        entry.getKey(),
                        DocumentProto.Gcode.newBuilder()
                                .addAllLines(entry.getValue())
                                .build()));
        document.bodyNames().entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByKey())
                .forEach(entry -> message.putBodyNames(entry.getKey(), entry.getValue()));
        document.featureNames().entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByKey())
                .forEach(entry -> message.putFeatureNames(entry.getKey(), entry.getValue()));
        document.bodyStyles().entrySet().stream()
                .sorted(java.util.Map.Entry.comparingByKey())
                .forEach(e -> message.putBodyStyles(
                        e.getKey(),
                        DocumentProto.BodyStyle.newBuilder()
                                .setMaterial(e.getValue().material())
                                .setColor(e.getValue().color())
                                .build()));
        return message.build();
    }

    private static HardwareSettings fromProto(DocumentProto.PrinterSnapshot p) {
        return new HardwareSettings(
                new PrintProfile.Printer(
                        p.getId(),
                        p.getName(),
                        p.getNozzleMm(),
                        p.getBedList().stream()
                                .map(v -> new PrintProfile.Point(v.getX(), v.getY()))
                                .toList(),
                        p.getExcludedZonesList().stream()
                                .map(z -> z.getPointsList().stream()
                                        .map(v -> new PrintProfile.Point(v.getX(), v.getY()))
                                        .toList())
                                .toList(),
                        p.getUsableHeight(),
                        p.getFirmware(),
                        p.getOutputFormat()),
                p.getManufacturer(),
                p.getFilamentDiameter(),
                p.getToolCount(),
                p.getGenericGcode(),
                p.getModified());
    }

    private static DocumentProto.PrinterPoint point(PrintProfile.Point p) {
        return DocumentProto.PrinterPoint.newBuilder().setX(p.x()).setY(p.y()).build();
    }

    private static DocumentProto.PrinterSnapshot toProto(HardwareSettings definition) {
        var p = definition.printer();
        var out = DocumentProto.PrinterSnapshot.newBuilder()
                .setId(p.id())
                .setName(p.name())
                .setManufacturer(definition.manufacturer())
                .setNozzleMm(p.nozzleMm())
                .addAllBed(p.bed().stream().map(DocumentCodec::point).toList())
                .setUsableHeight(p.usableHeight())
                .setFirmware(p.firmware())
                .setOutputFormat(p.outputFormat())
                .setFilamentDiameter(definition.filamentDiameter())
                .setToolCount(definition.toolCount())
                .setGenericGcode(definition.genericGcode())
                .setModified(definition.modified());
        for (var zone : p.excludedZones()) {
            out.addExcludedZones(DocumentProto.PrinterPolygon.newBuilder()
                    .addAllPoints(zone.stream().map(DocumentCodec::point).toList()));
        }
        return out.build();
    }

    private static PrintSetup fromProto(DocumentProto.PrintSetup setup) {
        if (setup.hasPrinterSnapshot() && setup.getVersion() != 4) {
            throw new IllegalArgumentException("Printer snapshot requires print setup version 4");
        }
        if (setup.getVersion() >= 2 && setup.getVersion() <= 4) {
            var base = fromProto(setup.toBuilder()
                    .setVersion(1)
                    .clearPrinterSnapshot()
                    .clearPlates()
                    .clearActivePlateId()
                    .build());
            var plates = setup.getPlatesList().stream()
                    .map(plate -> {
                        var contents = fromProto(setup.toBuilder()
                                .setVersion(1)
                                .clearPrinterSnapshot()
                                .clearPlates()
                                .clearActivePlateId()
                                .clearInstances()
                                .addAllInstances(plate.getInstancesList())
                                .clearSupports()
                                .addAllSupports(plate.getSupportsList())
                                .build());
                        return new PrintPlate(
                                plate.getId(), plate.getName(), contents.instances(), contents.supports());
                    })
                    .toList();
            return new PrintSetup(
                            base.id(),
                            setup.getVersion(),
                            base.backendId(),
                            base.printerId(),
                            base.materialId(),
                            base.process(),
                            plates,
                            setup.getActivePlateId(),
                            setup.hasPrinterSnapshot() ? fromProto(setup.getPrinterSnapshot()) : null,
                            setup.getWorkspaceSettingsMap())
                    .withSupportsDisabled(setup.getSupportsDisabled());
        }
        var p = setup.getProcess();
        var process = new ProcessSettings(
                p.getLayerHeight(),
                p.getWalls(),
                p.getInfillPercent(),
                p.getAutomaticSupports(),
                p.getSupportsOnBedOnly(),
                p.getSupportThreshold(),
                p.getSupportContactGap(),
                p.getInterfaceLayers(),
                p.getBrimWidth(),
                p.getRaftLayers());
        return new PrintSetup(
                        setup.getId(),
                        setup.getVersion(),
                        setup.getBackendId(),
                        setup.getPrinterId(),
                        setup.getMaterialId(),
                        process,
                        setup.getInstancesList().stream()
                                .map(i -> new BodyInstance(
                                        i.getId(),
                                        i.getBodyId(),
                                        new Transform(i.getTransformList().stream()
                                                .mapToDouble(Double::doubleValue)
                                                .toArray())))
                                .toList(),
                        setup.getSupportsList().stream()
                                .map(s -> new SupportVolume(
                                        s.getId(),
                                        s.getInstanceId(),
                                        switch (s.getRole()) {
                                            case BLOCKER -> SupportVolume.Role.BLOCKER;
                                            case ENFORCER -> SupportVolume.Role.ENFORCER;
                                            case SOLID_SUPPORT -> SupportVolume.Role.SOLID_SUPPORT;
                                            default ->
                                                throw new IllegalArgumentException(
                                                        "Unsupported support role " + s.getRole());
                                        },
                                        s.getX(),
                                        s.getY(),
                                        s.getZ(),
                                        s.getWidth(),
                                        s.getDepth(),
                                        s.getHeight()))
                                .toList())
                .withWorkspaceSettings(setup.getWorkspaceSettingsMap())
                .withSupportsDisabled(setup.getSupportsDisabled());
    }

    /** Portable metadata for a manufacturing package, using the same schema as VXB and JSON. */
    public static String encodePrintSetupJson(PrintSetup setup) throws IOException {
        return com.google.protobuf.util.JsonFormat.printer().sortingMapKeys().print(toProto(setup));
    }

    private static DocumentProto.PrintSetup toProto(PrintSetup setup) {
        var p = setup.process();
        var out = DocumentProto.PrintSetup.newBuilder()
                .setId(setup.id())
                .setVersion(setup.version())
                .setBackendId(setup.backendId())
                .setPrinterId(setup.printerId())
                .setMaterialId(setup.materialId())
                .setSupportsDisabled(setup.supportsDisabled())
                .putAllWorkspaceSettings(new java.util.TreeMap<>(setup.workspaceSettings()))
                .setProcess(DocumentProto.PrintProcess.newBuilder()
                        .setLayerHeight(p.layerHeight())
                        .setWalls(p.walls())
                        .setInfillPercent(p.infillPercent())
                        .setAutomaticSupports(p.automaticSupports())
                        .setSupportsOnBedOnly(p.supportsOnBedOnly())
                        .setSupportThreshold(p.supportThreshold())
                        .setSupportContactGap(p.supportContactGap())
                        .setInterfaceLayers(p.interfaceLayers())
                        .setBrimWidth(p.brimWidth())
                        .setRaftLayers(p.raftLayers()));
        if (setup.printerSnapshot() != null) out.setPrinterSnapshot(toProto(setup.printerSnapshot()));
        for (var i : setup.instances()) {
            out.addInstances(DocumentProto.PrintInstance.newBuilder()
                    .setId(i.id())
                    .setBodyId(i.bodyId())
                    .addAllTransform(
                            Arrays.stream(i.transform().matrix()).boxed().toList()));
        }
        for (var s : setup.supports()) {
            out.addSupports(DocumentProto.SupportVolume.newBuilder()
                    .setId(s.id())
                    .setInstanceId(s.instanceId())
                    .setRole(
                            switch (s.role()) {
                                case BLOCKER -> DocumentProto.SupportVolume.Role.BLOCKER;
                                case ENFORCER -> DocumentProto.SupportVolume.Role.ENFORCER;
                                case SOLID_SUPPORT -> DocumentProto.SupportVolume.Role.SOLID_SUPPORT;
                            })
                    .setX(s.x())
                    .setY(s.y())
                    .setZ(s.z())
                    .setWidth(s.width())
                    .setDepth(s.depth())
                    .setHeight(s.height()));
        }
        if (setup.version() >= 2) {
            out.setActivePlateId(setup.activePlateId());
            for (var plate : setup.plates()) {
                var contents = toProto(new PrintSetup(
                        setup.id(),
                        1,
                        setup.backendId(),
                        setup.printerId(),
                        setup.materialId(),
                        setup.process(),
                        plate.instances(),
                        plate.supports()));
                out.addPlates(DocumentProto.PrintPlate.newBuilder()
                        .setId(plate.id())
                        .setName(plate.name())
                        .addAllInstances(contents.getInstancesList())
                        .addAllSupports(contents.getSupportsList()));
            }
        }
        return out.build();
    }

    private static DocumentProto.Feature toProto(Feature feature) {
        var out = DocumentProto.Feature.newBuilder().setId(feature.id());
        if (feature instanceof dev.voxelbrew.api.model.ConstructionFeature c) {
            var definition = DocumentProto.Construction.newBuilder()
                    .setTool(c.tool().name())
                    .setValue(c.value())
                    .setAlternate(c.alternate());
            for (var input : c.inputs()) {
                definition.addInputs(DocumentProto.ConstructionInput.newBuilder()
                        .setSelection(input.selection().name())
                        .setSource(input.source())
                        .setOutput(input.output())
                        .setIndex(input.index())
                        .setX(input.position().x())
                        .setY(input.position().y())
                        .setZ(input.position().z()));
            }
            out.setConstruction(definition);
        } else if (feature instanceof Feature.Sketch s) {
            var sketch = DocumentProto.Sketch.newBuilder()
                    .setProfileId(s.profileId())
                    .setPlane(plane(s.plane()));
            if (s.profile() instanceof Feature.Rectangle r) {
                sketch.setRectangle(DocumentProto.Rectangle.newBuilder()
                        .setX(r.x())
                        .setY(r.y())
                        .setWidth(r.width())
                        .setHeight(r.height()));
            } else if (s.profile() instanceof Feature.Circle c) {
                sketch.setCircle(DocumentProto.Circle.newBuilder()
                        .setCenterX(c.centerX())
                        .setCenterY(c.centerY())
                        .setDiameter(c.diameter()));
            } else if (s.profile() instanceof Feature.Constrained c) {
                sketch.setConstrained(SketchCodec.toProto(c.geometry()));
            } else {
                throw new IllegalArgumentException("Feature '" + s.id() + "': unsupported profile");
            }
            out.setSketch(sketch);
        } else if (feature instanceof Feature.Extrude e) {
            out.setExtrude(DocumentProto.Extrude.newBuilder()
                    .setProfile(profileRef(e.profile()))
                    .setDistance(e.distance()));
        } else if (feature instanceof Feature.ThroughCut c) {
            out.setThroughCut(DocumentProto.ThroughCut.newBuilder()
                    .setProfile(profileRef(c.profile()))
                    .setBody(DocumentProto.BodyRef.newBuilder()
                            .setFeatureId(c.body().featureId())
                            .setOutputName(c.body().outputName())));
        } else if (feature instanceof Feature.EdgeFinish f) {
            out.setEdgeFinish(DocumentProto.EdgeFinish.newBuilder()
                    .setBody(DocumentProto.BodyRef.newBuilder()
                            .setFeatureId(f.body().featureId())
                            .setOutputName(f.body().outputName()))
                    .setKind(
                            f.kind() == Feature.EdgeFinish.Kind.FILLET
                                    ? DocumentProto.EdgeFinish.Kind.FILLET
                                    : DocumentProto.EdgeFinish.Kind.CHAMFER)
                    .setSize(f.size())
                    .addAllEdges(f.edges()));
        } else if (feature instanceof Feature.Shell s) {
            out.setShell(DocumentProto.Shell.newBuilder()
                    .setBody(DocumentProto.BodyRef.newBuilder()
                            .setFeatureId(s.body().featureId())
                            .setOutputName(s.body().outputName()))
                    .setThickness(s.thickness())
                    .setRemovedFace(s.removedFace()));
        } else if (feature instanceof Feature.SplitBody s) {
            out.setSplitBody(DocumentProto.SplitBody.newBuilder()
                    .setBody(DocumentProto.BodyRef.newBuilder()
                            .setFeatureId(s.body().featureId())
                            .setOutputName(s.body().outputName()))
                    .setNormalX(s.plane().normalX())
                    .setNormalY(s.plane().normalY())
                    .setNormalZ(s.plane().normalZ())
                    .setOffset(s.plane().offset()));
        } else {
            if (feature instanceof Feature.Custom custom) {
                out.setCustom(DocumentProto.CustomFeature.newBuilder()
                        .setProviderId(custom.providerId())
                        .setType(custom.type())
                        .setPayloadVersion(custom.payloadVersion())
                        .setPayload(com.google.protobuf.ByteString.copyFrom(custom.payload())));
            } else {
                throw new IllegalArgumentException("Unsupported feature " + feature.id());
            }
        }
        return out.build();
    }

    private static Feature.Plane plane(DocumentProto.Plane value) {
        var frame = value.getFrameCount() == 0
                ? dev.voxelbrew.api.model.Transform.IDENTITY
                : new dev.voxelbrew.api.model.Transform(value.getFrameList().stream()
                        .mapToDouble(Double::doubleValue)
                        .toArray());
        dev.voxelbrew.api.model.FaceSupport support = null;
        if (value.hasSupport()) {
            var s = value.getSupport();
            support = new dev.voxelbrew.api.model.FaceSupport(
                    new Feature.BodyRef(s.getBody().getFeatureId(), s.getBody().getOutputName()),
                    s.getNormalX(),
                    s.getNormalY(),
                    s.getNormalZ(),
                    s.getRank(),
                    s.getCount());
        }
        return new Feature.Plane(value.getId(), value.getOffsetZ(), frame, support, value.getConstructionSupport());
    }

    private static DocumentProto.Plane plane(Feature.Plane value) {
        var out = DocumentProto.Plane.newBuilder().setId(value.id()).setOffsetZ(value.offsetZ());
        out.setConstructionSupport(value.constructionSupport());
        for (double coordinate : value.frame().matrix()) out.addFrame(coordinate);
        if (value.support() != null) {
            var s = value.support();
            out.setSupport(DocumentProto.FaceSupport.newBuilder()
                    .setBody(DocumentProto.BodyRef.newBuilder()
                            .setFeatureId(s.body().featureId())
                            .setOutputName(s.body().outputName()))
                    .setNormalX(s.nx())
                    .setNormalY(s.ny())
                    .setNormalZ(s.nz())
                    .setRank(s.rank())
                    .setCount(s.count()));
        }
        return out.build();
    }

    private static Feature.ProfileRef profileRef(DocumentProto.ProfileRef ref) {
        return new Feature.ProfileRef(ref.getSketchId(), ref.getProfileId());
    }

    private static DocumentProto.ProfileRef profileRef(Feature.ProfileRef ref) {
        return DocumentProto.ProfileRef.newBuilder()
                .setSketchId(ref.sketchId())
                .setProfileId(ref.profileId())
                .build();
    }

    private static boolean unknownFields(Message message) {
        if (!message.getUnknownFields().asMap().isEmpty()) {
            return true;
        }
        for (Object value : message.getAllFields().values()) {
            if (value instanceof Message child && unknownFields(child)) {
                return true;
            }
            if (value instanceof List<?> values) {
                for (Object item : values) {
                    if (item instanceof Message child && unknownFields(child)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private DocumentCodec() {}
}
