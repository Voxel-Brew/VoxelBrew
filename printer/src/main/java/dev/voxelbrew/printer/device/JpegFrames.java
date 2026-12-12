package dev.voxelbrew.printer.device;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import lombok.experimental.UtilityClass;

@UtilityClass
public class JpegFrames {
    public static final int MAX_BYTES = 8 * 1024 * 1024;

    public static byte[] read(InputStream input, int size) throws IOException {
        if (size < 4 || size > MAX_BYTES) throw new IOException("Invalid camera frame size");
        byte[] frame = input.readNBytes(size);
        if (frame.length != size) throw new EOFException("Incomplete camera frame");
        return validate(frame);
    }

    public static byte[] validate(byte[] frame) throws IOException {
        int size = frame.length;
        if (size < 4 || size > MAX_BYTES) throw new IOException("Invalid camera frame size");
        if ((frame[0] & 255) != 255
                || (frame[1] & 255) != 216
                || (frame[size - 2] & 255) != 255
                || (frame[size - 1] & 255) != 217) {
            throw new IOException("Invalid JPEG camera frame");
        }
        return frame;
    }
}
