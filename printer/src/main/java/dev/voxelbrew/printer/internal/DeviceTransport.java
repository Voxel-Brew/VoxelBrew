package dev.voxelbrew.printer.internal;

import dev.voxelbrew.api.printer.driver.DriverStatus;
import dev.voxelbrew.printer.device.DeviceControls.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.DoubleConsumer;

/** Blocking operations; hosts invoke these on their device worker, never the UI thread. */
public interface DeviceTransport extends AutoCloseable {

    record Upload(String filename, String sha256) {}

    DriverStatus status() throws IOException;

    default List<FilamentRouting.Source> filamentSources() throws IOException {
        return List.of();
    }

    default List<LightTarget> lights() throws IOException {
        return List.of();
    }

    default List<Camera> cameras() throws IOException {
        return List.of();
    }

    default void execute(Command command) throws IOException {
        throw new JobRejectedException("Device controls are unavailable");
    }

    Upload upload(Path artifact, DoubleConsumer progress) throws IOException;

    void start(Upload upload) throws IOException;

    default void start(Upload upload, FilamentRouting.Source source) throws IOException {
        if (source != null) throw new JobRejectedException("Transport does not support filament routing");
        start(upload);
    }

    @Override
    void close();
}
