package dev.voxelbrew.printer.bambulab;

import static org.assertj.core.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BambuCameraTest {
    @Test
    void buildsAuthenticationAndOffersCameraForA1AndP1Profiles() throws Exception {
        var auth = ByteBuffer.wrap(BambuCamera.authentication("testcode")).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(auth.getInt()).isEqualTo(64);
        assertThat(auth.getInt()).isEqualTo(0x3000);
        assertThat(new String(auth.array(), 16, 4, StandardCharsets.US_ASCII)).isEqualTo("bblp");
        assertThat(new String(auth.array(), 48, 8, StandardCharsets.US_ASCII)).isEqualTo("testcode");
        var device = new Connection("fixture.local", "testserial", "testcode");
        assertThat(BambuCamera.cameras("bambu-lab-a1-mini", device)).hasSize(1);
        assertThat(BambuCamera.cameras("bambu-lab-p1s", device)).hasSize(1);
        assertThat(BambuCamera.cameras("bambu-lab-x1-carbon", device)).isEmpty();
    }

    @Test
    void validatesJpegFrameSizeHeaderAndCompleteness() throws Exception {
        byte[] jpeg = {(byte) 255, (byte) 216, 1, (byte) 255, (byte) 217};
        var bytes = ByteBuffer.allocate(16 + jpeg.length).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(jpeg.length).putInt(0).putInt(1).putInt(0).put(jpeg);
        assertThat(BambuCamera.readFrame(new ByteArrayInputStream(bytes.array())))
                .isEqualTo(jpeg);
        assertThatThrownBy(() -> BambuCamera.readFrame(new ByteArrayInputStream(bytes.array(), 0, 17)))
                .isInstanceOf(EOFException.class);
        bytes.putInt(0, Integer.MAX_VALUE);
        assertThatThrownBy(() -> BambuCamera.readFrame(new ByteArrayInputStream(bytes.array())))
                .isInstanceOf(IOException.class)
                .hasMessage("Invalid camera frame size");
    }
}
