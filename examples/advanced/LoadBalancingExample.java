package examples.advanced;

import examples.support.Brokers;
import examples.support.Check;
import fr.traqueur.conduit.core.Conduit;
import fr.traqueur.conduit.packet.TargetableAcknowledgeablePacket;
import fr.traqueur.conduit.redis.RedisTransport;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Spreading work: the coordinator picks a worker for each task (round-robin here) and sends it
 * there with sendWithAck(packet, workerId, timeout); the worker's reply is the task's result.
 *
 * <p>The workers handle their tasks in parallel: each instance runs its handlers on its own thread.</p>
 */
public class LoadBalancingExample {

    // Sent to one worker, which replies with a String
    public record WorkTaskPacket(int taskId, String workload) implements TargetableAcknowledgeablePacket<String> {}

    public static void main(String[] args) throws Exception {
        List<String> workerIds = List.of("worker-1", "worker-2", "worker-3");
        List<Conduit> instances = new ArrayList<>();
        try {
            for (String workerId : workerIds) {
                Conduit worker = setupConduit(workerId);
                instances.add(worker);
                worker.registerPacket(WorkTaskPacket.class);
                worker.registerHandler(WorkTaskPacket.class, (task, reply) -> {
                    System.out.println(workerId + " processing task " + task.taskId());
                    reply.ok("task " + task.taskId() + " done by " + workerId);
                });
                worker.start();
            }

            Conduit coordinator = setupConduit("coordinator");
            instances.add(coordinator);
            coordinator.registerPacket(WorkTaskPacket.class);
            coordinator.start();

            List<CompletableFuture<String>> results = new ArrayList<>();
            for (int taskId = 1; taskId <= 9; taskId++) {
                String worker = workerIds.get(taskId % workerIds.size());
                results.add(coordinator.sendWithAck(new WorkTaskPacket(taskId, "workload " + taskId), worker, Duration.ofSeconds(10)));
            }

            for (int i = 0; i < results.size(); i++) {
                int taskId = i + 1;
                String result = results.get(i).join();
                System.out.println("✓ " + result);
                String expected = "task " + taskId + " done by " + workerIds.get(taskId % workerIds.size());
                Check.that(result.equals(expected), expected + ", got " + result);
            }
        } finally {
            instances.forEach(Conduit::shutdown);
        }
    }

    private static Conduit setupConduit(String instanceId) {
        return Conduit.builder()
                .transport(new RedisTransport(Brokers.redis()))
                .instanceId(instanceId)
                .build();
    }
}
