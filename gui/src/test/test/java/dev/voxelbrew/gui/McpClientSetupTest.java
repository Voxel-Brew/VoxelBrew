package dev.voxelbrew.gui;

import static dev.voxelbrew.gui.McpClientSetup.Client.*;
import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class McpClientSetupTest {
    private static final String URL = "http://127.0.0.1:12345/mcp";
    private static final String TOKEN = "a".repeat(43);
    private static final String ROTATED = "b".repeat(43);

    @TempDir
    Path home;

    @ParameterizedTest
    @EnumSource(McpClientSetup.Client.class)
    void installsAndRefreshesTheSameEntry(McpClientSetup.Client client) throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(client).orElseThrow();
        Files.createDirectories(file.getParent());
        Files.writeString(file, client == CODEX ? "model = 'keep-me'\n" : "{\"unrelated\":\"keep-me\"}\n");

        assertThat(setup.configure(client, URL, TOKEN)).contains(file);
        assertThat(Files.readString(file)).contains(URL, "Bearer " + TOKEN, "keep-me");

        String newUrl = "http://127.0.0.1:54321/mcp";
        setup.configure(client, newUrl, ROTATED);
        String updated = Files.readString(file);
        assertThat(updated).contains(newUrl, "Bearer " + ROTATED, "keep-me").doesNotContain(URL, TOKEN);
        setup.configure(client, newUrl, ROTATED);
        assertThat(Files.readString(file)).isEqualTo(updated);
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void preservesVsCodeCommentsTrailingCommasAndOtherServers() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(VS_CODE).orElseThrow();
        Files.createDirectories(file.getParent());
        String original = """
                { // user annotation
                  "inputs": [{"id":"other"},],
                  "servers": {"other": {"type":"stdio", "command":"keep-me"}, /* trailing */},
                }
                """;
        Files.writeString(file, original);
        setup.configure(VS_CODE, URL, TOKEN);
        assertThat(Files.readString(file))
                .contains(
                        "// user annotation",
                        "\"inputs\": [{\"id\":\"other\"},]",
                        "\"command\":\"keep-me\"",
                        "/* trailing */")
                .contains("\"voxelbrew\"", "\"type\":\"http\"");
        setup.configure(VS_CODE, URL, ROTATED);
        assertThat(Files.readString(file))
                .contains("// user annotation", "keep-me", ROTATED)
                .doesNotContain(TOKEN);
    }

    @ParameterizedTest
    @EnumSource(McpClientSetup.Client.class)
    void refusesInvalidConfigsWithoutChangingThem(McpClientSetup.Client client) throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(client).orElseThrow();
        Files.createDirectories(file.getParent());
        String original = "[ not a config";
        Files.writeString(file, original);
        assertThatThrownBy(() -> setup.configure(client, URL, TOKEN))
                .isInstanceOf(IOException.class)
                .hasMessageNotContaining(TOKEN);
        assertThat(Files.readString(file)).isEqualTo(original);
    }

    @Test
    void respectsCustomConfigRootsAndPlatformPaths() {
        assertThat(new McpClientSetup(
                                home,
                                "Linux",
                                Map.of(
                                        "CODEX_HOME",
                                        home.resolve("codex-custom").toString()))
                        .configPath(CODEX))
                .contains(home.resolve("codex-custom/config.toml"));
        assertThat(new McpClientSetup(
                                home,
                                "Linux",
                                Map.of(
                                        "CLAUDE_CONFIG_DIR",
                                        home.resolve("claude-custom").toString()))
                        .configPath(CLAUDE_CODE))
                .contains(home.resolve("claude-custom/.claude.json"));
        assertThat(new McpClientSetup(home, "Mac OS X", Map.of()).configPath(VS_CODE))
                .contains(home.resolve("Library/Application Support/Code/User/mcp.json"));
        assertThat(new McpClientSetup(
                                home,
                                "Windows 11",
                                Map.of("APPDATA", home.resolve("Roaming").toString()))
                        .configPath(VS_CODE))
                .contains(home.resolve("Roaming/Code/User/mcp.json"));
        assertThat(new McpClientSetup(
                                home,
                                "Linux",
                                Map.of("XDG_CONFIG_HOME", home.resolve("config").toString()))
                        .configPath(VS_CODE))
                .contains(home.resolve("config/Code/User/mcp.json"));
        assertThat(new McpClientSetup(home, "Windows 11", Map.of()).configPath(VS_CODE))
                .isEmpty();
    }

    @Test
    void missingInstallationUsesAnImportableSnippetWithoutWritingFiles() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        assertThat(setup.configure(CURSOR, URL, TOKEN)).isEmpty();
        assertThat(home.resolve(".cursor")).doesNotExist();
        assertThat(CURSOR.snippet(URL, TOKEN)).contains("\"mcpServers\"", "\"voxelbrew\"", URL, "Bearer " + TOKEN);
        assertThat(CLAUDE_CODE.snippet(URL, TOKEN)).contains("\"type\":\"http\"");
        assertThat(VS_CODE.snippet(URL, TOKEN)).contains("\"servers\"");
        assertThat(CODEX.snippet(URL, TOKEN)).contains("[mcp_servers.voxelbrew]", "http_headers");
    }

    @Test
    void leavesAnExistingNonVoxelBrewServerWithTheSameNameAlone() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(CLAUDE_CODE).orElseThrow();
        String original = "{\"mcpServers\":{\"voxelbrew\":{\"command\":\"other\"}}}";
        Files.writeString(file, original);
        assertThatThrownBy(() -> setup.configure(CLAUDE_CODE, URL, TOKEN)).isInstanceOf(IOException.class);
        assertThat(Files.readString(file)).isEqualTo(original);
    }

    @Test
    void preservesOtherTomlServerTables() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(CODEX).orElseThrow();
        Files.createDirectories(file.getParent());
        String original = "[mcp_servers.other]\ncommand = 'keep-me' # annotation\n";
        Files.writeString(file, original);
        setup.configure(CODEX, URL, TOKEN);
        setup.configure(CODEX, URL, ROTATED);
        assertThat(Files.readString(file))
                .startsWith(original)
                .contains(ROTATED)
                .doesNotContain(TOKEN);
    }

    @ParameterizedTest
    @EnumSource(McpClientSetup.Client.class)
    void createsConfigurationForAnInitializedClient(McpClientSetup.Client client) throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        Files.createDirectory(home.resolve(".claude"));
        var file = setup.configPath(client).orElseThrow();
        Files.createDirectories(file.getParent());

        assertThat(setup.configure(client, URL, TOKEN)).contains(file);
        assertThat(Files.readString(file)).contains(URL, "Bearer " + TOKEN);
        assertThat(setup.configure(client, URL, ROTATED)).contains(file);
        assertThat(Files.readString(file)).contains(URL, "Bearer " + ROTATED).doesNotContain(TOKEN);
    }

    @Test
    void refreshesOnlyTheUrlAndAuthorizationInACustomizedJsonEntry() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(VS_CODE).orElseThrow();
        Files.createDirectories(file.getParent());
        String original = """
                {"servers":{"voxelbrew":{
                  "type": "http", // keep this comment
                  "headers": {"X-Profile": "work", "authorization": "Bearer %s",},
                  "url": "%s",
                  "disabled": true,
                }}}
                """.formatted(TOKEN, URL);
        Files.writeString(file, original);

        String newUrl = "http://127.0.0.1:54321/mcp";
        assertThat(setup.configure(VS_CODE, newUrl, ROTATED)).contains(file);
        assertThat(Files.readString(file))
                .isEqualTo(original.replace(URL, newUrl).replace(TOKEN, ROTATED));
    }

    @Test
    void refusesToReplaceAReadOnlyPosixConfig() throws IOException {
        var setup = new McpClientSetup(home, "Linux", Map.of());
        var file = setup.configPath(CODEX).orElseThrow();
        Files.createDirectories(file.getParent());
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.getFileStore(file.getParent()).supportsFileAttributeView("posix"));
        String original = "model = 'keep-me'\n";
        Files.writeString(file, original);
        var readOnly = PosixFilePermissions.fromString("r--r--r--");
        Files.setPosixFilePermissions(file, readOnly);

        assertThatThrownBy(() -> setup.configure(CODEX, URL, TOKEN)).isInstanceOf(IOException.class);
        assertThat(Files.readString(file)).isEqualTo(original);
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(readOnly);
    }
}
