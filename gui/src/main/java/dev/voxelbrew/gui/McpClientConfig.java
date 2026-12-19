package dev.voxelbrew.gui;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.tomlj.Toml;

/** Edits only the VoxelBrew entry, leaving other config text (including JSONC comments) untouched. */
final class McpClientConfig {
    private static final String SERVER = "voxelbrew";
    private static final String LOOPBACK_ENDPOINT = "http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/mcp";
    private static final Pattern ENDPOINT = Pattern.compile(LOOPBACK_ENDPOINT);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern MANAGED_TOML = Pattern.compile("(?m)^\\[mcp_servers\\.voxelbrew]\\Rurl = \""
            + LOOPBACK_ENDPOINT + "\"\\Rhttp_headers = \\{ Authorization = \"Bearer [A-Za-z0-9_-]{43}\" }$");
    private static final JsonFactory JSON = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final JsonFactory JSONC = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_TRAILING_COMMA)
            .build();

    private record Edit(int start, int end, String replacement) {
        String apply(String source) {
            return source.substring(0, start) + replacement + source.substring(end);
        }
    }

    private record JsonUpdate(String entry, String endpoint, String token) {}

    static void validateConnection(String endpoint, String token) {
        if (!isVoxelBrewEndpoint(endpoint) || !TOKEN.matcher(token).matches()) {
            throw new IllegalArgumentException("Expected a running VoxelBrew MCP server");
        }
    }

    static String tomlEntry(String endpoint, String token) {
        return "[mcp_servers.voxelbrew]\nurl = \"" + endpoint + "\"\nhttp_headers = { Authorization = \"Bearer " + token
                + "\" }\n";
    }

    static String updateToml(String original, String endpoint, String token) throws IOException {
        var entryPath = List.of("mcp_servers", SERVER);
        var parsed = Toml.parse(original);
        if (parsed.hasErrors()) throw new IOException("Invalid Codex MCP configuration");
        String newline = original.contains("\r\n") ? "\r\n" : "\n";
        String entry = tomlEntry(endpoint, token).replace("\n", newline);
        String updated;
        if (parsed.contains(entryPath)) {
            var urlPosition = parsed.inputPositionOf(List.of("mcp_servers", SERVER, "url"));
            var managed = MANAGED_TOML.matcher(original);
            while (managed.find()) {
                // Ignore identical text if it happens to be inside a multiline TOML string.
                if (urlPosition != null
                        && urlPosition.line()
                                == original.substring(0, managed.start())
                                                .lines()
                                                .count()
                                        + 2) {
                    return original.substring(0, managed.start())
                            + entry.substring(0, entry.length() - newline.length())
                            + original.substring(managed.end());
                }
            }
            throw new IOException("The existing Codex VoxelBrew entry cannot be updated automatically");
        }
        updated = original + (original.isEmpty() ? "" : newline) + entry;
        if (Toml.parse(updated).hasErrors()) throw new IOException("Cannot add a server to this Codex configuration");
        return updated;
    }

    static String updateJson(
            String original, String serverKey, String entry, String endpoint, String token, boolean allowComments)
            throws IOException {
        String source = original.isBlank() ? "{}\n" : original;
        try (var parser = (allowComments ? JSONC : JSON).createParser(source)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("Expected a JSON object");
            var edits = new ArrayList<>(findEdits(parser, serverKey, true, new JsonUpdate(entry, endpoint, token)));
            if (parser.nextToken() != null) throw new IOException("Unexpected text after the JSON object");
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            for (var edit : edits) source = edit.apply(source);
            return source;
        } catch (IOException ignored) {
            // Parser exceptions can contain snippets of the user's config, including secrets.
            throw new IOException("Cannot update this MCP client JSON configuration");
        }
    }

    private static List<Edit> findEdits(JsonParser parser, String serverKey, boolean root, JsonUpdate update)
            throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Expected an MCP JSON object");
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        String key = root ? serverKey : SERVER;
        boolean hasFields = false;
        List<Edit> child = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            hasFields = true;
            String field = parser.currentName();
            parser.nextToken();
            if (key.equals(field)) {
                child = root ? findEdits(parser, serverKey, false, update) : refreshJsonEntry(parser, update);
            } else {
                parser.skipChildren();
            }
        }
        if (parser.currentToken() != JsonToken.END_OBJECT) throw new IOException("Expected the end of the JSON object");
        if (child != null) return child;
        String comma = hasFields ? "," : "";
        String entry = root
                ? "\n  \"" + serverKey + "\":{\"" + SERVER + "\":" + update.entry() + "}" + comma + "\n"
                : "\n    \"" + SERVER + "\":" + update.entry() + comma + "\n";
        return List.of(new Edit(start + 1, start + 1, entry));
    }

    private static List<Edit> refreshJsonEntry(JsonParser parser, JsonUpdate update) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Expected an MCP JSON object");
        Edit url = null;
        Edit authorization = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            parser.nextToken();
            switch (field) {
                case "command" -> throw new IOException("Another server uses the VoxelBrew name");
                case "url" -> {
                    url = editString(parser, update.endpoint());
                    if (!isVoxelBrewEndpoint(parser.getText())) throw new IOException("Expected a VoxelBrew endpoint");
                }
                case "headers" -> authorization = refreshAuthorization(parser, update.token());
                default -> parser.skipChildren();
            }
        }
        if (url == null || authorization == null || parser.currentToken() != JsonToken.END_OBJECT) {
            throw new IOException("Expected a VoxelBrew server entry");
        }
        return List.of(url, authorization);
    }

    private static Edit refreshAuthorization(JsonParser parser, String token) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Expected an MCP headers object");
        Edit authorization = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String header = parser.currentName();
            parser.nextToken();
            if ("Authorization".equalsIgnoreCase(header)) {
                if (authorization != null) throw new IOException("Ambiguous Authorization header");
                authorization = editString(parser, "Bearer " + token);
                String previous = parser.getText();
                if (!previous.startsWith("Bearer ")
                        || !TOKEN.matcher(previous.substring(7)).matches()) {
                    throw new IOException("Expected a VoxelBrew Authorization header");
                }
            } else {
                parser.skipChildren();
            }
        }
        if (authorization == null || parser.currentToken() != JsonToken.END_OBJECT) {
            throw new IOException("Expected an MCP Authorization header");
        }
        return authorization;
    }

    private static Edit editString(JsonParser parser, String value) throws IOException {
        if (parser.currentToken() != JsonToken.VALUE_STRING) throw new IOException("Expected a JSON string");
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        parser.finishToken();
        return new Edit(start, Math.toIntExact(parser.currentLocation().getCharOffset()), "\"" + value + "\"");
    }

    private static boolean isVoxelBrewEndpoint(String endpoint) {
        return ENDPOINT.matcher(endpoint).matches() && URI.create(endpoint).getPort() <= 65535;
    }

    private McpClientConfig() {}
}
