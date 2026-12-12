package dev.voxelbrew.printer.bambulab;

import com.google.gson.*;
import dev.voxelbrew.api.printer.driver.*;
import dev.voxelbrew.printer.device.DeviceControls;
import dev.voxelbrew.printer.device.DeviceControls.*;
import dev.voxelbrew.printer.internal.*;
import dev.voxelbrew.printer.internal.FilamentRouting.Kind;
import dev.voxelbrew.printer.internal.FilamentRouting.Source;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.DoubleConsumer;
import java.util.zip.ZipFile;
import org.apache.commons.net.ftp.*;

/** LAN device commands use JBambuAPI; file transfer is a separate FTPS operation. */
final class BambuSession implements DeviceTransport {
    private final Connection device;
    private final MqttPeer peer;
    private final java.util.function.Supplier<FTPSClient> transfers;
    private final JsonObject report = new JsonObject();
    private volatile long lastReport;
    private volatile String commandFailure = "";

    private static Source source(Kind kind, int unit, int slot, JsonObject tray) {
        return new Source(
                kind,
                unit,
                slot,
                TransportValues.string(tray.get("tray_type")),
                TransportValues.color(TransportValues.string(tray.get("tray_color"))));
    }

    private static boolean loaded(String occupied, Source source) {
        if (!occupied.matches("(?i)[0-9a-f]{1,16}")) return !source.material().isBlank();
        int bit = source.unit() < 128 ? source.unit() * 4 + source.slot() : source.unit() - 112;
        return (Long.parseUnsignedLong(occupied, 16) & (1L << bit)) != 0;
    }

    BambuSession(Connection device) throws IOException {
        this(device, new LibraryMqttPeer(device), () -> new FTPSClient(true));
    }

    BambuSession(Connection device, MqttPeer peer, java.util.function.Supplier<FTPSClient> transfers)
            throws IOException {
        this.device = device;
        this.peer = peer;
        this.transfers = transfers;
        try {
            peer.open(bytes -> {
                try {
                    var message = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                    if (!message.has("print")) return;
                    synchronized (report) {
                        var delta = message.getAsJsonObject("print");
                        if (delta.get("ams") instanceof JsonObject ams && report.get("ams") instanceof JsonObject old) {
                            var merged = old.deepCopy();
                            ams.entrySet().forEach(e -> merged.add(e.getKey(), e.getValue()));
                            delta.add("ams", merged);
                        }
                        delta.entrySet().forEach(e -> report.add(e.getKey(), e.getValue()));
                        if (delta.has("result")
                                && "FAIL".equalsIgnoreCase(delta.get("result").getAsString())) {
                            commandFailure = "Printer rejected command; check LAN / Developer Mode and device display";
                        }
                        if (report.has("gcode_state")) lastReport = System.nanoTime();
                    }
                } catch (JsonParseException | IllegalStateException ignored) {
                    /* Ignore non-status packets. */
                }
            });
        } catch (IOException | RuntimeException failure) {
            try {
                peer.close();
            } catch (RuntimeException cleanupFailure) {
                if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @Override
    public DriverStatus status() throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (lastReport == 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException("Monitoring interrupted", failure);
            }
        }
        if (!peer.connected()) throw new IOException("Bambu device disconnected");
        synchronized (report) {
            if (lastReport == 0
                    || System.nanoTime() - lastReport > Duration.ofSeconds(30).toNanos()) {
                return DriverStatus.unknown("Waiting for current printer status");
            }
            String state = string("gcode_state");
            var mapped = switch (state) {
                case "IDLE" -> DriverStatus.State.IDLE;
                case "RUNNING", "PREPARE" -> DriverStatus.State.PRINTING;
                case "PAUSE" -> DriverStatus.State.PAUSED;
                case "FINISH" -> DriverStatus.State.COMPLETE;
                case "FAILED" -> DriverStatus.State.ERROR;
                default -> DriverStatus.State.UNKNOWN;
            };
            var percent = dev.voxelbrew.printer.internal.TransportValues.number(report, "mc_percent");
            var minutes = dev.voxelbrew.printer.internal.TransportValues.number(report, "mc_remaining_time");
            return new DriverStatus(
                    mapped,
                    string("gcode_file"),
                    percent.isPresent() ? OptionalDouble.of(percent.getAsDouble() / 100) : percent,
                    dev.voxelbrew.printer.internal.TransportValues.number(report, "nozzle_temper"),
                    dev.voxelbrew.printer.internal.TransportValues.number(report, "bed_temper"),
                    minutes.isPresent() ? OptionalDouble.of(minutes.getAsDouble() * 60) : minutes,
                    commandFailure.isEmpty() ? state : commandFailure);
        }
    }

    @Override
    public List<LightTarget> lights() {
        synchronized (report) {
            var lights = new LinkedHashMap<String, LightState>();
            for (var entry : TransportValues.array(report.get("lights_report"))) {
                var reportEntry = TransportValues.object(entry);
                String node = TransportValues.string(reportEntry.get("node"));
                if (Set.of("chamber_light", "work_light").contains(node)) {
                    var mode = switch (TransportValues.string(reportEntry.get("mode"))) {
                        case "on", "flashing" -> LightState.ON;
                        case "off" -> LightState.OFF;
                        default -> LightState.UNKNOWN;
                    };
                    lights.put(node, mode);
                }
            }
            return lights.entrySet().stream()
                    .map(light -> new LightTarget(light.getKey(), light.getValue()))
                    .toList();
        }
    }

    @Override
    public void execute(Command command) throws IOException {
        var status = status();
        var body = new JsonObject();
        if (command instanceof Light light) {
            if (lights().stream().noneMatch(target -> target.name().equals(light.target()))) {
                throw new JobRejectedException("Printer light is unavailable");
            }
            body.addProperty("command", "ledctrl");
            body.addProperty("led_node", light.target());
            body.addProperty("led_mode", light.on() ? "on" : "off");
            body.addProperty("led_on_time", 0);
            body.addProperty("led_off_time", 0);
            body.addProperty("loop_times", 0);
            body.addProperty("interval_time", 0);
            peer.control("system", body);
            return;
        }
        if (!DeviceControls.canMove(status)) {
            throw new JobRejectedException("Printer is not ready for manual motion");
        }
        String script = command instanceof Jog jog
                ? "M100 2 push_ref_mod e\nG91\n" + jog.moveLine() + "\nM100 2 pop_ref_mod e\nM400\n"
                : "G28\nM400\n";
        body.addProperty("command", "gcode_line");
        body.addProperty("param", script);
        body.addProperty("user_id", "0");
        peer.control("print", body);
    }

    private String string(String key) {
        return report.has(key) && !report.get(key).isJsonNull()
                ? report.get(key).getAsString()
                : "";
    }

    @Override
    public List<Source> filamentSources() throws IOException {
        if (status().state() == DriverStatus.State.UNKNOWN) {
            throw new IOException("Bambu did not report current filament sources");
        }
        synchronized (report) {
            var sources = new ArrayList<Source>();
            var ams = TransportValues.object(report.get("ams"));
            String occupied = TransportValues.string(ams.get("tray_exist_bits"));
            for (var unit : TransportValues.array(ams.get("ams"))) {
                var details = TransportValues.object(unit);
                int id = TransportValues.index(details.get("id"));
                boolean standard = id >= 0 && id < 4;
                boolean highTemperature = id >= 128 && id < 136;
                if (!standard && !highTemperature) continue;
                for (var item : TransportValues.array(details.get("tray"))) {
                    var tray = TransportValues.object(item);
                    int slot = TransportValues.index(tray.get("id"));
                    if (slot < 0 || slot >= (standard ? 4 : 1)) continue;
                    var source = source(Kind.AMS, id, slot, tray);
                    if (loaded(occupied, source)) sources.add(source);
                }
            }
            var external = TransportValues.object(report.get("vt_tray"));
            for (var item : TransportValues.array(report.get("vir_slot"))) {
                var tray = TransportValues.object(item);
                if (TransportValues.index(tray.get("id")) == 255) external = tray;
            }
            sources.add(source(Kind.EXTERNAL, 0, 0, external));
            return List.copyOf(sources);
        }
    }

    @Override
    public Upload upload(Path artifact, DoubleConsumer progress) throws IOException {
        if (!artifact.toString().endsWith(".gcode.3mf")) {
            throw new IOException("Bambu requires a compatible sliced .gcode.3mf package");
        }
        try (var zip = new ZipFile(artifact.toFile())) {
            if (zip.getEntry("Metadata/plate_1.gcode") == null) {
                throw new IOException("Package does not contain plate 1 G-code");
            }
        }
        var ftp = transfers.get();
        long size = Files.size(artifact);
        ftp.setCopyStreamListener(new org.apache.commons.net.io.CopyStreamAdapter() {
            @Override
            public void bytesTransferred(long total, int bytes, long streamSize) {
                progress.accept(size == 0 ? 0 : Math.min(1, (double) total / size));
            }
        });
        ftp.setConnectTimeout(10000);
        ftp.setDefaultTimeout(30000);
        ftp.setDataTimeout(Duration.ofMinutes(2));
        String name = "voxelbrew-" + UUID.randomUUID() + ".gcode.3mf";
        try {
            ftp.connect(device.address(), 990);
            if (!ftp.login("bblp", device.secret())) throw new IOException("Bambu FTPS authentication failed");
            ftp.execPBSZ(0);
            ftp.execPROT("P");
            ftp.enterLocalPassiveMode();
            ftp.setFileType(FTP.BINARY_FILE_TYPE);
            progress.accept(0);
            try (var input = Files.newInputStream(artifact)) {
                if (!ftp.storeFile(name, input)) throw new IOException("Bambu upload failed");
            }
            progress.accept(1);
            return new Upload(name, ArtifactChecks.sha256(artifact));
        } finally {
            if (ftp.isConnected()) ftp.disconnect();
        }
    }

    @Override
    public void start(Upload upload) throws IOException {
        start(upload, null);
    }

    @Override
    public void start(Upload upload, Source source) throws IOException {
        if (!status().canStart()) throw new IOException("Printer is not idle");
        commandFailure = "";
        var print = new JsonObject();
        print.addProperty("command", "project_file");
        print.addProperty("param", "Metadata/plate_1.gcode");
        print.addProperty("url", "ftp:///" + upload.filename());
        print.addProperty("subtask_name", upload.filename());
        boolean useAms = source != null && source.kind() == Kind.AMS;
        print.addProperty("use_ams", useAms);
        if (useAms) {
            var mapping = new JsonArray();
            mapping.add(source.unit() < 128 ? source.unit() * 4 + source.slot() : source.unit() + source.slot());
            print.add("ams_mapping", mapping);
            var tray = new JsonObject();
            tray.addProperty("ams_id", source.unit());
            tray.addProperty("slot_id", source.slot());
            var mapping2 = new JsonArray();
            mapping2.add(tray);
            print.add("ams_mapping2", mapping2);
        }
        print.addProperty("bed_leveling", true);
        print.addProperty("flow_cali", false);
        print.addProperty("vibration_cali", true);
        print.addProperty("layer_inspect", false);
        print.addProperty("timelapse", false);
        print.addProperty("profile_id", "0");
        print.addProperty("project_id", "0");
        print.addProperty("task_id", "0");
        print.addProperty("subtask_id", "0");
        peer.submit(print);
        if (!commandFailure.isEmpty()) throw new JobRejectedException(commandFailure);
    }

    @Override
    public void close() {
        peer.close();
    }
}
