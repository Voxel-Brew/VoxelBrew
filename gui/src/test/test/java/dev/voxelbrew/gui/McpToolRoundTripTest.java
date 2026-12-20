package dev.voxelbrew.gui;

import static org.assertj.core.api.Assertions.*;

import com.google.gson.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpToolRoundTripTest {
    private static final Gson JSON = new Gson();
    private static final String VERSION = "2025-11-25";

    @TempDir
    Path workspace;

    private static final class Client implements AutoCloseable {
        final HttpClient http = HttpClient.newHttpClient();
        final URI endpoint;
        final String token;
        String session;
        int id;
        JsonObject state;

        Client(McpServerHost server) {
            endpoint = URI.create(server.endpoint());
            token = server.credential();
        }

        JsonObject request(String method, Map<String, ?> params) throws Exception {
            var message =
                    new LinkedHashMap<String, Object>(Map.of("jsonrpc", "2.0", "method", method, "params", params));
            boolean notification = method.startsWith("notifications/");
            if (!notification) message.put("id", ++id);
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(message)));
            if (session != null) request.header("Mcp-Session-Id", session).header("MCP-Protocol-Version", VERSION);
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode())
                    .as(method + ": " + response.body())
                    .isEqualTo(notification ? 202 : 200);
            if (notification) return new JsonObject();
            if (session == null) {
                session = response.headers().firstValue("Mcp-Session-Id").orElseThrow();
            }
            String payload = response.body()
                    .lines()
                    .filter(line -> line.startsWith("data:"))
                    .map(line -> line.substring(5).strip())
                    .findFirst()
                    .orElse(response.body());
            var envelope = JsonParser.parseString(payload).getAsJsonObject();
            assertThat(envelope.has("error")).as(method + ": " + envelope).isFalse();
            return envelope.getAsJsonObject("result");
        }

        JsonObject call(String name, Map<String, ?> args, boolean expectError) throws Exception {
            var arguments = new LinkedHashMap<String, Object>(args);
            if (!name.equals("document_inspect") && state != null) {
                for (String key : List.of("documentId", "revision", "generation")) {
                    arguments.putIfAbsent(key, state.get(key));
                }
            }
            var result = request("tools/call", Map.of("name", name, "arguments", arguments));
            boolean failed = result.has("isError") && result.get("isError").getAsBoolean();
            assertThat(failed).as(name + ": " + result).isEqualTo(expectError);
            if (!failed) state = result.getAsJsonObject("structuredContent");
            return result;
        }

        void awaitRebuild() throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (state.get("rebuilding").getAsBoolean() && System.nanoTime() < deadline) {
                Thread.sleep(25);
                call("document_inspect", Map.of(), false);
            }
            assertThat(state.get("rebuilding").getAsBoolean()).isFalse();
        }

        @Override
        public void close() {
            http.close();
        }
    }

    @Test
    void advertisesAndExercisesDocumentToolsOverTheRealLoopbackListener() throws Exception {
        try (var owner = java.util.concurrent.Executors.newSingleThreadExecutor();
                var document = new DocumentController(
                        owner::execute, doc -> new DocumentController.Build(List.of(), List.of(), true));
                var server = new McpServerHost(new McpAutomation(document, () -> false, owner::execute))) {
            server.start(new McpSettings(false, 0, 4, 30, 100));
            try (var client = new Client(server)) {
                var initialized = client.request(
                        "initialize",
                        Map.of(
                                "protocolVersion",
                                VERSION,
                                "capabilities",
                                Map.of(),
                                "clientInfo",
                                Map.of("name", "local-smoke-test", "version", "1")));
                assertThat(initialized.getAsJsonObject("serverInfo").get("name").getAsString())
                        .isEqualTo("voxelbrew");
                client.request("notifications/initialized", Map.of());
                var listed = client.request("tools/list", Map.of()).getAsJsonArray("tools");
                var names = new HashSet<String>();
                for (var item : listed) {
                    names.add(item.getAsJsonObject().get("name").getAsString());
                }
                assertThat(names)
                        .containsExactlyInAnyOrder(
                                "document_inspect",
                                "document_new",
                                "document_open",
                                "document_save",
                                "sketch_rectangle",
                                "sketch_circle",
                                "history_undo",
                                "history_redo",
                                "history_cursor",
                                "feature_edit",
                                "feature_expression",
                                "feature_remove",
                                "feature_add",
                                "feature_replace",
                                "configuration_activate");

                client.call("document_inspect", Map.of(), false);
                long oldRevision = client.state.get("revision").getAsLong();
                client.call(
                        "sketch_rectangle",
                        Map.of("id", "plate", "plane", "XY", "x", 0, "y", 0, "width", 60, "height", 40),
                        false);
                assertThat(client.call("history_undo", Map.of("revision", oldRevision), true)
                                .toString())
                        .contains("conflict");
                client.call(
                        "sketch_circle", Map.of("id", "disc", "plane", "XY", "x", 0, "y", 0, "diameter", 12), false);
                client.call("history_undo", Map.of(), false);
                client.call("history_redo", Map.of(), false);
                assertThat(client.call("history_cursor", Map.of("position", 1.5), true)
                                .toString())
                        .contains("Invalid integer position");
                assertThat(client.call("history_cursor", Map.of("position", 4_294_967_296L), true)
                                .toString())
                        .contains("Invalid integer position");
                client.call("history_cursor", Map.of("position", 1), false);
                client.call("history_cursor", Map.of("position", 2), false);
                var profile = Map.of("sketchId", "plate", "profileId", "plate.profile");
                client.call(
                        "feature_add",
                        Map.of(
                                "type",
                                "extrude",
                                "definition",
                                Map.of("id", "solid", "profile", profile, "distance", 5)),
                        false);
                client.call("feature_edit", Map.of("id", "solid", "field", "distance", "value", 6), false);
                client.call(
                        "feature_expression", Map.of("id", "solid", "field", "distance", "expression", "7 mm"), false);
                client.call(
                        "feature_replace",
                        Map.of(
                                "type",
                                "extrude",
                                "definition",
                                Map.of("id", "solid", "profile", profile, "distance", 8)),
                        false);
                client.awaitRebuild();
                assertThat(client.call("feature_remove", Map.of("from", 2.5, "to", 3), true)
                                .toString())
                        .contains("Invalid integer from");
                client.call("feature_remove", Map.of("from", 2, "to", 3), false);
                client.call("configuration_activate", Map.of("name", "missing-configuration"), true);
                client.call("configuration_activate", Map.of("name", "Default"), false);

                var file = workspace.resolve("mcp-round-trip.vxb");
                client.call("document_new", Map.of("discardUnsaved", false), true);
                client.call("document_save", Map.of("path", file.toString(), "overwrite", false), false);
                assertThat(file).isRegularFile();
                client.call("document_save", Map.of("path", file.toString(), "overwrite", false), true);
                client.call("document_new", Map.of("discardUnsaved", false), false);
                client.call("document_open", Map.of("path", file.toString(), "discardUnsaved", false), false);
                client.call("document_inspect", Map.of(), false);
                assertThat(client.state.toString()).contains("plate", "disc").doesNotContain(file.toString());
            }
        }
    }
}
