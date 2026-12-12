package dev.voxelbrew.printer.moonraker;

import com.google.gson.*;
import dev.voxelbrew.api.printer.driver.*;
import dev.voxelbrew.printer.device.DeviceControls.*;
import dev.voxelbrew.printer.internal.*;
import dev.voxelbrew.printer.internal.FilamentRouting.Kind;
import dev.voxelbrew.printer.internal.FilamentRouting.Source;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.DoubleConsumer;

final class MoonrakerSession implements DeviceTransport {
    private final Connection device;
    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;

    static OptionalDouble number(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return OptionalDouble.empty();
        double value = object.get(key).getAsDouble();
        return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
    }

    private static List<Source> toolheads(JsonObject config) {
        var materials = TransportValues.array(config.get("filament_type"));
        var colors = TransportValues.array(config.get("filament_color_rgba"));
        var loaded = TransportValues.array(config.get("filament_exist"));
        var sources = new ArrayList<Source>();
        for (int slot = 0; slot < Math.min(4, Math.max(materials.size(), loaded.size())); slot++) {
            if ("false".equals(TransportValues.at(loaded, slot))) continue;
            String material = TransportValues.at(materials, slot);
            boolean identified = !material.isBlank() && !"NONE".equalsIgnoreCase(material);
            sources.add(new Source(
                    Kind.TOOLHEAD,
                    0,
                    slot,
                    identified ? material : "",
                    identified ? TransportValues.color(TransportValues.at(colors, slot)) : ""));
        }
        return List.copyOf(sources);
    }

    private static List<Source> gates(JsonObject mmu) {
        var states = TransportValues.array(mmu.get("gate_status"));
        var materials = TransportValues.array(mmu.get("gate_material"));
        var colors = TransportValues.array(mmu.get("gate_color"));
        var sources = new ArrayList<Source>();
        for (int gate = 0; gate < states.size(); gate++) {
            if ("0".equals(TransportValues.at(states, gate))) continue;
            sources.add(new Source(
                    Kind.MMU,
                    0,
                    gate,
                    TransportValues.at(materials, gate),
                    TransportValues.color(TransportValues.at(colors, gate))));
        }
        return List.copyOf(sources);
    }

    private static HttpRequest.BodyPublisher progress(HttpRequest.BodyPublisher source, DoubleConsumer progress) {
        return new HttpRequest.BodyPublisher() {
            @Override
            public long contentLength() {
                return source.contentLength();
            }

            @Override
            public void subscribe(java.util.concurrent.Flow.Subscriber<? super java.nio.ByteBuffer> subscriber) {
                source.subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
                    private long sent;

                    @Override
                    public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
                        subscriber.onSubscribe(subscription);
                    }

                    @Override
                    public void onNext(java.nio.ByteBuffer buffer) {
                        sent += buffer.remaining();
                        subscriber.onNext(buffer);
                        if (contentLength() > 0) progress.accept(Math.min(1, (double) sent / contentLength()));
                    }

                    @Override
                    public void onError(Throwable error) {
                        subscriber.onError(error);
                    }

                    @Override
                    public void onComplete() {
                        subscriber.onComplete();
                    }
                });
            }
        };
    }

    private static LightState lightState(JsonElement data) {
        boolean reported = false;
        for (var pixel : TransportValues.array(data)) {
            for (var channel : TransportValues.array(pixel)) {
                if (channel instanceof JsonPrimitive value && value.isNumber()) {
                    if (value.getAsDouble() > 0) return LightState.ON;
                    reported = true;
                }
            }
        }
        return reported ? LightState.OFF : LightState.UNKNOWN;
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    MoonrakerSession(Connection device) {
        this.device = device;
        base = device.address().replaceAll("/+$", "");
    }

    private JsonObject request(String endpoint, HttpRequest.BodyPublisher body) throws IOException {
        var builder = HttpRequest.newBuilder(URI.create(base + endpoint)).timeout(Duration.ofSeconds(60));
        if (!device.secret().isEmpty()) builder.header("X-Api-Key", device.secret());
        if (body == null) builder.GET();
        else {
            builder.POST(body);
        }
        return send(builder.build());
    }

    private JsonObject postJson(String endpoint, JsonObject body) throws IOException {
        var builder = HttpRequest.newBuilder(URI.create(base + endpoint))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (!device.secret().isEmpty()) builder.header("X-Api-Key", device.secret());
        return send(builder.build());
    }

    private JsonObject send(HttpRequest request) throws IOException {
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 == 4) {
                throw new JobRejectedException("Moonraker rejected the request (HTTP " + response.statusCode() + ")");
            }
            if (response.statusCode() / 100 != 2) throw new IOException("Moonraker HTTP " + response.statusCode());
            var json = JsonParser.parseString(response.body()).getAsJsonObject();
            if (json.has("error")) throw new JobRejectedException("Moonraker rejected the request");
            return json;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Device request interrupted", e);
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("Invalid Moonraker response", e);
        }
    }

    @Override
    public DriverStatus status() throws IOException {

        JsonObject root = request(
                        "/printer/objects/query?print_stats&virtual_sdcard&toolhead&extruder&heater_bed", null)
                .getAsJsonObject("result")
                .getAsJsonObject("status");
        if (root == null || !root.has("print_stats")) throw new IOException("Moonraker did not report printer state");
        var print = root.getAsJsonObject("print_stats");
        String state = print.has("state") ? print.get("state").getAsString() : "unknown";
        var mapped = switch (state) {
            case "standby" -> DriverStatus.State.IDLE;
            case "printing" -> DriverStatus.State.PRINTING;
            case "paused" -> DriverStatus.State.PAUSED;
            case "complete", "cancelled" -> DriverStatus.State.COMPLETE;
            case "error" -> DriverStatus.State.ERROR;
            default -> DriverStatus.State.UNKNOWN;
        };
        return new DriverStatus(
                mapped,
                print.has("filename") ? print.get("filename").getAsString() : "",
                number(root.getAsJsonObject("virtual_sdcard"), "progress"),
                nozzleTemperature(root),
                number(root.getAsJsonObject("heater_bed"), "temperature"),
                OptionalDouble.empty(),
                state);
    }

    private OptionalDouble nozzleTemperature(JsonObject status) throws IOException {
        var toolhead = TransportValues.object(status.get("toolhead"));
        String extruder = TransportValues.string(toolhead.get("extruder"));
        if (extruder.matches("extruder[0-9]+")) {
            return number(queryObject(extruder), "temperature");
        }
        return number(status.getAsJsonObject("extruder"), "temperature");
    }

    @Override
    public List<Source> filamentSources() throws IOException {
        var result =
                TransportValues.object(request("/printer/objects/list", null).get("result"));
        var objects = TransportValues.array(result.get("objects"));
        if (objects.contains(new JsonPrimitive("print_task_config"))) {
            return toolheads(queryObject("print_task_config"));
        }
        if (objects.contains(new JsonPrimitive("mmu"))) {
            var mmu = queryObject("mmu");
            if (!"false".equals(TransportValues.string(mmu.get("enabled")))) return gates(mmu);
        }
        return List.of(activeSpool());
    }

    @Override
    public List<LightTarget> lights() throws IOException {
        var objects = lightObjects();
        if (objects.isEmpty()) return List.of();
        String query = objects.values().stream()
                .map(name -> URLEncoder.encode(name, StandardCharsets.UTF_8) + "=color_data")
                .collect(java.util.stream.Collectors.joining("&"));
        JsonObject status;
        try {
            var result = TransportValues.object(
                    request("/printer/objects/query?" + query, null).get("result"));
            status = TransportValues.object(result.get("status"));
        } catch (JobRejectedException ignored) {
            status = new JsonObject();
        }
        var lights = new ArrayList<LightTarget>();
        for (var entry : objects.entrySet()) {
            var color = TransportValues.object(status.get(entry.getValue())).get("color_data");
            lights.add(new LightTarget(entry.getKey(), lightState(color)));
        }
        return List.copyOf(lights);
    }

    private Map<String, String> lightObjects() throws IOException {
        var result =
                TransportValues.object(request("/printer/objects/list", null).get("result"));
        var lights = new TreeMap<String, String>();
        for (var item : TransportValues.array(result.get("objects"))) {
            String name = TransportValues.string(item);
            if (name.matches("(led|neopixel|dotstar|pca9533|pca9632) [A-Za-z0-9_-]+")) {
                lights.putIfAbsent(name.substring(name.indexOf(' ') + 1), name);
            }
        }
        return lights;
    }

    @Override
    public List<Camera> cameras() throws IOException {
        JsonObject result;
        try {
            result =
                    TransportValues.object(request("/server/webcams/list", null).get("result"));
        } catch (JobRejectedException ignored) {
            // Older Moonraker versions may not provide the webcam API.
            return List.of();
        }
        var cameras = new ArrayList<Camera>();
        for (var item : TransportValues.array(result.get("webcams"))) {
            var camera = TransportValues.object(item);
            if ("false".equals(TransportValues.string(camera.get("enabled")))) continue;
            String name = TransportValues.string(camera.get("name"));
            String stream = TransportValues.string(camera.get("stream_url"));
            if (name.isBlank() || stream.isBlank()) continue;
            camera(name, stream, camera).ifPresent(cameras::add);
        }
        return List.copyOf(cameras);
    }

    private Optional<Camera> camera(String name, String stream, JsonObject settings) {
        try {
            URI origin = URI.create(base + "/");
            URI uri = origin.resolve(stream);
            if (uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return Optional.empty();
            }
            boolean sameOrigin = origin.getScheme().equalsIgnoreCase(uri.getScheme())
                    && origin.getHost().equalsIgnoreCase(uri.getHost())
                    && effectivePort(origin) == effectivePort(uri);
            if (sameOrigin && uri.getPath().endsWith(SnapmakerU1Camera.SNAPSHOT_PATH)) return Optional.empty();
            String key = sameOrigin ? device.secret() : "";
            int rotation = TransportValues.index(settings.get("rotation"));
            return Optional.of(new Camera(
                    name,
                    "true".equals(TransportValues.string(settings.get("flip_horizontal"))),
                    "true".equals(TransportValues.string(settings.get("flip_vertical"))),
                    rotation == 90 || rotation == 180 || rotation == 270 ? rotation : 0,
                    () -> MjpegCamera.open(uri, key)));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public void execute(Command command) throws IOException {
        String script;
        if (command instanceof Light light) {
            if (!lightObjects().containsKey(light.target())) {
                throw new JobRejectedException("Printer light is unavailable");
            }
            String value = light.on() ? "1" : "0";
            script = "SET_LED LED=" + light.target() + " RED=" + value + " GREEN=" + value + " BLUE=" + value
                    + " WHITE=" + value;
        } else {
            var result = TransportValues.object(request("/printer/objects/query?webhooks&print_stats&toolhead", null)
                    .get("result"));
            var status = TransportValues.object(result.get("status"));
            var state = TransportValues.object(status.get("webhooks"));
            var print = TransportValues.object(status.get("print_stats"));
            if (!"ready".equals(TransportValues.string(state.get("state")))
                    || !Set.of("standby", "complete", "cancelled")
                            .contains(TransportValues.string(print.get("state")))) {
                throw new JobRejectedException("Printer is not ready for manual motion");
            }
            if (command instanceof Jog jog) {
                var toolhead = TransportValues.object(status.get("toolhead"));
                String homed = TransportValues.string(toolhead.get("homed_axes"));
                if (!homed.contains(jog.axis().name().toLowerCase(Locale.ROOT))) {
                    throw new JobRejectedException("Home the printer before moving this axis");
                }
                script = "SAVE_GCODE_STATE NAME=VOXELBREW_JOG\nG91\n" + jog.moveLine()
                        + "\nRESTORE_GCODE_STATE NAME=VOXELBREW_JOG\nM400";
            } else {
                script = "G28\nM400";
            }
        }
        try {
            runScript(script);
        } catch (JobRejectedException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new UnconfirmedCommandException();
        }
    }

    private JsonObject queryObject(String name) throws IOException {
        var result = TransportValues.object(
                request("/printer/objects/query?" + name, null).get("result"));
        var status = TransportValues.object(result.get("status"));
        return TransportValues.object(status.get(name));
    }

    private Source activeSpool() {
        try {
            var result = TransportValues.object(
                    request("/server/spoolman/spool_id", null).get("result"));
            int spoolId = TransportValues.index(result.get("spool_id"));
            if (spoolId > 0) {
                var body = new JsonObject();
                body.addProperty("request_method", "GET");
                body.addProperty("path", "/v1/spool/" + spoolId);
                var spool = TransportValues.object(
                        postJson("/server/spoolman/proxy", body).get("result"));
                var filament = TransportValues.object(spool.get("filament"));
                return new Source(
                        Kind.EXTRUDER,
                        spoolId,
                        0,
                        TransportValues.string(filament.get("material")),
                        TransportValues.color(TransportValues.string(filament.get("color_hex"))));
            }
        } catch (IOException ignored) {
            // Spoolman is optional and may be unavailable even while Klipper is ready.
        }
        return new Source(Kind.EXTRUDER, 0, 0, "", "");
    }

    @Override
    public Upload upload(Path artifact, DoubleConsumer progress) throws IOException {
        if (!artifact.toString().endsWith(".gcode")) throw new IOException("Moonraker requires text G-code");
        String name = "voxelbrew-" + UUID.randomUUID() + ".gcode";
        String boundary = "VoxelBrew" + UUID.randomUUID();
        String prefix = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"root\"\r\n\r\ngcodes\r\n--"
                + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        var body = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString(prefix),
                progress(HttpRequest.BodyPublishers.ofFile(artifact), progress),
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var builder = HttpRequest.newBuilder(URI.create(base + "/server/files/upload"))
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(body);
        if (!device.secret().isEmpty()) builder.header("X-Api-Key", device.secret());
        progress.accept(0);
        var response = send(builder.build());
        // The upload endpoint returns a bare object. Also accept result-wrapped responses.
        var result = response.has("result") ? TransportValues.object(response.get("result")) : response;
        var path = TransportValues.object(result.get("item")).get("path");
        if (!(path instanceof JsonPrimitive filename)
                || !filename.isString()
                || filename.getAsString().isBlank()) {
            throw new IOException("Moonraker did not return an upload path");
        }
        progress.accept(1);
        return new Upload(filename.getAsString(), ArtifactChecks.sha256(artifact));
    }

    @Override
    public void start(Upload upload) throws IOException {
        start(upload, null);
    }

    @Override
    public void start(Upload upload, Source source) throws IOException {
        if (!status().canStart()) throw new IOException("Printer is not idle");
        if (source != null && (source.kind() == Kind.TOOLHEAD || source.kind() == Kind.MMU)) {
            startRouted(upload, source);
            return;
        }
        startFile(upload);
    }

    private void startFile(Upload upload) throws IOException {
        request(
                "/printer/print/start?filename=" + URLEncoder.encode(upload.filename(), StandardCharsets.UTF_8),
                HttpRequest.BodyPublishers.noBody());
    }

    private void startRouted(Upload upload, Source source) throws IOException {
        if (source.kind() == Kind.TOOLHEAD) {
            if (!upload.filename().matches("[A-Za-z0-9._/-]+")) {
                throw new JobRejectedException("Moonraker returned an invalid upload filename");
            }
            runScript("SDCARD_PRINT_FILE_WITH_PARAMETERS FILENAME=\"" + upload.filename() + "\" MAP_TABLE=[[0,"
                    + source.slot() + "]]");
        } else {
            runScript("MMU_TTG_MAP TOOL=0 GATE=" + source.slot());
            var mmu = queryObject("mmu");
            if (!Integer.toString(source.slot())
                    .equals(TransportValues.at(TransportValues.array(mmu.get("ttg_map")), 0))) {
                throw new JobRejectedException("Happy Hare did not apply the requested filament gate");
            }
            startFile(upload);
        }
    }

    private void runScript(String script) throws IOException {
        var body = new JsonObject();
        body.addProperty("script", script);
        postJson("/printer/gcode/script", body);
    }

    @Override
    public void close() {
        client.shutdownNow();
    }
}
