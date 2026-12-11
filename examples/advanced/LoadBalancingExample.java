package examples.advanced;

import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Load balancing example.
 * Demonstrates distributing work across multiple worker instances.
 */
public class LoadBalancingExample {

    public record WorkTaskPacket(int taskId, String workload) implements TargetableAcknowledgeablePacket<String> {}

    private static final AtomicInteger taskCounter = new AtomicInteger(0);

    public static void main(String[] args) throws Exception {
        System.out.println("Load Balancing Example\n");

        // Create coordinator
        Conduit coordinator = setupConduit("coordinator");

        // Create 3 worker instances
        List<Conduit> workers = new ArrayList<>();
        List<String> workerIds = List.of("worker-1", "worker-2", "worker-3");

        for (String workerId : workerIds) {
            Conduit worker = setupConduit(workerId);
            workers.add(worker);

            // Register packet and handler
            worker.registerPacket(WorkTaskPacket.class);
            worker.registerHandler(WorkTaskPacket.class, (packet, reply) -> {
                try {
                    // Simulate work processing
                    System.out.println(workerId + " processing task " + packet.taskId());
                    Thread.sleep(500 + new Random().nextInt(1000));

                    reply.ok("Task " + packet.taskId() + " completed by " + workerId);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    reply.fail("worker interrupted");
                }
            });

            worker.start();
        }

        // Setup coordinator
        coordinator.registerPacket(WorkTaskPacket.class);
        coordinator.start();

        Thread.sleep(2000);

        // Distribute 10 tasks across workers using round-robin
        System.out.println("Distributing 10 tasks across " + workers.size() + " workers...\n");

        List<CompletableFuture<String>> futures = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            int taskId = taskCounter.incrementAndGet();
            String targetWorker = workerIds.get(i % workerIds.size());

            System.out.println("Assigning task " + taskId + " to " + targetWorker);

            WorkTaskPacket task = new WorkTaskPacket(taskId, "Sample workload " + taskId);
            CompletableFuture<String> future = task.sendWithAck(targetWorker, Duration.ofSeconds(10));

            futures.add(future);
        }

        // Wait for all tasks to complete
        System.out.println("\nWaiting for all tasks to complete...\n");

        // Print results
        int successCount = 0;
        for (CompletableFuture<String> future : futures) {
            try {
                System.out.println("✓ " + future.join());
                successCount++;
            } catch (CompletionException e) {
                System.out.println("✗ Failed: " + e.getCause().getMessage());
            }
        }

        System.out.println("\nCompleted " + successCount + "/" + futures.size() + " tasks successfully");

        // Cleanup
        coordinator.shutdown();
        workers.forEach(Conduit::shutdown);
    }

    private static Conduit setupConduit(String instanceId) {
        RedisConfig config = RedisConfig.localhost();
        RedisTransport transport = new RedisTransport(config);

        return Conduit.builder()
                .transport(transport)
                .instanceId(instanceId)
                .build();
    }
}
