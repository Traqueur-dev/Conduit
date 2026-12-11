package examples.basic;

import fr.traqueur.conduit.core.AckException;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.redis.RedisConfig;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Acknowledgment example.
 * Shows how to send a packet and wait for the receiver's typed reply.
 */
public class AcknowledgmentExample {

    // Packet whose sender waits for a reply: here, a String
    public record TaskPacket(String taskId, String taskType) implements AcknowledgeablePacket<String> {}

    public static void main(String[] args) throws Exception {
        // Setup sender and receiver
        Conduit sender = setupConduit("sender");
        Conduit worker = setupConduit("worker");

        // Register packet type
        sender.registerPacket(TaskPacket.class);
        worker.registerPacket(TaskPacket.class);

        // Register handler on worker that processes the task and replies
        worker.registerHandler(TaskPacket.class, (packet, reply) -> {
            System.out.println("Worker processing task: " + packet.taskId());

            try {
                // Simulate task processing
                Thread.sleep(1000);
                String taskResult = processTask(packet);

                // Reply with the result
                reply.ok(taskResult);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // Refuse with a reason the sender may see (never an internal error message)
                reply.fail("worker interrupted");
            }
        });

        // Start both instances
        sender.start();
        worker.start();

        Thread.sleep(2000);

        // Send the task and wait for the reply
        System.out.println("Sending task and waiting for the reply...");
        TaskPacket task = new TaskPacket("task-123", "data-processing");

        CompletableFuture<String> replyFuture = task.sendWithAck(Duration.ofSeconds(10));

        try {
            System.out.println("Task completed: " + replyFuture.get());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AckException failure) {
                System.err.println("Task failed: " + failure.getMessage());
            } else {
                System.err.println("No reply: " + e.getCause());
            }
        }

        // Cleanup
        sender.shutdown();
        worker.shutdown();
    }

    private static String processTask(TaskPacket task) throws InterruptedException {
        // Simulate task processing
        System.out.println("Processing " + task.taskType() + " task...");
        Thread.sleep(500);
        return "Task " + task.taskId() + " completed successfully";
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
