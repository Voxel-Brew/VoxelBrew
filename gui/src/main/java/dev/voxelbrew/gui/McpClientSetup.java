package dev.voxelbrew.gui;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;

/** Discovers user-level configuration files without starting clients or touching project files. */
final class McpClientSetup {
    private static final int MAX_CONFIG_BYTES = 8 * 1024 * 1024;

    private final Path home;
    private final String os;
    private final Map<String, String> environment;

    enum Client {
        CODEX("Codex", "mcp_servers"),
        CLAUDE_CODE("Claude Code", "mcpServers"),
        VS_CODE("VS Code", "servers"),
        CURSOR("Cursor", "mcpServers");

        private final String label;
        private final String serverKey;

        Client(String label, String serverKey) {
            this.label = label;
            this.serverKey = serverKey;
        }

        String label() {
            return label;
        }

        String snippet(String endpoint, String token) {
            McpClientConfig.validateConnection(endpoint, token);
            if (this == CODEX) return McpClientConfig.tomlEntry(endpoint, token);
            return "{\"" + serverKey + "\":{\"voxelbrew\":" + jsonEntry(endpoint, token) + "}}\n";
        }

        String update(String original, String endpoint, String token) throws IOException {
            return this == CODEX
                    ? McpClientConfig.updateToml(original, endpoint, token)
                    : McpClientConfig.updateJson(
                            original, serverKey, jsonEntry(endpoint, token), endpoint, token, this == VS_CODE);
        }

        private String jsonEntry(String endpoint, String token) {
            return "{" + (this == CURSOR ? "" : "\"type\":\"http\",") + "\"url\":\"" + endpoint
                    + "\",\"headers\":{\"Authorization\":\"Bearer " + token + "\"}}";
        }
    }

    static McpClientSetup forCurrentUser() {
        return new McpClientSetup(
                Path.of(System.getProperty("user.home")), System.getProperty("os.name"), System.getenv());
    }

    private static String readConfig(Path file) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_CONFIG_BYTES) {
            throw new IOException("Expected a regular MCP client configuration file");
        }
        if (!Files.isWritable(file) || hasNoPosixWritePermissions(file)) {
            throw new IOException("MCP client configuration is read-only");
        }
        return Files.readString(file);
    }

    private static boolean hasNoPosixWritePermissions(Path file) throws IOException {
        var view = Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) return false;
        var permissions = view.readAttributes().permissions();
        return Collections.disjoint(
                permissions,
                EnumSet.of(
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.GROUP_WRITE,
                        PosixFilePermission.OTHERS_WRITE));
    }

    private static void replaceConfig(Path directory, Path file, String original, String updated) throws IOException {
        Path temporary = Files.createTempFile(directory, ".voxelbrew-mcp-", ".tmp");
        try {
            // No credential bytes are written until access to the temporary file is restricted.
            McpTokenStore.restrict(temporary);
            Files.writeString(temporary, updated);
            if (!Objects.equals(readConfig(file), original)) {
                throw new IOException("MCP client configuration changed during setup");
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    McpClientSetup(Path home, String os, Map<String, String> environment) {
        this.home = home;
        this.os = os;
        this.environment = Map.copyOf(environment);
    }

    Optional<Path> configPath(Client client) {
        return switch (client) {
            case CODEX ->
                Optional.of(
                        configRoot("CODEX_HOME").orElse(home.resolve(".codex")).resolve("config.toml"));
            case CLAUDE_CODE ->
                Optional.of(configRoot("CLAUDE_CONFIG_DIR").orElse(home).resolve(".claude.json"));
            case VS_CODE -> vsCodeRoot().map(root -> root.resolve("Code/User/mcp.json"));
            case CURSOR -> Optional.of(home.resolve(".cursor/mcp.json"));
        };
    }

    Optional<Path> configure(Client client, String endpoint, String token) throws IOException {
        McpClientConfig.validateConnection(endpoint, token);
        var path = configPath(client);
        if (path.isEmpty()) return Optional.empty();
        Path file = path.orElseThrow();
        Path directory = file.toAbsolutePath().getParent();
        if (directory == null
                || !Files.isDirectory(directory)
                || (client == Client.CLAUDE_CODE
                        && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(configRoot("CLAUDE_CONFIG_DIR").orElse(home.resolve(".claude"))))) {
            return Optional.empty();
        }
        String original = readConfig(file);
        String updated = client.update(Objects.requireNonNullElse(original, ""), endpoint, token);
        // Rewrite even if already configured, to ensure the file holding a token is private.
        replaceConfig(directory, file, original, updated);
        return path;
    }

    private Optional<Path> vsCodeRoot() {
        if (os.startsWith("Windows")) return configRoot("APPDATA");
        if (os.startsWith("Mac")) return Optional.of(home.resolve("Library/Application Support"));
        if (os.equals("Linux")) return Optional.of(configRoot("XDG_CONFIG_HOME").orElse(home.resolve(".config")));
        return Optional.empty();
    }

    private Optional<Path> configRoot(String key) {
        String value = environment.get(key);
        if (value == null || value.isBlank()) return Optional.empty();
        Path path = Path.of(value);
        if (!path.isAbsolute()) throw new InvalidPathException(value, "Expected an absolute configuration path");
        return Optional.of(path.normalize());
    }
}
