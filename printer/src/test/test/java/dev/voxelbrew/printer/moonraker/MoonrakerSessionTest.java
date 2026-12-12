package dev.voxelbrew.printer.moonraker;

import static org.assertj.core.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.voxelbrew.api.printer.*;
import dev.voxelbrew.printer.device.DeviceControls.*;
import dev.voxelbrew.printer.internal.DeviceTransport;
import dev.voxelbrew.printer.internal.FilamentRouting.Kind;
import dev.voxelbrew.printer.internal.FilamentRouting.Source;
import dev.voxelbrew.printer.internal.JobRejectedException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoonrakerSessionTest {
    @TempDir
    Path directory;

    @Test
    void routesSnapmakerToolheadsAndHappyHareGatesUsingFirmwareCommands() throws Exception {
        var mode = new java.util.concurrent.atomic.AtomicReference<>("print_task_config");
        var commands = Collections.synchronizedList(new ArrayList<String>());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            String result = switch (path) {
                case "/printer/objects/list" -> "{\"objects\":[\"" + mode.get() + "\"]}";
                case "/printer/objects/query" ->
                    switch (query) {
                        case "print_task_config" -> """
                            {"status":{"print_task_config":{"filament_type":["PLA","NONE","PETG"],
                            "filament_color_rgba":["112233FF","FFFFFFFF","EE7711FF"],
                            "filament_exist":[true,false,true]}}}
                            """;
                        case "mmu" -> """
                            {"status":{"mmu":{"enabled":true,"gate_status":[0,1],"gate_material":["","PLA"],
                            "gate_color":["","ff0000"],"ttg_map":[1,1]}}}
                            """;
                        default -> "{\"status\":{\"print_stats\":{\"state\":\"standby\"}}}";
                    };
                case "/printer/gcode/script" -> {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    commands.add(com.google.gson.JsonParser.parseString(body)
                            .getAsJsonObject()
                            .get("script")
                            .getAsString());
                    yield "\"ok\"";
                }
                case "/printer/print/start" -> {
                    commands.add(query);
                    yield "\"ok\"";
                }
                default -> throw new AssertionError(path);
            };
            byte[] data = ("{\"result\":" + result + "}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            try (var output = exchange.getResponseBody()) {
                output.write(data);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", ""))) {
            var toolhead = new Source(Kind.TOOLHEAD, 0, 2, "PETG", "#EE7711");
            assertThat(session.filamentSources())
                    .containsExactly(new Source(Kind.TOOLHEAD, 0, 0, "PLA", "#112233"), toolhead);
            var upload = new DeviceTransport.Upload("stored.gcode", "hash");
            session.start(upload, toolhead);
            mode.set("mmu");
            var gate = new Source(Kind.MMU, 0, 1, "PLA", "#ff0000");
            assertThat(session.filamentSources()).containsExactly(gate);
            session.start(upload, gate);
            assertThat(commands)
                    .containsExactly(
                            "SDCARD_PRINT_FILE_WITH_PARAMETERS FILENAME=\"stored.gcode\" MAP_TABLE=[[0,2]]",
                            "MMU_TTG_MAP TOOL=0 GATE=1",
                            "filename=stored.gcode");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void manualCommandsRequireFreshReadyStateAndDistinguishRejectionFromUncertainty() throws Exception {
        var state = new java.util.concurrent.atomic.AtomicReference<>("printing");
        var commands = Collections.synchronizedList(new ArrayList<String>());
        var responseCode = new java.util.concurrent.atomic.AtomicInteger(200);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/printer/objects/query", exchange -> {
            String result = """
                    {"result":{"status":{"webhooks":{"state":"ready"},"print_stats":{"state":"%s"},
                    "toolhead":{"homed_axes":"xy"}}}}
                    """.formatted(state.get());
            byte[] data = result.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.createContext("/printer/gcode/script", exchange -> {
            try (exchange) {
                var body = com.google.gson.JsonParser.parseString(
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                commands.add(body.getAsJsonObject().get("script").getAsString());
                byte[] data = "{\"result\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(responseCode.get(), data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", ""))) {
            var jogX = new Jog(Axis.X, Step.TENTH, true);
            assertThatThrownBy(() -> session.execute(jogX)).isInstanceOf(JobRejectedException.class);
            state.set("standby");
            assertThatThrownBy(() -> session.execute(new Jog(Axis.Z, Step.ONE, true)))
                    .isInstanceOf(JobRejectedException.class);
            assertThat(commands).isEmpty();
            session.execute(jogX);
            assertThat(commands.getFirst()).contains("G91\nG1 X0.1 F1200\nRESTORE_GCODE_STATE");
            responseCode.set(400);
            assertThatThrownBy(() -> session.execute(new Home())).isInstanceOf(JobRejectedException.class);
            responseCode.set(503);
            assertThatThrownBy(() -> session.execute(new Home())).isInstanceOf(UnconfirmedCommandException.class);
            assertThat(commands).hasSize(3);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsTheActiveToolTemperatureInsteadOfTheParkedNozzle() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/printer/objects/query", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String status = switch (query) {
                case "print_stats&virtual_sdcard&toolhead&extruder&heater_bed" -> """
                    {"print_stats":{"state":"printing"},"toolhead":{"extruder":"extruder2"},
                    "extruder":{"temperature":24},"heater_bed":{"temperature":60}}
                    """;
                case "extruder2" -> """
                    {"extruder2":{"temperature":210}}
                    """;
                default -> "{}";
            };
            byte[] data = ("{\"result\":{\"status\":" + status + "}}").getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", ""))) {
            assertThat(session.status().nozzle().orElseThrow()).isEqualTo(210);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void definiteHttpRejectionAndMonitoringFailureAreCheckedWithoutRetry() throws Exception {
        var starts = new java.util.concurrent.atomic.AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            boolean start = path.endsWith("start");
            if (start) starts.incrementAndGet();
            String body = path.endsWith("query")
                    ? "{\"result\":{\"status\":{\"print_stats\":{\"state\":\"standby\"}}}}"
                    : "{}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(start ? 409 : 200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", ""))) {
            assertThatThrownBy(() -> session.start(
                            new dev.voxelbrew.printer.internal.DeviceTransport.Upload("fixture.gcode", "hash")))
                    .isInstanceOf(dev.voxelbrew.printer.internal.JobRejectedException.class);
            assertThat(starts.get()).isEqualTo(1);
            server.stop(0);
            assertThatThrownBy(session::status).isInstanceOf(java.io.IOException.class);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void uploadDoesNotStartUntilExplicitRequestAndBusyPrinterRejectsStart(boolean wrapped) throws Exception {
        var calls = Collections.synchronizedList(new ArrayList<String>());
        var state = new java.util.concurrent.atomic.AtomicReference<>("standby");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/websocket")) {
                exchange.sendResponseHeaders(400, -1);
                exchange.close();
                return;
            }
            calls.add(exchange.getRequestURI().toString());
            assertThat(exchange.getRequestHeaders().getFirst("X-Api-Key")).isEqualTo("key");
            String response;
            if (exchange.getRequestURI().getPath().endsWith("query")) {
                response = "{\"result\":{\"status\":{\"print_stats\":{\"state\":\"" + state.get()
                        + "\"},\"virtual_sdcard\":{\"progress\":0.25},\"extruder\":{\"temperature\":205}}}}";
            } else if (exchange.getRequestURI().getPath().endsWith("upload")) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                assertThat(body.contains("G1 X10")).isTrue();
                assertThat(body.contains("name=\"print\"")).isFalse();
                String upload = "{\"item\":{\"path\":\"jobs/stored.gcode\"},\"print_started\":false}";
                response = wrapped ? "{\"result\":" + upload + "}" : upload;
            } else {
                response = "{\"result\":\"ok\"}";
            }
            byte[] data = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(
                    exchange.getRequestURI().getPath().endsWith("upload") ? 201 : 200, data.length);
            try (var output = exchange.getResponseBody()) {
                output.write(data);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", "key"))) {
            Path file = directory.resolve("job.gcode");
            Files.writeString(file, "G1 X10\n");
            var receipt = session.upload(file, fraction -> {});
            assertThat(calls).isEqualTo(List.of("/server/files/upload"));
            assertThat(receipt.filename()).isEqualTo("jobs/stored.gcode");
            session.start(receipt);
            assertThat(calls).contains("/printer/print/start?filename=jobs%2Fstored.gcode");
            state.set("printing");
            assertThatThrownBy(() -> session.start(receipt)).isInstanceOf(java.io.IOException.class);
            var status = session.status();
            assertThat(status.progress().orElseThrow()).isEqualTo(0.25);
            assertThat(status.nozzle().orElseThrow()).isEqualTo(205);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"result\":null}",
                "{\"item\":[]}",
                "{\"item\":{\"path\":42}}",
                "{\"result\":{\"item\":{\"path\":\" \"}}}"
            })
    void uploadRejectsResponsesWithoutAUsablePath(String response) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/server/files/upload", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] data = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(201, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try (var session = new MoonrakerSession(
                new Connection("http://127.0.0.1:" + server.getAddress().getPort(), "", ""))) {
            Path file = directory.resolve("job.gcode");
            Files.writeString(file, "G1 X10\n");
            assertThatThrownBy(() -> session.upload(file, fraction -> {}))
                    .isInstanceOf(IOException.class)
                    .hasMessage("Moonraker did not return an upload path");
        } finally {
            server.stop(0);
        }
    }
}
