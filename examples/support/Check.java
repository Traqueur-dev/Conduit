package examples.support;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** What every example checks before it says it worked: it fails loudly otherwise. */
public final class Check {

    private Check() {}

    /** Waits until the latch reaches zero, or fails with what was expected. */
    public static void await(CountDownLatch latch, String expected) throws InterruptedException {
        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for: " + expected);
        }
    }

    /** Waits a moment, and fails if the latch counted anything meanwhile. */
    public static void nothingArrives(CountDownLatch latch, Duration wait, String unexpected) throws InterruptedException {
        long before = latch.getCount();
        Thread.sleep(wait.toMillis());
        if (latch.getCount() != before) {
            throw new IllegalStateException("Unexpected: " + unexpected);
        }
    }

    public static void that(boolean condition, String expected) {
        if (!condition) {
            throw new IllegalStateException("Expected: " + expected);
        }
    }
}
