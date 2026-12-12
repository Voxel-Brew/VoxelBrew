package dev.voxelbrew.printer.moonraker;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.voxelbrew.printer.device.DeviceControls.Camera;
import dev.voxelbrew.printer.device.DeviceControls.FrameStream;
import dev.voxelbrew.printer.device.JpegFrames;
import dev.voxelbrew.printer.internal.TransportValues;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** The stock U1 publishes refreshed JPEGs while a LAN monitor is awake. */
final class SnapmakerU1Camera implements FrameStream {
    static final String SNAPSHOT_PATH = "/server/files/camera/monitor.jpg";

    private static final Duration IO_TIMEOUT = Duration.ofSeconds(4);
    private static final long RENEW_NANOS = Duration.ofSeconds(10).toNanos();
    private static final long FRAME_TIMEOUT_NANOS = Duration.ofSeconds(8).toNanos();
    private static final Duration FRAME_INTERVAL = Duration.ofMillis(250);
    private static final String WAKE = """
            {"jsonrpc":"2.0","id":1,"method":"camera.start_monitor","params":{"domain":"lan","interval":0}}
            """.strip();

    private final HttpClient client;
    private final WebSocket socket;
    private final Monitor monitor;
    private final URI snapshot;
    private final String key;
    private final AtomicBoolean closed = new AtomicBoolean();
    private long nextWake;
    private boolean readingStarted;

    private static final class Monitor implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();
        private volatile boolean failed;
        private boolean oversized;

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            if (text.length() + data.length() > 16384) oversized = true;
            if (!oversized) text.append(data);
            if (last) {
                if (!oversized) checkResponse();
                text.setLength(0);
                oversized = false;
            }
            webSocket.request(1);
            return null;
        }

        private void checkResponse() {
            try {
                var response = TransportValues.object(JsonParser.parseString(text.toString()));
                if ("1".equals(TransportValues.string(response.get("id"))) && response.has("error")) failed = true;
            } catch (JsonParseException ignored) {
                // A notification or an invalid message is not a response to the camera command.
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            failed = true;
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            failed = true;
        }
    }

    private static final class RejectedSnapshot extends IOException {
        private static final long serialVersionUID = 1L;

        RejectedSnapshot() {
            super("Snapmaker camera rejected the snapshot request");
        }
    }

    static Camera camera(Connection printer) {
        return new Camera("Chamber camera", false, false, 0, () -> open(printer));
    }

    private static FrameStream open(Connection printer) throws IOException {
        String base = printer.address().replaceAll("/+$", "");
        var websocket = URI.create(base.replaceFirst("^http", "ws") + "/websocket");
        var snapshot = URI.create(base + SNAPSHOT_PATH);
        var client = HttpClient.newBuilder().connectTimeout(IO_TIMEOUT).build();
        var monitor = new Monitor();
        var builder = client.newWebSocketBuilder().connectTimeout(IO_TIMEOUT);
        if (!printer.secret().isEmpty()) builder.header("X-Api-Key", printer.secret());
        var opening = builder.buildAsync(websocket, monitor);
        try {
            var socket = await(opening, "Could not open the Snapmaker camera connection");
            return new SnapmakerU1Camera(client, socket, monitor, snapshot, printer.secret());
        } catch (IOException failure) {
            opening.thenAccept(WebSocket::abort);
            opening.cancel(true);
            client.shutdownNow();
            throw failure;
        }
    }

    private static <T> T await(CompletableFuture<T> task, String message) throws IOException {
        try {
            return task.get(IO_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Snapmaker camera stopped");
        } catch (ExecutionException | TimeoutException | CancellationException failure) {
            throw new IOException(message);
        }
    }

    private static void waitForFrame() throws IOException {
        try {
            Thread.sleep(FRAME_INTERVAL);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Snapmaker camera stopped");
        }
    }

    private SnapmakerU1Camera(HttpClient client, WebSocket socket, Monitor monitor, URI snapshot, String key) {
        this.client = client;
        this.socket = socket;
        this.monitor = monitor;
        this.snapshot = snapshot;
        this.key = key;
    }

    @Override
    public byte[] nextFrame() throws IOException {
        if (readingStarted) waitForFrame();
        readingStarted = true;
        long deadline = System.nanoTime() + FRAME_TIMEOUT_NANOS;
        do {
            if (closed.get() || monitor.failed) throw new IOException("Snapmaker camera connection ended");
            wakeIfNeeded();
            try {
                byte[] frame = readSnapshot();
                if (monitor.failed || closed.get()) throw new IOException("Snapmaker camera connection ended");
                return frame;
            } catch (IOException failure) {
                if (failure instanceof RejectedSnapshot
                        || Thread.currentThread().isInterrupted()
                        || System.nanoTime() - deadline >= 0) throw failure;
                // The first file may not exist yet, or the camera may be replacing it.
                waitForFrame();
            }
        } while (!closed.get());
        throw new IOException("Snapmaker camera stopped");
    }

    private void wakeIfNeeded() throws IOException {
        long now = System.nanoTime();
        if (nextWake != 0 && now - nextWake < 0) return;
        await(socket.sendText(WAKE, true), "Could not wake the Snapmaker camera");
        nextWake = now + RENEW_NANOS;
    }

    private byte[] readSnapshot() throws IOException {
        URI fresh = URI.create(snapshot + "?voxelbrew=" + System.nanoTime());
        var connection = (HttpURLConnection) fresh.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout((int) IO_TIMEOUT.toMillis());
        connection.setReadTimeout((int) IO_TIMEOUT.toMillis());
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        if (!key.isEmpty()) connection.setRequestProperty("X-Api-Key", key);
        try {
            int status = connection.getResponseCode();
            if (status == 401 || status == 403 || status / 100 == 3) throw new RejectedSnapshot();
            if (status != 200) throw new IOException("Snapmaker camera is not providing a snapshot");
            try (var input = connection.getInputStream()) {
                return JpegFrames.validate(input.readNBytes(JpegFrames.MAX_BYTES + 1));
            }
        } finally {
            connection.disconnect();
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            // Let the printer's monitor expire so other viewers can keep using the camera.
            socket.abort();
            client.shutdownNow();
        }
    }
}
