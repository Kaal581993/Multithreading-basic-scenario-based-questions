
/**
* Q14: ThreadPoolExecutor(4, 32, 60s, new LinkedBlockingQueue<>()) Never Scales Past 4 Threads
* Scenario: Under heavy load, CPU is 30%, latency rises dramatically, and JVisualVM shows only
* 4 worker threads even though maximumPoolSize = 32! Why?
* Root Cause: ThreadPoolExecutor only creates threads above corePoolSize
* AFTER the queue is completely full. Because new LinkedBlockingQueue<>() has
* capacity Integer.MAX_VALUE, it never fills up — so maxPoolSize = 32 is dead
* configuration and memory grows unboundedly!
* Fix: Always pass a bounded queue (new ArrayBlockingQueue<>(100)) and an explicit
* RejectedExecutionHandler (AbortPolicy / CallerRunsPolicy).
*/


// Here is the root-cause breakdown and interview-ready solution for ThreadScalingIssue.java.
// 1. Why It Never Scales Past 4 Threads
// ThreadPoolExecutor.execute() follows a strict 3-step order
// (which surprises many developers who assume it scales up to maxPoolSize first):
// Below corePoolSize (0 -> 4): Create a new thread immediately.
// Queue (workQueue.offer()): Once 4 threads exist, enqueue the task.
//  Because new LinkedBlockingQueue<>() defaults to capacity Integer.MAX_VALUE,
// offer() never fails—so tasks keep piling up in memory (spiking latency and risking OOM).
// Above corePoolSize (4 -> 32): ThreadPoolExecutor only spawns
// threads toward maximumPoolSize after the queue is completely full.
// Since the unbounded queue never fills, 32 is dead config.
//
//


import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class ThreadScalingIssue {

    public static void main(String[] args) {
        // BAD: Unbounded queue -> stays stuck at 4 threads forever, risks OOM
        // ExecutorService badPool = new ThreadPoolExecutor(
        //         4, 32, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>());

        // GOOD: Bounded queue (100) + explicit rejection policy
        // - Tasks 1..4     -> 4 core threads
        // - Tasks 5..104   -> queued in ArrayBlockingQueue(100)
        // - Tasks 105..132 -> scales up from 4 to 32 threads!
        // - Beyond 132     -> CallerRunsPolicy applies backpressure to caller
        ExecutorService goodPool = new ThreadPoolExecutor(
                4,
                32,
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(100),
                new ThreadPoolExecutor.CallerRunsPolicy() // or AbortPolicy to fail fast
        );

        try {
            for (int i = 0; i < 200; i++) {
                int taskId = i;
                goodPool.execute(() -> process(taskId));
            }
        } finally {
            goodPool.shutdown();
        }
    }

    private static void process(int taskId) {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}


//3. Likely Interview Follow-Ups
// What if I want threads to scale from 4 -> 32 before queueing 100 tasks?
// Use new SynchronousQueue<>() (zero-capacity handoff queue) with
// maxPoolSize = 32 and AbortPolicy / CallerRunsPolicy. That scales
// immediately to 32 threads on burst (unlike Executors.newCachedThreadPool(),
//  which uses Integer.MAX_VALUE max threads and can crash the JVM).
// (Frameworks like Tomcat also subclass LinkedBlockingQueue.offer() to
//  return false when poolSize < maxPoolSize so threads scale before queueing.)
// Watch out for Executors factory traps:
// Executors.newFixedThreadPool(n) and Executors.newSingleThreadExecutor()
// both use an unbounded LinkedBlockingQueue<>() internally—which is
//  why production code prefers explicit ThreadPoolExecutor with a bounded queue.
// Note on CallerRunsPolicy: It provides natural backpressure, but don’t use it if the
//  caller is an event-loop thread (e.g., Netty I/O thread) that must never block.
//  Use AbortPolicy (reject with HTTP 503/429) in non-blocking servers.
