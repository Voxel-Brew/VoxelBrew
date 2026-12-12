package dev.voxelbrew.printer.device;

import dev.voxelbrew.api.printer.Printer;
import dev.voxelbrew.api.printer.driver.Driver;
import dev.voxelbrew.api.printer.driver.DriverStatus;
import java.io.IOException;
import java.util.List;
import java.util.Objects;

/** Optional desktop controls exposed by registered printer drivers. All I/O is blocking. */
public interface DeviceControls extends Driver {
    enum Axis {
        X,
        Y,
        Z
    }

    enum Step {
        TENTH("0.1"),
        ONE("1"),
        TEN("10");

        private final String millimeters;

        Step(String millimeters) {
            this.millimeters = millimeters;
        }

        public String millimeters() {
            return millimeters;
        }
    }

    sealed interface Command permits Home, Jog, Light {}

    record Home() implements Command {}

    record Jog(Axis axis, Step step, boolean positive) implements Command {
        public Jog {
            Objects.requireNonNull(axis);
            Objects.requireNonNull(step);
        }

        public String moveLine() {
            String feed = axis == Axis.Z ? "300" : "1200";
            return "G1 " + axis + (positive ? "" : "-") + step.millimeters() + " F" + feed;
        }
    }

    record Light(String target, boolean on) implements Command {
        public Light {
            Objects.requireNonNull(target);
        }
    }

    enum LightState {
        OFF,
        ON,
        UNKNOWN
    }

    record LightTarget(String name, LightState state) {}

    record Capabilities(DriverStatus status, boolean motion, List<LightTarget> lights, List<Camera> cameras) {
        public Capabilities {
            Objects.requireNonNull(status);
            lights = List.copyOf(lights);
            cameras = List.copyOf(cameras);
        }
    }

    record Camera(String name, boolean flipHorizontal, boolean flipVertical, int rotation, OpenFrameStream open) {
        @Override
        public String toString() {
            return name;
        }
    }

    @FunctionalInterface
    interface OpenFrameStream {
        FrameStream get() throws IOException;
    }

    interface FrameStream extends AutoCloseable {
        byte[] nextFrame() throws IOException;

        @Override
        void close() throws IOException;
    }

    /** The device may have received this command. Callers must never retry it automatically. */
    final class UnconfirmedCommandException extends IOException {
        private static final long serialVersionUID = 1L;

        public UnconfirmedCommandException() {
            super("The printer did not confirm the command");
        }
    }

    static boolean canMove(DriverStatus status) {
        return status.state() == DriverStatus.State.IDLE || status.state() == DriverStatus.State.COMPLETE;
    }

    default Capabilities inspect(Printer printer) throws IOException {
        return inspect(printer, true);
    }

    /** Reads current controls and optionally discovers available camera feeds. */
    Capabilities inspect(Printer printer, boolean includeCameras) throws IOException;

    void execute(Printer printer, Command command) throws IOException;
}
