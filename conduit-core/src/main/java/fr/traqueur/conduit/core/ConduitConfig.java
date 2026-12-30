package fr.traqueur.conduit.core;

import fr.traqueur.conduit.compression.Compressor;
import fr.traqueur.conduit.compression.NoOpCompressor;
import fr.traqueur.conduit.security.EnvelopeSigner;
import fr.traqueur.conduit.security.EnvelopeVerifier;
import fr.traqueur.conduit.serialization.JsonSerializer;
import fr.traqueur.conduit.serialization.Serializer;
import fr.traqueur.conduit.transport.Transport;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/** What the steps of the builder fill in, shared by all of them. */
final class ConduitConfig {
    final Transport transport;
    Serializer serializer = new JsonSerializer();
    Compressor compressor = new NoOpCompressor();
    String defaultChannel = "conduit:packets";
    String instanceId = UUID.randomUUID().toString();
    String name;
    boolean unregistered;
    boolean requireWireNames;
    Executor handlerExecutor;
    EnvelopeSigner signer;
    EnvelopeVerifier verifier;
    Duration maxClockSkew = Duration.ofSeconds(30);
    Clock clock = Clock.systemUTC();
    int maxEnvelopeBytes = Conduit.DEFAULT_MAX_ENVELOPE_BYTES;
    int maxPendingHandlers = Conduit.DEFAULT_MAX_PENDING_HANDLERS;

    ConduitConfig(Transport transport) {
        this.transport = transport;
    }

    /** Checks what the options accept without looking at it. */
    void validate() {
        Objects.requireNonNull(serializer, "serializer");
        Objects.requireNonNull(compressor, "compressor");
        Objects.requireNonNull(defaultChannel, "defaultChannel");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(clock, "clock");
        if (maxClockSkew == null || maxClockSkew.isNegative() || maxClockSkew.isZero()) {
            throw new IllegalArgumentException("maxClockSkew must be positive");
        }
    }
}
