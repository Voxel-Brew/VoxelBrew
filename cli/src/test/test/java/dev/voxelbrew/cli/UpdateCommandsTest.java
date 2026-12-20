package dev.voxelbrew.cli;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.util.di.ApplicationModule;
import dev.voxelbrew.util.i18n.TranslationCatalogs;
import dev.voxelbrew.util.preferences.UserConfigServiceImpl;
import dev.voxelbrew.util.update.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateCommandsTest {
    @TempDir
    Path directory;

    @Test
    void updateAndCheckHelpDoNotAttemptNetworkAccess() {
        for (String[] args : new String[][] {
            {"settings", "update", "--help"}, {"settings", "update", "check", "--help"}, {"settings", "update", "-h"}
        }) {
            var output = new StringWriter();
            var command = VoxelBrew.commandLine().setOut(new PrintWriter(output));
            assertThat(command.execute(args)).isEqualTo(0);
            assertThat(output.toString().contains("--version=<version>")).isTrue();
            assertThat(output.toString().contains("--force")).isTrue();
            assertThat(output.toString()).contains("--patch", "--minor", "--major");
            assertThat(output.toString().contains("requires gh")).isFalse();
        }
    }

    @Test
    void releaseVersionIsAnArgumentRatherThanTheStandardVersionHelpFlag() {
        var root = VoxelBrew.commandLine();
        var parsed = root.parseArgs("settings", "update", "check", "--version", "1.2.3", "--force")
                .subcommand()
                .subcommand()
                .subcommand();
        assertThat(parsed.isVersionHelpRequested()).isFalse();
        assertThat(parsed.matchedOptionValue("--version", "")).isEqualTo("1.2.3");
        assertThat(parsed.matchedOptionValue("--force", false)).isEqualTo(Boolean.TRUE);
    }

    @Test
    void commandsShareTheSavedMaximumAndAllowOneTimeOverrides() throws Exception {
        var config = new UserConfigServiceImpl(directory, "config.properties");
        var current = ReleaseVersion.release("1.4.2");
        var patch = release("1.4.8");
        var minor = release("1.6.1");
        var major = release("2.0.3");
        var releases = new ArrayList<>(List.of(major, minor, patch, release("1.3.0"), release("1.4.2")));
        var downloads = new ArrayList<ReleaseVersion>();
        var image = new ApplicationImage(
                Files.createDirectory(directory.resolve("VoxelBrewCLI")),
                ApplicationImage.Component.CLI,
                "linux-x64",
                current,
                "engine.jar",
                "cli.jar");
        var source = new ReleaseSource() {
            @Override
            public Release fetch(ReleaseVersion requested, UpdateCancellation cancellation) {
                return releases.stream()
                        .filter(release -> release.version().equals(requested))
                        .findFirst()
                        .orElseThrow();
            }

            @Override
            public List<Release> list(UpdateCancellation cancellation) {
                return List.copyOf(releases);
            }

            @Override
            public void download(Release release, String asset, Path destination, UpdateCancellation cancellation)
                    throws IOException {
                downloads.add(release.version());
                throw new IOException("Fixture stops before installation");
            }
        };
        var app = new ApplicationModule(
                config,
                () -> new UpdateService(image.component(), current, image.platform(), source, Optional.of(image)),
                TranslationCatalogs.forLocale(Locale.ENGLISH, directory));

        assertThat(run(app, 0, "check")).contains("1.6.1");
        UpdateLevel.PATCH.save(config);
        assertThat(run(app, 0, "check")).contains("1.4.8");
        assertThat(run(app, 0, "check", "--minor")).contains("1.6.1");
        assertThat(run(app, 0, "check", "--major")).contains("2.0.3");
        assertThat(run(app, 0, "check", "--version", "1.3.0")).contains("1.3.0");
        assertThat(run(app, 0, "check", "--version", "1.4.2", "--force")).contains("Update available");
        assertThat(downloads).as("Check never downloads or starts installation").isEmpty();
        assertThat(run(app, 1, "--major")).contains("2.0.3");
        assertThat(run(app, 1)).contains("1.4.8");
        assertThat(downloads).containsExactly(major.version(), patch.version());
        assertThat(UpdateLevel.load(config)).isEqualTo(UpdateLevel.PATCH);
        run(app, 2, "--patch", "--major");
        run(app, 2, "check", "--minor", "--version", "1.4.8");
        releases.clear();
        releases.add(major);
        UpdateLevel.MINOR.save(config);
        assertThat(run(app, 0, "check")).contains("no eligible update");
        assertThat(run(app, 0)).contains("no eligible update");
        releases.set(0, patch);
        for (String level : List.of("--patch", "--minor", "--major")) {
            assertThat(run(app, 0, "check", level)).contains("1.4.8");
        }
        assertThat(downloads).containsExactly(major.version(), patch.version());
    }

    private ReleaseSource.Release release(String number) {
        var version = ReleaseVersion.release(number);
        return new ReleaseSource.Release(
                version, Set.of(ApplicationImage.Component.CLI.asset(version, "linux-x64"), "SHA256SUMS"));
    }

    private String run(ApplicationModule app, int expected, String... options) {
        var output = new StringWriter();
        var errors = new StringWriter();
        var command = CliComponent.factory()
                .create(app, new FileIoModule())
                .commandLine()
                .setOut(new PrintWriter(output))
                .setErr(new PrintWriter(errors));
        var args = new ArrayList<>(List.of("settings", "update"));
        args.addAll(List.of(options));
        assertThat(command.execute(args.toArray(String[]::new)))
                .as("%s: %s", args, errors)
                .isEqualTo(expected);
        return output.toString();
    }
}
