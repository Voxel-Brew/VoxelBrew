package dev.voxelbrew.exporter;

import static dev.voxelbrew.exporter.ThreeMfExporter.text;
import static dev.voxelbrew.exporter.ThreeMfExporter.transformValues;
import static dev.voxelbrew.exporter.ThreeMfExporter.writeMesh;

import dev.voxelbrew.api.exporter.*;
import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.BodyInstance;
import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.mesh.*;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.engine.persistence.DocumentCodec;
import dev.voxelbrew.engine.printing.*;
import dev.voxelbrew.util.preferences.PluginDirectorySource;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/** OrcaSlicer project export for the complete Slicer workspace. */
@RequiredArgsConstructor
public final class SlicerProjectExporter implements Exporter<FileExportDialog.Destination> {
    @NonNull
    private final Path plugins;

    @NonNull
    private final TranslationService translations;

    private record Part(int id, String type) {}

    private record ProjectObject(int id, String name, int filament, Transform placement, List<Part> parts) {}

    private record Plate(String name, List<ProjectObject> objects) {}

    static void write(CadDocument document, Map<String, MeshData> meshes, OutputStream output) throws IOException {
        var original = document.printSetup();
        // The active plate is a UI selection. Keep the serialized project independent of it.
        var saved = original.selectPlate(original.plates().getFirst().id());
        var setup =
                NozzleTemperatureFormula.resolve(saved, document.parameters()).forManufacturing();
        var profile = PrintProfile.resolve(setup);
        var instances = setup.plates().stream()
                .flatMap(plate -> plate.instances().stream())
                .toList();
        var palette = PlateFilaments.from(document, profile, instances);
        try (var zip = new ZipOutputStream(output)) {
            text(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
                      <Default Extension="config" ContentType="text/plain"/>
                    </Types>
                    """);
            text(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Target="/3D/3dmodel.model" Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
                    </Relationships>
                    """);
            var plates = writeModel(zip, saved, profile.printer(), meshes, palette);
            writePlateSettings(zip, plates);
            text(zip, "Metadata/project_settings.config", OrcaProjectSettings.json(setup, profile, palette));
        } catch (XMLStreamException failure) {
            throw new IOException("3MF project XML write failed", failure);
        }
    }

    private static List<Plate> writeModel(
            ZipOutputStream zip,
            PrintSetup setup,
            PrintProfile.Printer printer,
            Map<String, MeshData> meshes,
            PlateFilaments palette)
            throws IOException, XMLStreamException {
        var xml = startXml(zip, "3D/3dmodel.model");
        xml.writeStartElement("model");
        xml.writeDefaultNamespace("http://schemas.microsoft.com/3dmanufacturing/core/2015/02");
        xml.writeNamespace("BambuStudio", "http://schemas.bambulab.com/package/2021");
        xml.writeNamespace("voxelbrew", "https://voxelbrew.dev/3mf/2026");
        xml.writeAttribute("unit", "millimeter");
        modelMetadata(xml, "Application", "OrcaSlicer-2.5.0", false);
        modelMetadata(xml, "BambuStudio:3mfVersion", "1", false);
        modelMetadata(xml, "voxelbrew:printSetup", DocumentCodec.encodePrintSetupJson(setup), true);
        xml.writeStartElement("resources");
        var meshIds = new HashMap<String, Integer>();
        int nextId = 1;
        var plates = new ArrayList<Plate>();
        int columns = (int) Math.ceil(Math.sqrt(setup.plates().size()));
        var bed = printer.bed();
        double width = extent(bed.stream().map(PrintProfile.Point::x).toList());
        double depth = extent(bed.stream().map(PrintProfile.Point::y).toList());
        for (var plate : setup.plates()) {
            int index = plates.size();
            // The Orca project stores global coordinates using a square plate grid with 20% gaps.
            var origin = Transform.translation(index % columns * width * 1.2, -(index / columns) * depth * 1.2, 0);
            var objects = new ArrayList<ProjectObject>();
            for (BodyInstance instance : plate.instances()) {
                var mesh = meshes.get(instance.bodyId());
                if (mesh == null) throw new IOException("Missing geometry for print instance " + instance.id());
                Integer meshId = meshIds.get(instance.bodyId());
                if (meshId == null) {
                    meshId = nextId++;
                    meshIds.put(instance.bodyId(), meshId);
                    meshResource(xml, meshId, MeshValidation.weld(mesh));
                }
                var parts = new ArrayList<Part>();
                parts.add(new Part(meshId, "normal_part"));
                if (!setup.supportsDisabled()) {
                    for (var support : plate.supports()) {
                        if (!support.instanceId().equals(instance.id())) continue;
                        var type = switch (support.role()) {
                            case BLOCKER -> "support_blocker";
                            case ENFORCER -> "support_enforcer";
                            case SOLID_SUPPORT -> "normal_part";
                        };
                        meshResource(xml, nextId, MeshGeometry.box(support));
                        parts.add(new Part(nextId++, type));
                    }
                }
                int objectId = nextId++;
                xml.writeStartElement("object");
                xml.writeAttribute("id", Integer.toString(objectId));
                xml.writeAttribute("type", "model");
                xml.writeAttribute("name", instance.bodyId());
                xml.writeAttribute("auto_drop", "0");
                xml.writeStartElement("components");
                for (var part : parts) {
                    xml.writeEmptyElement("component");
                    xml.writeAttribute("objectid", Integer.toString(part.id()));
                }
                xml.writeEndElement();
                xml.writeEndElement();
                objects.add(new ProjectObject(
                        objectId,
                        instance.bodyId(),
                        palette.bodies().get(instance.bodyId()),
                        origin.compose(instance.transform()),
                        parts));
            }
            plates.add(new Plate(plate.name(), objects));
        }
        xml.writeEndElement();
        xml.writeStartElement("build");
        for (var plate : plates) {
            for (var object : plate.objects()) {
                xml.writeEmptyElement("item");
                xml.writeAttribute("objectid", Integer.toString(object.id()));
                xml.writeAttribute("transform", transformValues(object.placement()));
            }
        }
        xml.writeEndElement();
        endXml(zip, xml);
        return plates;
    }

    private static double extent(List<Double> coordinates) {
        return Collections.max(coordinates) - Collections.min(coordinates);
    }

    private static void meshResource(XMLStreamWriter xml, int id, MeshData mesh) throws XMLStreamException {
        xml.writeStartElement("object");
        xml.writeAttribute("id", Integer.toString(id));
        xml.writeAttribute("type", "model");
        writeMesh(xml, mesh);
        xml.writeEndElement();
    }

    private static void writePlateSettings(ZipOutputStream zip, List<Plate> plates)
            throws IOException, XMLStreamException {
        var xml = startXml(zip, "Metadata/model_settings.config");
        xml.writeStartElement("config");
        for (var plate : plates) {
            for (var object : plate.objects()) {
                xml.writeStartElement("object");
                xml.writeAttribute("id", Integer.toString(object.id()));
                xml.writeAttribute("auto_drop", "0");
                metadata(xml, "name", object.name());
                metadata(xml, "extruder", Integer.toString(object.filament()));
                for (var part : object.parts()) {
                    xml.writeEmptyElement("part");
                    xml.writeAttribute("id", Integer.toString(part.id()));
                    xml.writeAttribute("subtype", part.type());
                }
                xml.writeEndElement();
            }
        }
        for (int i = 0; i < plates.size(); i++) {
            var plate = plates.get(i);
            xml.writeStartElement("plate");
            metadata(xml, "plater_id", Integer.toString(i + 1));
            metadata(xml, "plater_name", plate.name());
            metadata(xml, "locked", "false");
            for (var object : plate.objects()) {
                xml.writeStartElement("model_instance");
                metadata(xml, "object_id", Integer.toString(object.id()));
                metadata(xml, "instance_id", "0");
                metadata(xml, "identify_id", Integer.toString(object.id()));
                xml.writeEndElement();
            }
            xml.writeEndElement();
        }
        endXml(zip, xml);
    }

    private static void metadata(XMLStreamWriter xml, String key, String value) throws XMLStreamException {
        xml.writeEmptyElement("metadata");
        xml.writeAttribute("key", key);
        xml.writeAttribute("value", value);
    }

    private static void modelMetadata(XMLStreamWriter xml, String key, String value, boolean preserve)
            throws XMLStreamException {
        xml.writeStartElement("metadata");
        xml.writeAttribute("name", key);
        if (preserve) xml.writeAttribute("preserve", "1");
        xml.writeCharacters(value);
        xml.writeEndElement();
    }

    private static XMLStreamWriter startXml(ZipOutputStream zip, String path) throws IOException, XMLStreamException {
        zip.putNextEntry(new ZipEntry(path));
        var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(zip, "UTF-8");
        xml.writeStartDocument("UTF-8", "1.0");
        return xml;
    }

    private static void endXml(ZipOutputStream zip, XMLStreamWriter xml) throws IOException, XMLStreamException {
        xml.writeEndElement();
        xml.writeEndDocument();
        xml.flush();
        zip.closeEntry();
    }

    @Override
    public Optional<FileExportDialog.Destination> export(CadDocument document, ExportWindow window) throws IOException {
        var destination =
                window.show(new FileExportDialog(translations.translate("print.export3mf"), "3mf", translations));
        if (destination.isEmpty()) return destination;
        var directory = window instanceof PluginDirectorySource source ? source.pluginDirectory() : plugins;
        var model = ManufacturingModels.evaluate(document, MeshOptions.DEFAULT, directory);
        AtomicExport.write(destination.get(), output -> write(document, model.meshes(), output));
        return destination;
    }
}
