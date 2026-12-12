package dev.voxelbrew.printer.moonraker;

import static org.assertj.core.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MjpegCameraTest {
    @Test
    void readsSuccessiveFramesWithAndWithoutContentLength() throws Exception {
        byte[] jpeg = {(byte) 255, (byte) 216, 1, (byte) 255, (byte) 217};
        var bytes = new ByteArrayOutputStream();
        bytes.write("--camera\r\nContent-Type: image/jpeg\r\nContent-Length: 5\r\n\r\n"
                .getBytes(StandardCharsets.US_ASCII));
        bytes.write(jpeg);
        bytes.write("\r\n--camera\r\nContent-Type: image/jpeg\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        bytes.write(jpeg);
        bytes.write("\r\n--camera--\r\n".getBytes(StandardCharsets.US_ASCII));
        var input = new ByteArrayInputStream(bytes.toByteArray());
        assertThat(MjpegCamera.readFrame(input, "--camera")).isEqualTo(jpeg);
        assertThat(MjpegCamera.readFrame(input, "--camera")).isEqualTo(jpeg);
        assertThatThrownBy(() -> MjpegCamera.readFrame(input, "--camera")).isInstanceOf(EOFException.class);
    }
}
