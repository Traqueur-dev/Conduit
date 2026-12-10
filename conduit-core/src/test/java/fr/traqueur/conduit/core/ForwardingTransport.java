package fr.traqueur.conduit.core;

import fr.traqueur.conduit.transport.Transport;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/** A transport that forwards to another, with failures a test can switch on. */
class ForwardingTransport implements Transport {

    private final Transport delegate;
    /** The next subscriptions fail, as during a reconnection. */
    final AtomicInteger failNextSubscriptions = new AtomicInteger();
    /** close() leaves the subscriptions in place: messages in flight keep arriving. */
    volatile boolean keepDeliveringAfterClose;

    ForwardingTransport(Transport delegate) {
        this.delegate = delegate;
    }

    private CompletableFuture<Void> maybeFail(java.util.function.Supplier<CompletableFuture<Void>> call) {
        if (failNextSubscriptions.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            return CompletableFuture.failedFuture(new IllegalStateException("simulated subscription failure"));
        }
        return call.get();
    }

    @Override public void connect() throws Exception { delegate.connect(); }
    @Override public CompletableFuture<Void> broadcast(String channel, byte[] data) { return delegate.broadcast(channel, data); }
    @Override public CompletableFuture<Void> sendTo(String channel, String targetId, byte[] data) { return delegate.sendTo(channel, targetId, data); }
    @Override public CompletableFuture<Void> subscribe(String channel, BiConsumer<String, byte[]> handler) {
        return maybeFail(() -> delegate.subscribe(channel, handler));
    }
    @Override public CompletableFuture<Void> subscribeUnicast(String channel, String instanceId, BiConsumer<String, byte[]> handler) {
        return maybeFail(() -> delegate.subscribeUnicast(channel, instanceId, handler));
    }
    @Override public CompletableFuture<Void> unsubscribe(String channel) { return delegate.unsubscribe(channel); }
    @Override public CompletableFuture<Void> unsubscribeUnicast(String channel, String instanceId) { return delegate.unsubscribeUnicast(channel, instanceId); }
    @Override public boolean isConnected() { return delegate.isConnected(); }
    @Override public String channelPrefix() { return delegate.channelPrefix(); }
    @Override public String getType() { return "forwarding:" + delegate.getType(); }
    @Override public void close() throws Exception {
        if (!keepDeliveringAfterClose) {
            delegate.close();
        }
    }
}
