

/**
* Scenario: A monolithic API stores tenantId in a ThreadLocal<String>.
* Weekly Old Gen heap growth ends in OOM, and occasionally logs show the wrong tenant. Why?
* Root Cause: Pooled worker threads live forever.
* ThreadLocalMap stores keys as weak refs but values as strong refs.
* Forgetting remove() pins values in Old Gen AND leaves the prior request’s tenant
* attached to the thread.
*/


import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ThreadLocalLeak {

    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();

    public static void main(String[] args) {
        ExecutorService pool = Executors.newFixedThreadPool(2);

        // BAD: exception or early return skips cleanup -> wrong tenant + Old Gen retention
        pool.submit(() -> {
            TENANT.set("tenant-A");
            log("Processing"); // "tenant-A" remains attached to this pooled thread!
        });

        // GOOD: always clean up in finally using remove()
        pool.submit(() -> handleRequest("tenant-B"));

        pool.shutdown();
    }

    public static void handleRequest(String tenantId) {
        TENANT.set(tenantId);
        try {
            log("Handling request");
            // business logic...
        } finally {
            TENANT.remove(); // removes the entire Entry from ThreadLocalMap (don't use set(null))
        }
    }

    // Optional cleaner pattern: AutoCloseable for try-with-resources
    public static AutoCloseable withTenant(String tenantId) {
        TENANT.set(tenantId);
        return TENANT::remove;
    }

    private static void log(String msg) {
        System.out.println(
            Thread.currentThread().getName() + " [" + TENANT.get() + "] " + msg);
    }
}
