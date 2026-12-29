/**Q9: Semaphore(3) Gradually Lets 10+ Threads Enter Simultaneously
Scenario: Code writes:
try {
    sem.acquire();
    callApi();
} finally {
    sem.release(); // BUG!
}
After hours of cancellations/interrupts, monitoring shows 11 concurrent API calls
despite new Semaphore(3)! Why?
Root Cause: If sem.acquire() throws InterruptedException inside the try block,
finally { sem.release(); } still executes, minting a phantom extra permit!
Semaphore has no upper cap on permits.
Fix: Call sem.acquire() before the try block (or guard tryAcquire() with
if (acquired) { try { ... } finally { sem.release(); } }).

*/

//Why Semaphore(3) Leaks Up to 11+ Concurrent Calls Semaphore does not track ownership
// or a max cap: new Semaphore(3) only sets the initial permit count to 3.
// Calling sem.release() unconditionally increments the permit count (permits++),
//  even if that thread never acquired a permit.
// acquire() inside try: When a request is cancelled/timed out
// (e.g., client disconnect or Future.cancel(true)),
// sem.acquire() throws InterruptedException without acquiring a permit—yet
//  the finally block still runs sem.release(), creating a phantom permit (3 -> 4 -> ... -> 11).
//
// The Fixes (Interview Code Example)
// Fix 1 (Blocking acquire): Put sem.acquire() before the try block so finally only runs
// if acquire() succeeded.
// Fix 2 (Timeout / APIs — recommended): Use if (sem.tryAcquire(timeout, unit))
// and put the try / finally { sem.release(); } inside the if block.
//

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public class RogueSemaphores {

    public static void main(String[] args) throws InterruptedException {
        demonstrateBug();
        demonstrateFix();
    }

    // FIX 1: Call acquire() BEFORE try
    public static void safeBlockingCall(Semaphore sem) throws InterruptedException {
        sem.acquire(); // if interrupted here, finally does NOT run
        try {
            callApi();
        } finally {
            sem.release();
        }
    }

    // FIX 2: Guard tryAcquire() so release() only runs when acquired == true
    public static void safeTimedCall(Semaphore sem) throws InterruptedException {
        if (!sem.tryAcquire(200, TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("API concurrency limit reached");
        }
        try {
            callApi();
        } finally {
            sem.release();
        }
    }

    private static void demonstrateBug() throws InterruptedException {
        Semaphore sem = new Semaphore(1);
        sem.acquire(); // hold the only permit

        Thread t = new Thread(() -> {
            try {
                sem.acquire(); // interrupted before acquiring!
                callApi();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                sem.release(); // BUG: mints a phantom permit!
            }
        });

        t.start();
        Thread.sleep(50);
        t.interrupt();
        t.join();

        sem.release(); // original holder releases -> now 2 permits exist!
        System.out.println("Buggy permits (expected 1): " + sem.availablePermits());
    }

    private static void demonstrateFix() throws InterruptedException {
        Semaphore sem = new Semaphore(1);
        sem.acquire();

        Thread t = new Thread(() -> {
            try {
                safeBlockingCall(sem);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        t.start();
        Thread.sleep(50);
        t.interrupt();
        t.join();

        sem.release(); // original holder releases -> stays 1 permit!
        System.out.println("Fixed permits (expected 1): " + sem.availablePermits());
    }

    private static void callApi() {
        // simulated external API call
    }
}
