package dev.voxelbrew.gui;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import java.io.IOException;
import java.net.URI;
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

    private record Edit(int start, int end, String prefix, String suffix) {
        String apply(String source, String entry) {
            return source.substring(0, start) + prefix + entry + suffix + source.substring(end);
        }
    }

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

    static String updateJson(String original, String serverKey, String entry, boolean allowComments)
            throws IOException {
        String source = original.isBlank() ? "{}\n" : original;
        try (var parser = (allowComments ? JSONC : JSON).createParser(source)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("Expected a JSON object");
            Edit edit = findEdit(parser, serverKey, true);
            if (parser.nextToken() != null) throw new IOException("Unexpected text after the JSON object");
            return edit.apply(source, entry);
        } catch (IOException ignored) {
            // Parser exceptions can contain snippets of the user's config, including secrets.
            throw new IOException("Cannot update this MCP client JSON configuration");
        }
    }

    private static Edit findEdit(JsonParser parser, String serverKey, boolean root) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Expected an MCP JSON object");
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        String key = root ? serverKey : SERVER;
        boolean hasFields = false;
        Edit child = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            hasFields = true;
            String field = parser.currentName();
            parser.nextToken();
            if (key.equals(field)) {
                child = root ? findEdit(parser, serverKey, false) : replaceJsonEntry(parser);
            } else {
                parser.skipChildren();
            }
        }
        if (parser.currentToken() != JsonToken.END_OBJECT) throw new IOException("Expected the end of the JSON object");
        if (child != null) return child;
        String comma = hasFields ? "," : "";
        return root
                ? new Edit(start + 1, start + 1, "\n  \"" + serverKey + "\":{\"" + SERVER + "\":", "}" + comma + "\n")
                : new Edit(start + 1, start + 1, "\n    \"" + SERVER + "\":", comma + "\n");
    }

    private static Edit replaceJsonEntry(JsonParser parser) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Expected an MCP JSON object");
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        boolean owned = false;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            parser.nextToken();
            if ("command".equals(field)) throw new IOException("Another server uses the VoxelBrew name");
            if ("url".equals(field) && parser.currentToken() == JsonToken.VALUE_STRING) {
                owned = isVoxelBrewEndpoint(parser.getText());
            }
            parser.skipChildren();
        }
        if (!owned || parser.currentToken() != JsonToken.END_OBJECT) {
            throw new IOException("Expected a VoxelBrew server entry");
        }
        return new Edit(start, Math.toIntExact(parser.currentLocation().getCharOffset()), "", "");
    }

    private static boolean isVoxelBrewEndpoint(String endpoint) {
        return ENDPOINT.matcher(endpoint).matches() && URI.create(endpoint).getPort() <= 65535;
    }

    private McpClientConfig() {}
}
