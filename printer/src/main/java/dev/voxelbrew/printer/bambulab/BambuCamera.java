package dev.voxelbrew.printer.bambulab;

import dev.voxelbrew.printer.device.DeviceControls.*;
import dev.voxelbrew.printer.device.JpegFrames;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.*;
import javax.naming.ldap.LdapName;
import javax.net.ssl.*;

/** A1 and P1 LAN chamber camera. The device certificate identifies the saved printer serial. */
final class BambuCamera implements FrameStream {
    private static final Set<String> PROFILES =
            Set.of("bambu-lab-a1", "bambu-lab-a1-mini", "bambu-lab-p1p", "bambu-lab-p1s");

    private final SSLSocket socket;
    private final InputStream input;

    static List<Camera> cameras(String profile, Connection device) {
        return PROFILES.contains(profile)
                ? List.of(new Camera("Chamber camera", false, false, 0, () -> open(device)))
                : List.of();
    }

    static byte[] authentication(String secret) throws IOException {
        if (secret.isEmpty()
                || secret.length() > 32
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(secret)) {
            throw new IOException("Invalid Bambu LAN access code");
        }
        return ByteBuffer.allocate(80)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(64)
                .putInt(0x3000)
                .position(16)
                .put("bblp".getBytes(StandardCharsets.US_ASCII))
                .position(48)
                .put(secret.getBytes(StandardCharsets.US_ASCII))
                .array();
    }

    static byte[] readFrame(InputStream input) throws IOException {
        byte[] header = input.readNBytes(16);
        if (header.length != 16) throw new EOFException("Incomplete Bambu camera header");
        var fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int size = fields.getInt();
        if (fields.getInt() != 0 || fields.getInt() != 1 || fields.getInt() != 0) {
            throw new IOException("Invalid Bambu camera header");
        }
        return JpegFrames.read(input, size);
    }

    private static FrameStream open(Connection printer) throws IOException {
        var socket = (SSLSocket) socketFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(printer.address(), 6000), 5000);
            socket.setSoTimeout(10000);
            socket.startHandshake();
            var peer = (X509Certificate) socket.getSession().getPeerCertificates()[0];
            verifySerial(peer, printer.serial());
            byte[] auth = authentication(printer.secret());
            try {
                socket.getOutputStream().write(auth);
                socket.getOutputStream().flush();
            } finally {
                Arrays.fill(auth, (byte) 0);
            }
            return new BambuCamera(socket);
        } catch (IOException | RuntimeException failure) {
            try {
                socket.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void verifySerial(X509Certificate certificate, String serial) throws IOException {
        try {
            var subject = new LdapName(certificate.getSubjectX500Principal().getName());
            if (subject.getRdns().stream()
                    .anyMatch(rdn -> rdn.getType().equalsIgnoreCase("CN") && serial.equals(rdn.getValue()))) {
                return;
            }
        } catch (javax.naming.InvalidNameException failure) {
            throw new IOException("Invalid Bambu camera certificate");
        }
        throw new IOException("Bambu camera certificate does not match the saved printer serial");
    }

    private static SSLSocketFactory socketFactory() throws IOException {
        try (var bundle = BambuCamera.class.getResourceAsStream("printer.cer")) {
            if (bundle == null) throw new IOException("Bambu printer CA bundle is missing");
            var certificates = CertificateFactory.getInstance("X.509").generateCertificates(bundle);
            var store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null);
            int index = 0;
            for (var certificate : certificates) store.setCertificateEntry("bambu-" + index++, certificate);
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            var tls = SSLContext.getInstance("TLS");
            tls.init(null, trust.getTrustManagers(), null);
            return tls.getSocketFactory();
        } catch (GeneralSecurityException failure) {
            throw new IOException("Cannot initialize Bambu camera certificate validation");
        }
    }

    private BambuCamera(SSLSocket socket) throws IOException {
        this.socket = socket;
        input = new BufferedInputStream(socket.getInputStream());
    }

    @Override
    public byte[] nextFrame() throws IOException {
        return readFrame(input);
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
