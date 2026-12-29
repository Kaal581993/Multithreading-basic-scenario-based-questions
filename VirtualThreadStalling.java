/**
* After migrating a Java 21 REST service to Virtual Threads,
* latency spikes whenever JDBC/HTTP calls run inside a legacy
* synchronized helper method. CPU usage drops even though
* thousands of virtual threads are waiting. Why?
*/


import java.util.concurrent.locks.ReentrantLock;

public class LegacyHelper {

    private final ReentrantLock lock = new ReentrantLock();

    // BAD in Java 21: pins the carrier thread during blocking JDBC/HTTP I/O
    public synchronized String fetchWithSynchronized() {
        return callJdbcOrHttp(); // blocks carrier thread!
    }

    // GOOD (drop-in): ReentrantLock lets the JVM unmount the virtual thread
    public String fetchWithLock() {
        lock.lock();
        try {
            return callJdbcOrHttp(); // carrier thread is freed while waiting on I/O
        } finally {
            lock.unlock();
        }
    }

    // BEST: Don't hold any lock across network/DB I/O if not required
    public String fetchWithoutHoldingLockAcrossIo() {
        String requestData;
        lock.lock();
        try {
            requestData = prepareSharedState(); // fast in-memory critical section only
        } finally {
            lock.unlock();
        }
        return callJdbcOrHttp(requestData); // unmounts cleanly, no lock contention
    }
}
