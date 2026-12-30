package examples.advanced;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.core.PacketMeta;
import fr.traqueur.conduit.packet.BroadcastPacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Publish/subscribe: services subscribe to the events they care about. An instance subscribes to
 * the channel of every type it registers, so a service registers only the types it handles.
 */
public class PubSubPatternExample {

    @PacketMeta(channel = "orders")
    public record OrderCreatedEvent(String orderId, double amount, Instant timestamp) implements BroadcastPacket {}

    @PacketMeta(channel = "orders")
    public record OrderShippedEvent(String orderId, String trackingNumber, Instant timestamp) implements BroadcastPacket {}

    @PacketMeta(channel = "inventory")
    public record InventoryUpdatedEvent(String productId, int quantity, Instant timestamp) implements BroadcastPacket {}

    @PacketMeta(channel = "notifications")
    public record NotificationEvent(String userId, String message, Instant timestamp) implements BroadcastPacket {}

    public static void main(String[] args) throws Exception {
        Conduit publisher = setupConduit("publisher");
        Conduit orderProcessor = setupConduit("order-processor");
        Conduit inventoryManager = setupConduit("inventory-manager");
        Conduit notificationService = setupConduit("notification-service");
        Conduit analyticsService = setupConduit("analytics-service");
        List<Conduit> services = List.of(publisher, orderProcessor, inventoryManager, notificationService, analyticsService);
        try {
            // The publisher sends every type
            publisher.registerPacket(OrderCreatedEvent.class);
            publisher.registerPacket(OrderShippedEvent.class);
            publisher.registerPacket(InventoryUpdatedEvent.class);
            publisher.registerPacket(NotificationEvent.class);

            // Order processor: order events only (channel "orders")
            CountDownLatch orders = new CountDownLatch(3);
            orderProcessor.registerPacket(OrderCreatedEvent.class);
            orderProcessor.registerPacket(OrderShippedEvent.class);
            orderProcessor.registerHandler(OrderCreatedEvent.class, e -> log(orders, "[Orders] New order " + e.orderId() + " ($" + e.amount() + ")"));
            orderProcessor.registerHandler(OrderShippedEvent.class, e -> log(orders, "[Orders] Shipped " + e.orderId() + " (" + e.trackingNumber() + ")"));

            // Inventory manager: inventory events only (channel "inventory")
            CountDownLatch stock = new CountDownLatch(2);
            inventoryManager.registerPacket(InventoryUpdatedEvent.class);
            inventoryManager.registerHandler(InventoryUpdatedEvent.class, e -> log(stock, "[Inventory] " + e.productId() + " = " + e.quantity()));

            // Notification service: notifications only (channel "notifications")
            CountDownLatch notifications = new CountDownLatch(2);
            notificationService.registerPacket(NotificationEvent.class);
            notificationService.registerHandler(NotificationEvent.class, e -> log(notifications, "[Notifications] To " + e.userId() + ": " + e.message()));

            // Analytics: everything
            CountDownLatch analytics = new CountDownLatch(7);
            analyticsService.registerPacket(OrderCreatedEvent.class);
            analyticsService.registerPacket(OrderShippedEvent.class);
            analyticsService.registerPacket(InventoryUpdatedEvent.class);
            analyticsService.registerPacket(NotificationEvent.class);
            analyticsService.registerHandler(OrderCreatedEvent.class, e -> log(analytics, "[Analytics] order created"));
            analyticsService.registerHandler(OrderShippedEvent.class, e -> log(analytics, "[Analytics] order shipped"));
            analyticsService.registerHandler(InventoryUpdatedEvent.class, e -> log(analytics, "[Analytics] stock updated"));
            analyticsService.registerHandler(NotificationEvent.class, e -> log(analytics, "[Analytics] notification sent"));

            for (Conduit service : services) {
                service.start();
            }

            publisher.send(new OrderCreatedEvent("ORD-001", 149.99, Instant.now())).join();
            publisher.send(new InventoryUpdatedEvent("PROD-123", 45, Instant.now())).join();
            publisher.send(new NotificationEvent("user-456", "Order ORD-001 confirmed", Instant.now())).join();
            publisher.send(new OrderShippedEvent("ORD-001", "TRACK-XYZ789", Instant.now())).join();
            publisher.send(new NotificationEvent("user-456", "Order ORD-001 shipped", Instant.now())).join();
            publisher.send(new InventoryUpdatedEvent("PROD-789", 12, Instant.now())).join();
            publisher.send(new OrderCreatedEvent("ORD-002", 79.99, Instant.now())).join();

            Check.await(orders, "3 order events at the order processor");
            Check.await(stock, "2 inventory events at the inventory manager");
            Check.await(notifications, "2 notifications at the notification service");
            Check.await(analytics, "all 7 events at analytics");
        } finally {
            services.forEach(Conduit::shutdown);
        }
    }

    private static void log(CountDownLatch latch, String line) {
        System.out.println(line);
        latch.countDown();
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
