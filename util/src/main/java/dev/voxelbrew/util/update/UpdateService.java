package dev.voxelbrew.util.update;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import lombok.NonNull;

/** Shared explicit update workflow. No network access occurs at application startup. */
@lombok.extern.slf4j.Slf4j
public final class UpdateService {
    private final ApplicationImage.Component component;

    private final ReleaseVersion current;

    private final String platform;
    private final ReleaseSource source;
    private final Optional<ApplicationImage> installation;

    public record Request(ReleaseVersion version, boolean force, UpdateLevel maximum) {
        public Request(ReleaseVersion version, boolean force) {
            this(version, force, UpdateLevel.MINOR);
        }

        public Request {
            Objects.requireNonNull(maximum);
            if (version != null && version.snapshot()) {
                throw new IllegalArgumentException("Select a published release version");
            }
        }
    }

    public record Check(
            ReleaseSource.Release release, String asset, boolean available, boolean installable, String message) {}

    public record Choice(UpdateLevel level, Check check) {}

    public static final class Prepared implements AutoCloseable {
        private final Path stage;
        private final String platform;
        private final Object handoffLock = new Object();
        private ApplicationImage.Lease lease;
        private boolean handingOff, handedOff, closed;

        Prepared(Path stage, ApplicationImage.Lease lease, String platform) {
            this.stage = stage;
            this.lease = lease;
            this.platform = platform;
        }

        public Path statusFile() {
            return stage.resolve("status.properties");
        }

        public Path logFile() {
            return stage.resolve("helper.log");
        }

        public void handOff() throws IOException {
            synchronized (handoffLock) {
                if (closed || handedOff || handingOff || lease == null) {
                    throw new IOException("Update is no longer available");
                }
                handingOff = true;
            }
            try {
                launchHelper();
            } finally {
                synchronized (handoffLock) {
                    handingOff = false;
                    handoffLock.notifyAll();
                }
            }
        }

        private void launchHelper() throws IOException {
            Path worker = stage.resolve("worker");
            String executable = platform.startsWith("windows-") ? "javaw.exe" : "java";
            if (platform.startsWith("windows-") && !Files.isRegularFile(worker.resolve("runtime/bin/" + executable))) {
                executable = "java.exe";
            }
            var process = new ProcessBuilder(
                            worker.resolve("runtime/bin/" + executable).toString(),
                            "-cp",
                            worker.resolve("updater.jar").toString(),
                            UpdateHelper.class.getName(),
                            stage.resolve("job.properties").toString())
                    .directory(worker.toFile())
                    .redirectOutput(logFile().toFile())
                    .redirectErrorStream(true)
                    .start();
            try {
                lease.close();
                lease = null;
                long deadline =
                        System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
                while (process.isAlive() && System.nanoTime() < deadline) {
                    var status = ApplicationImage.read(statusFile());
                    if ("READY".equals(status.getProperty("state"))) {
                        handedOff = true;
                        return;
                    }
                    if ("FAILED".equals(status.getProperty("state"))) {
                        throw new IOException(status.getProperty("message"));
                    }
                    Thread.sleep(50);
                }
                String detail = Files.exists(logFile()) ? Files.readString(logFile()) : "No helper output";
                throw new IOException("Update helper did not become ready: " + detail);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Update handoff interrupted", interrupted);
            } finally {
                if (!handedOff) {
                    process.destroyForcibly();
                    try {
                        process.waitFor();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            boolean interrupted = false;
            try {
                synchronized (handoffLock) {
                    if (closed) return;
                    closed = true;
                    // The helper must stop using the staging directory before cleanup.
                    while (handingOff) {
                        try {
                            handoffLock.wait();
                        } catch (InterruptedException failure) {
                            interrupted = true;
                        }
                    }
                    if (lease != null) lease.close();
                    if (!handedOff) UpdateFiles.deleteStage(stage);
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    public static UpdateService system(ApplicationImage.Component component) throws IOException {
        return new UpdateService(
                component,
                ReleaseVersion.parse(BuildVersion.current()),
                ApplicationImage.currentPlatform(),
                dev.voxelbrew.util.services.Services.load(ReleaseSource.class),
                ApplicationImage.detect(component));
    }

    public UpdateService(
            @NonNull ApplicationImage.Component component,
            @NonNull ReleaseVersion current,
            @NonNull String platform,
            @NonNull ReleaseSource source,
            @NonNull Optional<ApplicationImage> installation) {
        this.component = component;
        this.current = current;
        this.platform = platform;
        this.source = source;
        this.installation = installation;
        installation.ifPresent(image -> {
            if (image.component() != component
                    || !image.platform().equals(platform)
                    || !image.version().equals(current)) {
                throw new IllegalArgumentException("Updater and installation identities must match");
            }
        });
    }

    public Check check(Request request, UpdateCancellation cancellation) throws IOException {
        log.info("Checking {} updates for {} from version {}", component, platform, current);
        ReleaseSource.Release release;
        if (request.version() != null) {
            release = source.fetch(request.version(), cancellation);
            cancellation.check();
            if (!release.version().equals(request.version())) {
                throw new IOException("Release source returned the wrong version");
            }
        } else {
            var choices = select(request.force(), cancellation);
            release = choices.entrySet().stream()
                    .filter(entry -> entry.getKey().compareTo(request.maximum()) <= 0)
                    .map(Map.Entry::getValue)
                    .max(Comparator.comparing(ReleaseSource.Release::version))
                    .orElse(null);
        }
        var result = result(release, request.force());
        if (release != null) validateAssets(release, result.asset());
        return result;
    }

    public List<Choice> choices(boolean force, UpdateCancellation cancellation) throws IOException {
        return select(force, cancellation).entrySet().stream()
                .map(entry -> new Choice(entry.getKey(), result(entry.getValue(), force)))
                .toList();
    }

    public boolean canInstall() {
        return installation.isPresent();
    }

    public ReleaseVersion currentVersion() {
        return current;
    }

    private Map<UpdateLevel, ReleaseSource.Release> select(boolean force, UpdateCancellation cancellation)
            throws IOException {
        var choices = new EnumMap<UpdateLevel, ReleaseSource.Release>(UpdateLevel.class);
        for (var release : source.list(cancellation)) {
            cancellation.check();
            int order = release.version().compareTo(current);
            if (order > 0 || force && order == 0) {
                var level = UpdateLevel.between(current, release.version());
                choices.merge(
                        level, release, (left, right) -> left.version().compareTo(right.version()) >= 0 ? left : right);
            }
        }
        cancellation.check();
        return choices;
    }

    private void validateAssets(ReleaseSource.Release release, String asset) throws IOException {
        if (!release.assets().contains(asset)) {
            throw new IOException(
                    "Release " + release.tag() + " has no qualified " + component + " download for " + platform);
        }
        if (!release.assets().contains("SHA256SUMS")) {
            throw new IOException("Release is missing required SHA256SUMS; update refused");
        }
    }

    private Check result(ReleaseSource.Release release, boolean force) {
        boolean available = release != null && (force || !release.version().equals(current));
        String message = available
                ? "Update available: " + current + " → " + release.version()
                : "Already current: " + current + " (no eligible update)";
        if (installation.isEmpty()) {
            message += ". Installation requires a released app image; development distributions are not replaced.";
        }
        log.info(
                "Update check completed: selected {}, available={}, installable={}",
                release == null ? null : release.version(),
                available,
                installation.isPresent());
        return new Check(
                release,
                release == null ? null : component.asset(release.version(), platform),
                available,
                installation.isPresent(),
                message);
    }

    public Prepared prepare(Check check, UpdateCancellation cancellation, Consumer<String> progress)
            throws IOException {
        if (!check.available()) throw new IOException("No update selected");
        var image = installation.orElseThrow(
                () -> new IOException(
                        "Cannot self-update a development distribution or standalone JAR. Use the released bundled application."));
        if (!check.asset().equals(component.asset(check.release().version(), platform))) {
            throw new IOException("Wrong application update asset");
        }
        validateAssets(check.release(), check.asset());
        ApplicationImage.Lease lease = ApplicationImage.lock(image.updateLock(), false);
        log.info(
                "Preparing verified {} update to {}", component, check.release().version());
        Path stage = null;
        boolean complete = false;
        try {
            cancellation.check();
            Path parent = image.root().getParent();
            if (parent == null) throw new IOException("Installation has no parent directory");
            stage = Files.createTempDirectory(parent, ".VoxelBrew-update-");
            Path archive = stage.resolve(check.asset()), checksums = stage.resolve("SHA256SUMS");
            progress.accept("Downloading " + check.asset());
            source.download(check.release(), check.asset(), archive, cancellation);
            source.download(check.release(), "SHA256SUMS", checksums, cancellation);
            progress.accept("Verifying SHA-256 checksum");
            UpdateArchive.verify(archive, checksums, check.asset(), cancellation);
            progress.accept("Preparing application and native libraries");
            Path payload = UpdateArchive.extract(
                    archive, stage.resolve("payload"), component.imageName(platform), cancellation);
            var replacement = ApplicationImage.open(payload, component, platform);
            if (!replacement.version().equals(check.release().version())) {
                throw new IOException("Downloaded image has the wrong product version");
            }
            if (!platform.startsWith("windows-")
                    && (!Files.isExecutable(replacement.launcher())
                            || !Files.isExecutable(replacement.runtime().resolve("bin/java")))) {
                throw new IOException("Downloaded image is missing Unix executable permissions");
            }
            progress.accept("Preparing independent update helper");
            Path worker = Files.createDirectory(stage.resolve("worker"));
            UpdateFiles.copyTree(image.runtime(), worker.resolve("runtime"), cancellation);
            Files.copy(image.appDirectory().resolve(image.updaterJar()), worker.resolve("updater.jar"));
            cancellation.check();
            var p = new Properties();
            p.setProperty("target", image.root().toString());
            p.setProperty("component", component.name());
            p.setProperty("platform", platform);
            p.setProperty("oldVersion", image.version().toString());
            p.setProperty("newVersion", replacement.version().toString());
            p.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
            p.setProperty(
                    "processStart",
                    ProcessHandle.current()
                            .info()
                            .startInstant()
                            .orElseThrow(() -> new IOException("Cannot identify current process start time"))
                            .toString());
            try (var output = Files.newOutputStream(stage.resolve("job.properties"))) {
                p.store(output, "VoxelBrew staged update");
            }
            UpdateHelper.status(stage, "PREPARED", "Ready to install " + replacement.version() + " after exit");
            complete = true;
            log.info("Update {} is staged and ready for handoff", replacement.version());
            return new Prepared(stage, lease, platform);
        } finally {
            if (!complete) {
                log.debug("Discarding incomplete update staging");
                try {
                    lease.close();
                } finally {
                    if (stage != null) UpdateFiles.deleteStage(stage);
                }
            }
        }
    }
}
