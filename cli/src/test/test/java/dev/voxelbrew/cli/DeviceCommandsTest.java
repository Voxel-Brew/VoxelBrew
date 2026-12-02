package dev.voxelbrew.cli;

import static org.assertj.core.api.Assertions.*;

import dev.voxelbrew.api.model.CadDocument;
import dev.voxelbrew.api.model.printing.*;
import dev.voxelbrew.api.model.vui.*;
import dev.voxelbrew.api.printer.*;
import dev.voxelbrew.api.printer.driver.*;
import dev.voxelbrew.printer.internal.FilamentRouting;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class DeviceCommandsTest {
    final List<Printer> saved = new ArrayList<>();

    @TempDir
    Path directory;

    String output;
    int statusCalls;
    DriverStatus printerStatus = DriverStatus.unknown("offline");

    static Profile profile() {
        var p = PrintProfile.resolve(PrintSetup.empty()).printer();
        return new Profile(
                p.id(),
                p.name(),
                "Generic",
                p.bed(),
                p.excludedZones(),
                p.usableHeight(),
                p.nozzleMm(),
                1.75,
                1,
                p.firmware(),
                p.outputFormat(),
                true,
                null);
    }

    int run(String... args) {
        return runWithDriver(null, args);
    }

    int runWithDriver(Driver selectedDriver, String... args) {
        var root = new CommandLine(CommandLine.Model.CommandSpec.create().name("test"));
        var store = new PrinterStore() {
            @Override
            public Snapshot load() {
                return new Snapshot(saved, List.of());
            }

            @Override
            public void save(Printer p) {
                saved.removeIf(old -> old.id().equals(p.id()));
                saved.add(p);
            }

            @Override
            public void remove(String id) {
                saved.removeIf(p -> p.id().equals(id));
            }
        };
        var fallbackDriver = new Driver() {
            @Override
            public String id() {
                return "external";
            }

            @Override
            public String name() {
                return "External";
            }

            @Override
            public DriverStatus readPrinterStatus(DriverConfiguration c) {
                statusCalls++;
                return printerStatus;
            }

            @Override
            public PrintResult print(DriverConfiguration c, PrintArtifact a) {
                return new PrintResult.Failure(Set.of("Rejected by driver"));
            }

            @Override
            public DriverGui gui() {
                return new DriverGui() {
                    @Override
                    public Layout layout() {
                        return new VerticalLayout(new PasswordField("token", "Token", ""));
                    }

                    @Override
                    public Map<String, String> validate(Map<String, String> values) {
                        return values.getOrDefault("token", "").isBlank()
                                ? Map.of("token", "Token required")
                                : Map.of();
                    }

                    @Override
                    public DriverConfiguration buildConfiguration(Map<String, String> values) {
                        return new DriverConfiguration(
                                Map.of("token", values.get("token").toCharArray()));
                    }
                };
            }
        };
        var driver = selectedDriver == null ? fallbackDriver : selectedDriver;
        var catalog = new PrinterProfileCatalog() {
            @Override
            public Path directory() {
                return directory;
            }

            @Override
            public Result load() {
                return new Result(List.of(new Entry(profile(), null, "fixture", true)), List.of());
            }

            @Override
            public int exportDefaults(Set<String> ids) {
                return 0;
            }

            @Override
            public String fallbackImage() {
                return null;
            }

            @Override
            public Profile save(Profile p, Path image) {
                throw new UnsupportedOperationException();
            }
        };
        new DeviceCommands(
                        store,
                        () -> new DriverRegistry() {
                            @Override
                            public DriverRegistry withDirectory(Path plugins) {
                                return this;
                            }

                            @Override
                            @lombok.NonNull
                            public List<Driver> drivers() {
                                return List.of(driver);
                            }

                            @Override
                            @lombok.NonNull
                            public Optional<Driver> find(@lombok.NonNull String id) {
                                return id.equals(driver.id()) ? Optional.of(driver) : Optional.empty();
                            }

                            @Override
                            public void close() {}
                        },
                        file -> {
                            var doc = CadDocument.empty();
                            var lines = List.of("G1 X1");
                            var artifact = PrintTarget.attach(
                                    null,
                                    lines,
                                    doc.printSetup()
                                            .withPrintTarget(
                                                    saved.isEmpty()
                                                            ? "id"
                                                            : saved.getFirst().id()));
                            var metadata = new HashMap<>(artifact.metadata());
                            metadata.put("filament.1.type", "PETG");
                            return doc.withGcode(Map.of("plate-1", lines))
                                    .withPrintArtifacts(Map.of(
                                            "plate-1",
                                            new PrintArtifact(
                                                    artifact.format(),
                                                    artifact.base64(),
                                                    artifact.sha256(),
                                                    metadata)));
                        },
                        (d, file, overwrite) -> {},
                        catalog)
                .install(root);
        var text = new StringWriter();
        root.setOut(new PrintWriter(text));
        root.setErr(new PrintWriter(text));
        root.setExecutionExceptionHandler((e, c, p) -> {
            c.getErr().println(e.getMessage());
            return 1;
        });
        int result = root.execute(args);
        output = text.toString();
        return result;
    }

    @Test
    void savesTypedSecretsAndEditsWithoutVendorKnowledge() throws Exception {
        var secret = directory.resolve("token");
        Files.writeString(secret, "sensitive\n");
        assertThat(run(
                        "printer",
                        "device",
                        "add",
                        "--device",
                        "Lab",
                        "--driver",
                        "external",
                        "--profile",
                        profile().id(),
                        "--setting-file",
                        "token=" + secret))
                .isZero();
        assertThat(saved.getFirst().driverConfiguration().requirePasswordProperty("token"))
                .isEqualTo("sensitive".toCharArray());
        var id = saved.getFirst().id();
        assertThat(run("printer", "device", "set", "--device", "Lab", "--name", "Renamed"))
                .isZero();
        assertThat(saved.getFirst().id()).isEqualTo(id);
        assertThat(run("printer", "device", "show", "--device", "Renamed")).isZero();
        assertThat(output).doesNotContain("sensitive");
        assertThat(run("printer", "status", "--device", "Renamed")).isZero();
        assertThat(statusCalls).isEqualTo(1);
        assertThat(run("printer", "print", "unused.vxb", "--device", "Renamed")).isEqualTo(1);
        assertThat(output).contains("Rejected by driver");
    }

    @Test
    void listsEvenOneFilamentAndSubmitsOnlyAnAvailableExplicitSelection() {
        saved.add(new Printer("id", "Lab", "routing", new DriverConfiguration(Map.of()), profile()));
        var tray = new FilamentRouting.Source(FilamentRouting.Kind.AMS, 0, 2, "PETG", "#DB6B46");
        var spool = new FilamentRouting.Source(FilamentRouting.Kind.EXTERNAL, 0, 0, "PLA", "#123456");
        var sources = new ArrayList<>(List.of(tray));
        var submitted = new ArrayList<FilamentRouting.Source>();
        var driver = new FilamentRouting() {
            @Override
            public String id() {
                return "routing";
            }

            @Override
            public String name() {
                return id();
            }

            @Override
            public DriverGui gui() {
                throw new UnsupportedOperationException();
            }

            @Override
            public DriverStatus readPrinterStatus(DriverConfiguration configuration) {
                throw new AssertionError("Should not request status for discovery or routing");
            }

            @Override
            public List<Source> readFilamentSources(DriverConfiguration configuration) {
                return List.copyOf(sources);
            }

            @Override
            public PrintResult print(DriverConfiguration configuration, PrintArtifact artifact) {
                throw new AssertionError("Explicit selection must use routed submission");
            }

            @Override
            public PrintResult print(DriverConfiguration configuration, PrintArtifact artifact, Source source) {
                submitted.add(source);
                return PrintResult.Success.SUCCESS;
            }
        };
        assertThat(runWithDriver(driver, "printer", "filaments", "--device", "Lab"))
                .isZero();
        assertThat(output.lines()).containsExactly("SOURCE\tMATERIAL\tCOLOR", "ams-1-3\tPETG\t#DB6B46");
        assertThat(runWithDriver(driver, "printer", "print", "unused.vxb", "--device", "Lab", "--filament", "ams-1-1"))
                .isEqualTo(1);
        assertThat(output).contains("ams-1-1", "printer filaments");
        sources.add(spool);
        assertThat(runWithDriver(driver, "printer", "print", "unused.vxb", "--device", "Lab", "--filament", "external"))
                .isEqualTo(1);
        assertThat(output).contains("is PLA", "sliced for PETG");
        assertThat(submitted).isEmpty();
        assertThat(runWithDriver(driver, "printer", "print", "unused.vxb", "--device", "Lab", "--filament", "ams-1-3"))
                .isZero();
        assertThat(submitted).containsExactly(tray);
    }

    @Test
    void failedMonitoringReturnsNonzeroForStatusWatchAndConnectionTest() {
        saved.add(new Printer("id", "Lab", "external", new DriverConfiguration(Map.of()), profile()));
        printerStatus = new DriverStatus(
                DriverStatus.State.ERROR,
                "",
                OptionalDouble.empty(),
                OptionalDouble.empty(),
                OptionalDouble.empty(),
                OptionalDouble.empty(),
                "Cannot read printer status: connection failed");
        for (var arguments : List.of(
                new String[] {"printer", "status", "--device", "Lab"},
                new String[] {"printer", "status", "--device", "Lab", "--watch"},
                new String[] {"printer", "device", "test", "--device", "Lab"})) {
            assertThat(run(arguments)).isEqualTo(1);
            assertThat(output).contains("connection failed");
        }
    }

    @Test
    void invalidSettingsDoNotPersist() {
        assertThat(run(
                        "printer",
                        "device",
                        "add",
                        "--device",
                        "Lab",
                        "--driver",
                        "external",
                        "--profile",
                        profile().id()))
                .isEqualTo(1);
        assertThat(saved).isEmpty();
    }

    @Test
    void missingDriverHasActionableError() {
        saved.add(new Printer("id", "Lab", "missing", new DriverConfiguration(Map.of()), profile()));
        for (var arguments : List.of(
                new String[] {"printer", "status", "--device", "Lab"},
                new String[] {"printer", "print", "unused.vxb", "--device", "Lab"},
                new String[] {"printer", "device", "test", "--device", "Lab"},
                new String[] {"printer", "device", "set", "--device", "Lab", "--name", "Renamed"},
                new String[] {
                    "printer",
                    "device",
                    "add",
                    "--device",
                    "New",
                    "--driver",
                    "missing",
                    "--profile",
                    profile().id()
                })) {
            assertThat(run(arguments)).as("%s", String.join(" ", arguments)).isEqualTo(1);
            assertThat(output).contains("Missing printer driver missing", "Install its plugin", "--driver");
        }
        assertThat(statusCalls).isZero();
        assertThat(saved).hasSize(1);
        assertThat(saved.getFirst().name()).isEqualTo("Lab");
    }
}
