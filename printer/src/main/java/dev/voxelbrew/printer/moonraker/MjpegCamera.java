package dev.voxelbrew.printer.moonraker;

import dev.voxelbrew.printer.device.DeviceControls.FrameStream;
import dev.voxelbrew.printer.device.JpegFrames;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** Multipart MJPEG transport with bounded reads and no redirect-based credential forwarding. */
final class MjpegCamera implements FrameStream {
    private static final Pattern BOUNDARY =
            Pattern.compile("(?i)(?:^|;)\\s*boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))");
    private static final int MAX_HEADERS = 64;
    private static final int MAX_LINE = 8192;

    private final HttpURLConnection connection;
    private final InputStream input;
    private final String boundary;

    static FrameStream open(URI uri, String key) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        if (!key.isEmpty()) connection.setRequestProperty("X-Api-Key", key);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Camera rejected the request");
            String type = connection.getContentType();
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("multipart/x-mixed-replace")) {
                throw new IOException("Camera did not provide an MJPEG stream");
            }
            var matcher = BOUNDARY.matcher(type);
            if (!matcher.find()) throw new IOException("Camera stream did not specify a boundary");
            String token = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
            if (token.length() > 200) throw new IOException("Invalid camera boundary");
            return new MjpegCamera(connection, connection.getInputStream(), "--" + token);
        } catch (IOException | RuntimeException failure) {
            connection.disconnect();
            throw failure;
        }
    }

    static byte[] readFrame(InputStream input, String boundary) throws IOException {
        boolean found = false;
        for (int line = 0; line < MAX_HEADERS; line++) {
            String value = line(input);
            if (value.equals(boundary + "--")) throw new EOFException("Camera stream ended");
            if (value.equals(boundary)) {
                found = true;
                break;
            }
        }
        if (!found) throw new IOException("Missing camera frame boundary");
        int length = -1;
        for (int line = 0; line < MAX_HEADERS; line++) {
            String header = line(input);
            if (header.isEmpty()) return length < 0 ? readUntilJpegEnd(input) : JpegFrames.read(input, length);
            if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                try {
                    length = Integer.parseInt(
                            header.substring("content-length:".length()).strip());
                    if (length < 0) throw new NumberFormatException();
                } catch (NumberFormatException failure) {
                    throw new IOException("Invalid camera frame length");
                }
            }
        }
        throw new IOException("Too many camera frame headers");
    }

    private static byte[] readUntilJpegEnd(InputStream input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (input.read() != 255 || input.read() != 216) throw new IOException("Invalid JPEG camera frame");
        bytes.write(255);
        bytes.write(216);
        int previous = 216;
        while (bytes.size() < JpegFrames.MAX_BYTES) {
            int value = input.read();
            if (value < 0) throw new EOFException("Incomplete camera frame");
            bytes.write(value);
            if (previous == 255 && value == 217) return bytes.toByteArray();
            previous = value;
        }
        throw new IOException("Camera frame exceeds size limit");
    }

    private static String line(InputStream input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        while (bytes.size() < MAX_LINE) {
            int value = input.read();
            if (value < 0) throw new EOFException("Camera stream ended");
            if (value == '\n') {
                String line = bytes.toString(StandardCharsets.US_ASCII);
                return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            }
            bytes.write(value);
        }
        throw new IOException("Camera frame header exceeds size limit");
    }

    private MjpegCamera(HttpURLConnection connection, InputStream input, String boundary) {
        this.connection = connection;
        this.input = new BufferedInputStream(input);
        this.boundary = boundary;
    }

    @Override
    public byte[] nextFrame() throws IOException {
        return readFrame(input, boundary);
    }

    @Override
    public void close() throws IOException {
        connection.disconnect();
        input.close();
    }
}
