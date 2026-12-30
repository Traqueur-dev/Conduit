package fr.traqueur.conduit.core;

import fr.traqueur.conduit.compression.Compressor;
import fr.traqueur.conduit.compression.NoOpCompressor;
import fr.traqueur.conduit.security.EnvelopeSigner;
import fr.traqueur.conduit.security.EnvelopeVerifier;
import fr.traqueur.conduit.serialization.JsonSerializer;
import fr.traqueur.conduit.serialization.Serializer;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The options of a {@link Conduit}, common to {@link ConduitBuilder} and
 * {@link IdentifiedConduitBuilder}, and {@link #build()}. To accept either, take a
 * {@code ConduitOptions<?>}.
 *
 * @param <B> the concrete step, returned by each option
 */
public abstract sealed class ConduitOptions<B extends ConduitOptions<B>>
        permits ConduitBuilder, IdentifiedConduitBuilder {

    final ConduitConfig config;

    ConduitOptions(ConduitConfig config) {
        this.config = config;
    }

    abstract B self();

    /**
     * The serializer. Default: {@link JsonSerializer}.
     *
     * @param serializer the serializer
     * @return this builder
     */
    public B serializer(Serializer serializer) {
        config.serializer = serializer;
        return self();
    }

    /**
     * The compressor. Default: {@link NoOpCompressor}.
     *
     * @param compressor the compressor
     * @return this builder
     */
    public B compressor(Compressor compressor) {
        config.compressor = compressor;
        return self();
    }

    /**
     * The channel of packets without a {@link PacketMeta#channel()}. Its {@code :ack} suffix is
     * this instance's reply channel. Default: {@code conduit:packets}.
     *
     * @param defaultChannel the default channel
     * @return this builder
     */
    public B defaultChannel(String defaultChannel) {
        config.defaultChannel = defaultChannel;
        return self();
    }

    /**
     * The unique id of this instance, its unicast address. Default: a random UUID.
     *
     * @param instanceId the instance id
     * @return this builder
     */
    public B instanceId(String instanceId) {
        config.instanceId = instanceId;
        return self();
    }

    /**
     * Refuses to register a packet type without an explicit wire name
     * ({@link PacketMeta#wire()} or {@link Conduit#registerPacket(String, Class)}).
     *
     * @return this builder
     */
    public B requireWireNames() {
        config.requireWireNames = true;
        return self();
    }

    /**
     * The executor every handler is called on. Decoding stays on the transport thread. Order of
     * reception is kept when the executor runs tasks one at a time in submission order. A task
     * the executor refuses, by throwing any exception from {@code execute}, drops the packet
     * (logged, counted in {@link ConduitMetrics#rejected()}, NACKed with
     * {@link AckException.Reason#REJECTED} if it was sent to this instance with an ACK request).
     * This executor is never shut down by Conduit.
     *
     * <p>Default: a single daemon thread owned by the instance and stopped by
     * {@link Conduit#shutdown()}: handlers run one at a time in order of reception, whatever
     * the transport, and may block (even on {@code sendWithAck(...).join()}) without stalling
     * reception. On a Minecraft server, pass the main-thread executor to touch the game from
     * handlers; {@code Runnable::run} runs them on the transport thread (fastest, but a
     * blocking handler then stalls all reception).</p>
     *
     * @param handlerExecutor the executor
     * @return this builder
     */
    public B handlerExecutor(Executor handlerExecutor) {
        config.handlerExecutor = Objects.requireNonNull(handlerExecutor, "handlerExecutor");
        return self();
    }

    /**
     * Signs every outgoing envelope, ACK responses included.
     *
     * @param signer the signer
     * @return this builder
     */
    public B signer(EnvelopeSigner signer) {
        config.signer = signer;
        return self();
    }

    /**
     * Verifies every incoming envelope, ACK responses included. Once set, an envelope is
     * refused (dropped, counted, never answered) if it is unsigned, refused by the verifier,
     * dated outside {@link #maxClockSkew(Duration)}, or a replay of one already accepted.
     *
     * @param verifier the verifier
     * @return this builder
     */
    public B verifier(EnvelopeVerifier verifier) {
        config.verifier = verifier;
        return self();
    }

    /**
     * How far an envelope's timestamp may be from this instance's clock, and how long its id
     * is remembered against replay. Only applies with a {@link #verifier(EnvelopeVerifier)}.
     * Default: 30 seconds.
     *
     * @param maxClockSkew the tolerance
     * @return this builder
     */
    public B maxClockSkew(Duration maxClockSkew) {
        config.maxClockSkew = maxClockSkew;
        return self();
    }

    /**
     * The largest envelope, in bytes, this instance sends or reads: header, signature and
     * (compressed) payload. Default: {@value Conduit#DEFAULT_MAX_ENVELOPE_BYTES} (1 MiB), the
     * default limit of a NATS server.
     *
     * <p>Sending a larger packet fails the future with an {@link IllegalArgumentException} and
     * sends nothing. A larger envelope received is refused before it is decoded (dropped,
     * counted in {@link ConduitMetrics#refused()}). A reply or refusal that would be larger is
     * replaced by a {@link AckException.Reason#HANDLER_FAILED HANDLER_FAILED} answer. Give every
     * instance of a bus the same limit.</p>
     *
     * @param maxEnvelopeBytes the limit, in bytes; {@link Integer#MAX_VALUE} for none
     * @return this builder
     * @throws IllegalArgumentException if the limit is not positive
     */
    public B maxEnvelopeBytes(int maxEnvelopeBytes) {
        if (maxEnvelopeBytes <= 0) {
            throw new IllegalArgumentException("maxEnvelopeBytes must be positive: " + maxEnvelopeBytes);
        }
        config.maxEnvelopeBytes = maxEnvelopeBytes;
        return self();
    }

    /**
     * How many received packets may wait for their handler to start, on any
     * {@linkplain #handlerExecutor(Executor) handler executor}. Default:
     * {@value Conduit#DEFAULT_MAX_PENDING_HANDLERS}.
     *
     * <p>Beyond, a packet is rejected instead of queued: dropped, counted in
     * {@link ConduitMetrics#rejected()}, logged at most once a minute per sender, and answered
     * with {@link AckException.Reason#REJECTED REJECTED} if it was sent to this instance with an
     * ACK request. {@link ConduitMetrics#pendingHandlers()} gives the current number.</p>
     *
     * @param maxPendingHandlers the limit; {@link Integer#MAX_VALUE} for none
     * @return this builder
     * @throws IllegalArgumentException if the limit is not positive
     */
    public B maxPendingHandlers(int maxPendingHandlers) {
        if (maxPendingHandlers <= 0) {
            throw new IllegalArgumentException("maxPendingHandlers must be positive: " + maxPendingHandlers);
        }
        config.maxPendingHandlers = maxPendingHandlers;
        return self();
    }

    /**
     * The clock that dates envelopes and checks their timestamps. Default: system UTC.
     *
     * @param clock the clock
     * @return this builder
     */
    public B clock(Clock clock) {
        config.clock = clock;
        return self();
    }

    /**
     * Builds the instance and, unless {@link ConduitBuilder#unregistered()}, adds it to the
     * registry (as the default instance if there is none yet).
     *
     * @return the instance
     * @throws IllegalStateException if the registry name is taken
     */
    public Conduit build() {
        config.validate();
        return Conduit.create(config);
    }
}
