package dev.voxelbrew.printer.bambulab;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.voxelbrew.printer.device.DeviceControls.UnconfirmedCommandException;
import dev.voxelbrew.printer.internal.JobRejectedException;
import dev.voxelbrew.printer.internal.TransportValues;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import pl.grzeslowski.jbambuapi.mqtt.*;

/** Owns JBambuAPI state for exactly one driver operation, with reconnect disabled. */
final class LibraryMqttPeer implements MqttPeer {
    private final PrinterClientConfig config;
    private final AtomicReference<Pending> pending = new AtomicReference<>();
    private PrinterClient client;

    private record Pending(String channel, String command, String sequence, CompletableFuture<Boolean> accepted) {}

    LibraryMqttPeer(Connection device) {
        config = new PrinterClientConfig(
                java.net.URI.create("ssl://" + device.address() + ":8883"),
                "voxelbrew-" + UUID.randomUUID(),
                "bblp",
                device.serial(),
                device.secret().toCharArray(),
                10,
                20,
                false);
    }

    @Override
    public void open(Consumer<byte[]> reports) throws IOException {
        try {
            client = new PrinterClient(config);
            client.subscribe((topic, bytes) -> {
                reports.accept(bytes);
                receiveAcknowledgment(bytes);
            });
            client.connect();
            client.getChannel().sendCommand(PrinterClient.Channel.PushingCommand.defaultPushingCommand());
        } catch (Exception failure) {
            try {
                close();
            } catch (RuntimeException cleanupFailure) {
                if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
            }
            throw new IOException("Cannot connect to Bambu device; check host, serial and LAN access code", failure);
        }
    }

    @Override
    public boolean connected() {
        return client != null && client.isConnected();
    }

    @Override
    public void submit(JsonObject command) throws IOException {
        publish("print", command, sequence -> {});
    }

    @Override
    public void control(String channel, JsonObject command) throws IOException {
        var accepted = new CompletableFuture<Boolean>();
        try {
            publish(
                    channel,
                    command,
                    sequence -> pending.set(
                            new Pending(channel, TransportValues.string(command.get("command")), sequence, accepted)));
            if (!accepted.get(6, TimeUnit.SECONDS)) {
                throw new JobRejectedException("Printer rejected the command; check LAN / Developer Mode");
            }
        } catch (JobRejectedException failure) {
            throw failure;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new UnconfirmedCommandException();
        } catch (ExecutionException | TimeoutException | IOException failure) {
            throw new UnconfirmedCommandException();
        } finally {
            pending.set(null);
        }
    }

    private void receiveAcknowledgment(byte[] bytes) {
        Pending expected = pending.get();
        if (expected == null) return;
        try {
            var root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            var response = TransportValues.object(root.get(expected.channel()));
            if (!expected.command().equals(TransportValues.string(response.get("command")))
                    || !expected.sequence().equals(TransportValues.string(response.get("sequence_id")))) return;
            String result = TransportValues.string(response.get("result"));
            if ("success".equalsIgnoreCase(result)) {
                expected.accepted().complete(true);
            } else if (!result.isBlank()) {
                expected.accepted().complete(false);
            }
        } catch (com.google.gson.JsonParseException | IllegalStateException ignored) {
            // Only a matching command response can acknowledge a command.
        }
    }

    private void publish(String channel, JsonObject command, Consumer<String> sequenceAssigned) throws IOException {
        try {
            client.getChannel().sendCommand(new PrinterClient.Channel.RawStringCommand() {
                @Override
                public String topic() {
                    return "device/" + config.serial() + "/request";
                }

                @Override
                public String buildRawStringCommand(long sequence) {
                    String id = Long.toString(sequence);
                    sequenceAssigned.accept(id);
                    var payload = command.deepCopy();
                    payload.addProperty("sequence_id", id);
                    var root = new JsonObject();
                    root.add(channel, payload);
                    return root.toString();
                }
            });
        } catch (RuntimeException failure) {
            throw new IOException("Bambu submission connection failed", failure);
        }
    }

    @Override
    public void close() {
        try {
            if (client != null) {
                client.close();
                client = null;
            }
        } finally {
            config.close();
        }
    }
}
