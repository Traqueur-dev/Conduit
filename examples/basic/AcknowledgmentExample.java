package examples.basic;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.AckException;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.AcknowledgeablePacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.concurrent.CompletionException;

/**
 * Typed replies: the sender of an AcknowledgeablePacket&lt;R&gt; gets back an R, or the reason
 * the receiver refused.
 */
public class AcknowledgmentExample {

    // The reply to a TaskPacket is a String
    public record TaskPacket(String taskId, String taskType) implements AcknowledgeablePacket<String> {}

    public static void main(String[] args) throws Exception {
        Conduit sender = setupConduit("sender");
        Conduit worker = setupConduit("worker");
        try {
            sender.registerPacket(TaskPacket.class);
            worker.registerPacket(TaskPacket.class);

            worker.registerHandler(TaskPacket.class, (packet, reply) -> {
                System.out.println("Worker processing " + packet.taskId());
                if (packet.taskType().isBlank()) {
                    // The sender sees this reason: never put an internal error message in it
                    reply.fail("task type missing");
                    return;
                }
                reply.ok("Task " + packet.taskId() + " (" + packet.taskType() + ") done");
            });

            sender.start();
            worker.start();

            // A reply...
            String result = sender.sendWithAck(new TaskPacket("task-123", "data-processing"), Duration.ofSeconds(10)).join();
            System.out.println("Reply: " + result);
            Check.that(result.equals("Task task-123 (data-processing) done"), "the worker's reply, got " + result);

            // ...or a refusal, as an AckException with its reason
            try {
                sender.sendWithAck(new TaskPacket("task-124", ""), Duration.ofSeconds(10)).join();
                throw new IllegalStateException("Expected the worker to refuse task-124");
            } catch (CompletionException e) {
                AckException refusal = (AckException) e.getCause();
                System.out.println(refusal.getMessage());
                Check.that(refusal.reason() == AckException.Reason.REFUSED, "REFUSED, got " + refusal.reason());
                Check.that("task type missing".equals(refusal.refusal()), "the worker's reason, got " + refusal.refusal());
            }
        } finally {
            sender.shutdown();
            worker.shutdown();
        }
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
