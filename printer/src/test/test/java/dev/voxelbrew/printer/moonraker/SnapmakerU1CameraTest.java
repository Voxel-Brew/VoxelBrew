package dev.voxelbrew.printer.moonraker;

import static org.assertj.core.api.Assertions.*;

import com.google.gson.JsonParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class SnapmakerU1CameraTest {
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private record Request(String target, Map<String, String> headers) {}

    private static Request request(BufferedInputStream input) throws IOException {
        String target = line(input).split(" ")[1];
        var headers = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (String line = line(input); !line.isEmpty(); line = line(input)) {
            int colon = line.indexOf(':');
            headers.put(line.substring(0, colon), line.substring(colon + 1).strip());
        }
        return new Request(target, headers);
    }

    private static String line(InputStream input) throws IOException {
        var line = new ByteArrayOutputStream();
        for (int value = input.read(); value != -1; value = input.read()) {
            if (value == '\n') return line.toString(StandardCharsets.US_ASCII).strip();
            line.write(value);
        }
        throw new EOFException("Incomplete request");
    }

    private static byte[] readTextFrame(InputStream input) throws IOException {
        assertThat(input.read()).isEqualTo(0x81);
        int length = input.read();
        assertThat(length).isBetween(0x80, 0xFD);
        byte[] mask = input.readNBytes(4);
        byte[] body = input.readNBytes(length & 0x7F);
        for (int index = 0; index < body.length; index++) {
            body[index] ^= mask[index % 4];
        }
        return body;
    }

    private static byte[] serveMonitor(ServerSocket server, CountDownLatch awake) throws Exception {
        try (var connection = server.accept()) {
            connection.setSoTimeout(7000);
            var input = new BufferedInputStream(connection.getInputStream());
            var request = request(input);
            assertThat(request.target()).isEqualTo("/printer/websocket");
            assertThat(request.headers()).containsEntry("X-Api-Key", "fixture-key");
            byte[] handshake =
                    (request.headers().get("Sec-WebSocket-Key") + WEBSOCKET_GUID).getBytes(StandardCharsets.US_ASCII);
            String accepted = Base64.getEncoder()
                    .encodeToString(MessageDigest.getInstance("SHA-1").digest(handshake));
            var output = connection.getOutputStream();
            output.write(("HTTP/1.1 101 Switching Protocols\r\n"
                            + "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                            + accepted + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            output.flush();
            byte[] wake = readTextFrame(input);
            awake.countDown();
            assertThat(input.read())
                    .as("Closing playback must close the monitor connection")
                    .isEqualTo(-1);
            return wake;
        }
    }

    private static List<String> serveSnapshots(ServerSocket server, CountDownLatch awake, List<byte[]> bodies)
            throws Exception {
        assertThat(awake.await(5, TimeUnit.SECONDS)).isTrue();
        var targets = new ArrayList<String>();
        for (int index = 0; index < bodies.size(); index++) {
            try (var connection = server.accept()) {
                connection.setSoTimeout(4000);
                var request = request(new BufferedInputStream(connection.getInputStream()));
                assertThat(request.target()).startsWith("/printer/server/files/camera/monitor.jpg?voxelbrew=");
                assertThat(request.headers()).containsEntry("X-Api-Key", "fixture-key");
                assertThat(request.headers().get("Cache-Control")).contains("no-cache");
                targets.add(request.target());
                byte[] body = bodies.get(index);
                String status = index == 0 ? "404 Not Found" : "200 OK";
                var output = connection.getOutputStream();
                output.write(("HTTP/1.1 " + status + "\r\nConnection: close\r\n"
                                + "Content-Type: image/jpeg\r\nContent-Length: " + body.length + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                output.write(body);
                output.flush();
            }
        }
        return targets;
    }

    @Test
    void wakesStockMonitorAndReadsChangingAuthenticatedSnapshotsUntilClosed() throws Exception {
        byte[] first = {(byte) 255, (byte) 216, 1, (byte) 255, (byte) 217};
        byte[] second = {(byte) 255, (byte) 216, 2, (byte) 255, (byte) 217};
        var awake = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor();
                var server = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(7000);
            var monitor = executor.submit(() -> serveMonitor(server, awake));
            var snapshot = executor.submit(() ->
                    serveSnapshots(server, awake, List.of(new byte[0], new byte[] {1, 2}, first, second)));
            var connection =
                    new Connection("http://127.0.0.1:" + server.getLocalPort() + "/printer", "", "fixture-key");
            try (var stream = SnapmakerU1Camera.camera(connection).open().get()) {
                assertThat(stream.nextFrame()).isEqualTo(first);
                assertThat(stream.nextFrame()).isEqualTo(second);
            }
            assertThat(snapshot.get(5, TimeUnit.SECONDS)).hasSize(4).doesNotHaveDuplicates();
            var sent = JsonParser.parseString(new String(monitor.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertThat(sent.get("method").getAsString()).isEqualTo("camera.start_monitor");
            assertThat(sent.getAsJsonObject("params").get("domain").getAsString())
                    .isEqualTo("lan");
            assertThat(sent.getAsJsonObject("params").get("interval").getAsInt())
                    .isZero();
        }
    }
}
