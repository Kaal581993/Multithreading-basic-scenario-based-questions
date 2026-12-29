# Java Concurrency & JVM Troubleshooting Playbook

Visual guide to 13 real-world Java concurrency, Virtual Thread, memory, and thread-pool failure scenarios—each with **Mermaid diagrams**, **step-by-step thread execution flows**, **root causes**, and **fixes**.

---

## Scenario Index

| # | Scenario | Key Concept | Source File |
|---|----------|-------------|-------------|
| 1 | CPU-Bound Pool Oversizing (`8` -> `500` threads) | Core saturation, `-Xss` stack RAM, cache thrashing | [`Cpu_Bound_Pool.java`](./Cpu_Bound_Pool.java) |
| 2 | Raising `-Xmx` Makes Native Thread OOM Worse | Heap vs. off-heap native thread stacks in containers | [`JavaHeapCase.java`](./JavaHeapCase.java) |
| 3 | Virtual Threads Stall on `synchronized` + I/O | Carrier thread pinning (Java 21) vs. `ReentrantLock` | [`VirtualThreadStalling.java`](./VirtualThreadStalling.java) |
| 4 | Virtual Threads Crash PostgreSQL (`10,000` -> `100` max) | Missing bulkhead (`Semaphore`) & bounded DB pool | [`VirtualThreadsCrashPostgreSQL.java`](./VirtualThreadsCrashPostgreSQL.java) |
| 5 | `Thread.State.RUNNING` & Skipped Daemon `finally` | `RUNNABLE` state & abrupt JVM daemon shutdown | [`Monitoring.java`](./Monitoring.java) |
| 6 | Locking on `String` or Boxed `Integer` | String Pool & `IntegerCache` (`-128..127`) lock sharing | [`LockingStringBoxedIntegers.java`](./LockingStringBoxedIntegers.java) |
| 7 | Lock-Free Stack Corruption (ABA Problem) | CAS identity blindness & `AtomicStampedReference` | [`Concurrent_State_Mutation.java`](./Concurrent_State_Mutation.java) |
| 8 | `Semaphore(3)` Leaks to 11+ Concurrent Calls | `acquire()` inside `try` + `finally { release() }` | [`RogueSemaphores.java`](./RogueSemaphores.java) |
| 9 | `ThreadLocal` Old Gen OOM & Wrong Tenant Logs | Pooled threads + strong value refs without `remove()` | [`ThreadLocalLeak.java`](./ThreadLocalLeak.java) |
| 10 | `StampedLock` Self-Deadlock on Nested Call | Non-reentrant write lock & unlocked helper refactor | [`DeadlockOnNestedMethod.java`](./DeadlockOnNestedMethod.java) |
| 11 | `EventBus.publish()` Deadlocks with `unsubscribe()` | Alien method inside lock (AB-BA) & Open Call snapshot | [`HiddenDeadloack.java`](./HiddenDeadloack.java) |
| 12 | `ConcurrentHashMap.computeIfAbsent()` Stalls / Throws | Exclusive bin lock & `CompletableFuture` coalescing | [`ConcurrentHashMapStalling.java`](./ConcurrentHashMapStalling.java) |
| 13 | `ThreadPoolExecutor(4, 32, ...)` Stuck at 4 Threads | Queue-first execution & unbounded `LinkedBlockingQueue` | [`ThreadScalingIssue.java`](./ThreadScalingIssue.java) |

*(Also in repo: [`ImageCompressionThread.java`](./ImageCompressionThread.java), a minimal `Runnable` scratch class.)*

---

## 1. CPU-Bound Pool Oversizing (`8` -> `500` Threads)

> **File:** [`Cpu_Bound_Pool.java`](./Cpu_Bound_Pool.java)  
> **Symptom:** On an 8-core server, image compression takes 12s with 8 threads. Raising the pool to 500 threads slows it to 29s and burns ~500 MB extra RAM.

### Visual Flow

```mermaid
flowchart LR
    subgraph Good["8 Threads on 8 Cores (12s)"]
        direction TB
        G1["8 Worker Threads (~8 MB -Xss stacks)"] --> G2["1-to-1 Mapping on 8 CPU Cores"]
        G2 --> G3["Hot L1/L2 Caches & Minimal Switching"]
    end

    subgraph Bad["500 Threads on 8 Cores (29s, +500 MB RAM)"]
        direction TB
        B1["500 Platform Threads (~500 MB -Xss stacks + 500 buffers)"] --> B2["OS Scheduler Time-Slices 500 -> 8 Cores"]
        B2 --> B3["Context Switching + L1/L2/L3 Cache Thrashing + GC Stalls"]
    end
```

### Thread Execution Flow
1. **8-thread pool:** All 8 CPU cores run 1 dedicated thread each at ~100% utilization. Data stays hot in per-core L1/L2 caches; `12s` is the hardware compute floor.
2. **500-thread pool:** Each platform thread reserves a native stack (`-Xss`, typically **1 MB** on 64-bit Linux -> **~500 MB**), plus up to 500 image buffers sit in heap concurrently.
3. Because there are still only **8 physical/logical cores**, the OS constantly preempts and context-switches 500 runnable threads, evicting CPU caches and increasing GC pauses—turning `12s` into `29s`.

**Fix:** Size CPU-bound pools to `Runtime.getRuntime().availableProcessors()` (or `cores + 1`) with a bounded `ArrayBlockingQueue` and `CallerRunsPolicy`.

---

## 2. Raising `-Xmx` Makes Native Thread OOM Worse

> **File:** [`JavaHeapCase.java`](./JavaHeapCase.java)  
> **Symptom:** Inside an 8 GB container running 1,500 platform threads, JVM crashes with `OutOfMemoryError: unable to create native thread`. Bumping `-Xmx` from `4g` to `7g` makes it crash even faster.

### Visual Flow

```mermaid
flowchart LR
    subgraph Before["8 GB Container with -Xmx4g"]
        direction TB
        H1["JVM Heap (-Xmx): 4.0 GB"]
        N1["Remaining Non-Heap Budget: 4.0 GB"]
        N1 --> S1["1,500 Thread Stacks (~1.5 GB) + Metaspace + OS"]
    end

    subgraph After["8 GB Container with -Xmx7g (Crashes Faster!)"]
        direction TB
        H2["JVM Heap (-Xmx): 7.0 GB"]
        N2["Remaining Non-Heap Budget: ~1.0 GB"]
        N2 --> S2["1,500 Thread Stacks Need ~1.5 GB -> Native OOM!"]
    end
```

### Thread Execution Flow
1. Java **heap** (`-Xmx`) does **not** hold native thread stacks (`-Xss`), Metaspace, JIT code cache, or direct buffers—those live in **off-heap native memory**.
2. 1,500 platform threads $\times$ ~1 MB stack = **~1.5 GB** of native memory outside `-Xmx`.
3. Increasing `-Xmx` from `4g` to `7g` inside an `8 GB` container shrinks the remaining native/OS headroom from `4 GB` down to `~1 GB`, so the JVM runs out of native memory to spawn threads **even earlier**.

**Fix:** Reduce thread count (or migrate I/O workloads to **Virtual Threads**), lower `-Xss` (e.g., `-Xss256k` / `-Xss512k` if deep recursion isn't needed), and keep `-Xmx` sized with ample off-heap headroom (typically 50–70% of container memory).

---

## 3. Virtual Threads Stall on `synchronized` + Blocking I/O (Java 21)

> **File:** [`VirtualThreadStalling.java`](./VirtualThreadStalling.java)  
> **Symptom:** Latency spikes and CPU drops to near-zero whenever thousands of Java 21 virtual threads run JDBC/HTTP calls inside a `synchronized` helper.

### Visual Flow

```mermaid
sequenceDiagram
    participant VT1 as "Virtual Thread 1..8"
    participant CT as "Carrier Threads - 8 OS Cores"
    participant VT9 as "Virtual Threads 9..5000"
    participant DB as "JDBC / HTTP IO"

    Note over VT1,CT: Java 21: entering synchronized PINS VT to its Carrier Thread
    VT1->>CT: Enter synchronized helper()
    VT1->>DB: Blocking JDBC/HTTP call (2s)
    Note over CT: Cannot unmount! All 8 Carrier Threads sit idle in I/O wait
    VT9-->>CT: Waiting in ForkJoinPool queue (CPU drops to ~0%)
    DB-->>VT1: I/O completes
    VT1->>CT: Exit synchronized -> Carrier Thread finally freed
```

### Thread Execution Flow
1. Virtual threads are multiplexed onto a small `ForkJoinPool` of OS **carrier threads** (default = CPU core count, e.g. 8).
2. Normally, blocking I/O **unmounts** the virtual thread so the carrier thread can run other virtual threads.
3. In **Java 21** (prior to Java 24 JEP 491), entering a `synchronized` method/block **pins** the virtual thread to its carrier thread.
4. Once 8 virtual threads block on JDBC/HTTP inside `synchronized`, **all 8 carrier threads sit idle** waiting on I/O. CPU drops to near-zero while thousands of runnable virtual threads starve in the queue.

**Fix:** Replace `synchronized` with `ReentrantLock` (so the virtual thread unmounts cleanly when blocking), and ideally move slow JDBC/HTTP calls outside the lock completely.

---

## 4. Virtual Threads Crash PostgreSQL (`10,000` Concurrent Requests)

> **File:** [`VirtualThreadsCrashPostgreSQL.java`](./VirtualThreadsCrashPostgreSQL.java)  
> **Symptom:** Replacing a 50-thread Tomcat pool with `Executors.newVirtualThreadPerTaskExecutor()` handles 10,000 concurrent requests in the JVM—and immediately overwhelms PostgreSQL (`max_connections = 100`).

### Visual Flow

```mermaid
flowchart TD
    R["10,000 Incoming HTTP Requests (Virtual Threads)"] --> S{"Semaphore(50) Bulkhead"}
    S -->|"Permit acquired (<= 50)"| P["Bounded DB Pool (e.g. HikariCP)"]
    P --> DB["PostgreSQL (max 100 connections) - Healthy"]
    S -->|"tryAcquire(200ms) timeout"| F["Fast-Fail Backpressure (HTTP 429 / 503)"]
```

### Thread Execution Flow
1. Previously, Tomcat's **50-thread pool** accidentally acted as a concurrency limit against PostgreSQL (`<= 50 < 100`).
2. `newVirtualThreadPerTaskExecutor()` removes that cap: **10,000 virtual threads** run in parallel and hit PostgreSQL simultaneously, exhausting connections and causing cascading wait timeouts.
3. Adding a **`Semaphore`** bulkhead lets non-DB work scale across 10,000 virtual threads while capping concurrent DB calls at 50 (waiting virtual threads **unmount** without blocking OS threads, and `tryAcquire(timeout)` sheds excess load fast).

**Fix:** Never use thread-pool size for rate/concurrency control with Virtual Threads—use a **`Semaphore`** bulkhead + a bounded connection pool (e.g., HikariCP).

---

## 5. `Thread.State.RUNNING` & Skipped Daemon `finally`

> **File:** [`Monitoring.java`](./Monitoring.java)  
> **Symptom:** (a) Monitoring alert triggers because no thread ever reports `Thread.State.RUNNING`. (b) A daemon audit-flusher's `finally` block never executes on JVM exit.

### Visual Flow

```mermaid
flowchart LR
    subgraph States["(a) Valid java.lang.Thread.State Values (No RUNNING!)"]
        NEW["NEW"] --> RUNNABLE["RUNNABLE (Ready + Running on CPU + OS I/O)"]
        RUNNABLE --> BLOCKED["BLOCKED (synchronized monitor)"]
        RUNNABLE --> WAITING["WAITING (wait / join / park)"]
        RUNNABLE --> TIMED["TIMED_WAITING (sleep / timed wait)"]
        RUNNABLE --> TERM["TERMINATED"]
    end
```

```mermaid
sequenceDiagram
    participant Main as "Last Non-Daemon Thread - main"
    participant JVM as "JVM Process"
    participant Daemon as "Daemon Audit-Flusher"

    Daemon->>Daemon: Inside try { flushLoop() } finally { flushRemaining() }
    Main->>JVM: main() returns (0 user threads left)
    JVM--xDaemon: Abrupt termination! NO interrupt(), NO stack unwind, NO finally/close()
```

### Thread Execution Flow
1. **(a) `Thread.State`:** Java does not have `Thread.State.RUNNING`. Both *ready-to-run* and *actively executing on CPU* (plus OS socket/file I/O) report **`Thread.State.RUNNABLE`**.
2. **(b) Daemon shutdown:** As soon as the **last non-daemon thread** exits, the JVM terminates immediately without interrupting daemon threads or unwinding their stacks—so `finally` and `try-with-resources` `close()` never run and buffered audit data is lost.

**Fix:** Monitor `Thread.State.RUNNABLE` (plus JFR/OS CPU metrics for on-CPU time), and run critical flushers as **non-daemon** threads drained via a shutdown hook / `ExecutorService.awaitTermination()`.

---

## 6. Locking on `String` or Boxed `Integer`

> **File:** [`LockingStringBoxedIntegers.java`](./LockingStringBoxedIntegers.java)  
> **Symptom:** `synchronized (userId)` (where `userId` is `String` or `Integer`) causes unrelated requests to block each other or deadlock.

### Visual Flow

```mermaid
flowchart TD
    R1["Service A: synchronized('42') or Integer.valueOf(42)"] --> Pool["Shared JVM String Pool / IntegerCache (-128..127)"]
    R2["Unrelated Service B: synchronized('42') or Integer.valueOf(42)"] --> Pool
    Pool --> Lock["EXACT SAME Monitor Object Identity!"]
    Lock --> Bug1["Unrelated requests serialize or AB-BA deadlock"]
    Uncached["New String('42') or Integer.valueOf(1000)"] --> Diff["Different Object Identities -> Same userId fails to lock!"]
```

### Thread Execution Flow
1. `synchronized` locks on **object reference identity (`==`)**, not `.equals()`.
2. String literals / `.intern()` share instances in the **JVM String Pool**, and `Integer.valueOf(-128..127)` returns cached singletons from **`IntegerCache`**.
3. Unrelated code using `"42"` or `Integer.valueOf(42)` accidentally acquires the **same monitor**, causing cross-feature serialization or AB–BA deadlocks—while uncached values (`1000` or deserialized `String`s) produce **distinct** objects and fail to synchronize the same user at all!

**Fix:** Never lock on `String` or primitive wrappers. Use a private lock per key via `ConcurrentHashMap.computeIfAbsent(userId, k -> new Object())` (or striped `ReentrantLock`s).

---

## 7. Lock-Free Stack Corruption (ABA Problem)

> **File:** [`Concurrent_State_Mutation.java`](./Concurrent_State_Mutation.java)  
> **Symptom:** Thread 1 reads `head = A` (`A.next = B`), pauses, Thread 2 pops `A`, pops `B`, and pushes `A` back. Thread 1 resumes and `head.compareAndSet(A, B)` succeeds—corrupting the stack!

### Visual Flow

```mermaid
sequenceDiagram
    participant T1 as "Thread 1"
    participant Stack as "Lock-Free Stack - head"
    participant T2 as "Thread 2"

    Note over Stack: Initial: head -> (A, stamp=0) -> B -> C
    T1->>Stack: Read oldHead = A, stamp = 0, newNext = B
    Note over T1: Paused before CAS!
    T2->>Stack: pop() -> removes A (head -> B -> C, stamp=1)
    T2->>Stack: pop() -> removes B (head -> C, stamp=2)
    T2->>Stack: push(A) -> A.next = C (head -> A -> C, stamp=3)
    Note over T1: Resumes!
    T1->>Stack: Plain CAS(A, B) SUCCEEDS -> resurrects popped B, drops C! (BUG)
    T1->>Stack: Stamped CAS(A, B, expectedStamp=0, newStamp=1) FAILS (stamp is 3) -> Retries safely!
```

### Thread Execution Flow
1. Thread 1 captures `oldHead = A` and `newNext = B`, then gets preempted before executing CAS.
2. Thread 2 pops `A`, pops `B`, and pushes the **reused node `A`** back (`head -> A -> C`).
3. **Plain `AtomicReference`:** Only checks `head == A`. Since `head` is `A` again, CAS succeeds and sets `head = B` (an already-popped node!), dropping `C`.
4. **`AtomicStampedReference`:** Atomically checks `(ref == A && stamp == 0)`. Because the version stamp incremented (`0 -> 3`), CAS **fails** and Thread 1 loops and reloads the fresh head.

**Fix:** Use `AtomicStampedReference<Node<T>>`, reading `(ref, stamp)` atomically via `head.get(stampHolder)` and updating with `compareAndSet(oldHead, newNext, oldStamp, oldStamp + 1)`.

---

## 8. `Semaphore(3)` Leaks to 11+ Concurrent Calls

> **File:** [`RogueSemaphores.java`](./RogueSemaphores.java)  
> **Symptom:** After hours of timeouts/interrupts, `new Semaphore(3)` allows 11 concurrent API calls simultaneously.

### Visual Flow

```mermaid
sequenceDiagram
    participant T1 as "Thread 1 - Holds Permit"
    participant Sem as "Semaphore - permits = 3"
    participant T2 as "Thread 2 - Cancelled Request"

    Note over Sem: Suppose permits = 1 for illustration
    T1->>Sem: acquire() -> permits: 1 -> 0
    T2->>Sem: Enters try { sem.acquire() ... }
    Note over T2: Blocked waiting for permit
    T2--xSem: Interrupted! acquire() throws InterruptedException (NO permit taken)
    T2->>Sem: finally { sem.release() } STILL RUNS! permits: 0 -> 1 (Phantom permit!)
    T1->>Sem: Normal sem.release() -> permits: 1 -> 2 (Leaked!)
```

### Thread Execution Flow
1. `Semaphore(3)` only sets the **initial** permit count—it has no max cap and does not verify whether `release()` matches a prior `acquire()`.
2. When `sem.acquire()` is placed **inside** `try { ... } finally { sem.release(); }` and a thread is interrupted while waiting, `acquire()` throws `InterruptedException` **without taking a permit**.
3. The `finally` block still runs `sem.release()`, unconditionally incrementing the permit count by +1. Over hours of cancellations, `3` permits drift upward to `11+`.

**Fix:** Place `sem.acquire()` **before** the `try` block, or use `if (sem.tryAcquire(timeout, unit)) { try { ... } finally { sem.release(); } }`.

---

## 9. `ThreadLocal` Old Gen OOM & Wrong Tenant Logs

> **File:** [`ThreadLocalLeak.java`](./ThreadLocalLeak.java)  
> **Symptom:** A monolithic API stores `tenantId` in `ThreadLocal<String>`. Weekly Old Gen heap growth ends in OOM, and logs occasionally show the wrong tenant.

### Visual Flow

```mermaid
sequenceDiagram
    participant Req1 as "Request 1 - tenant-A"
    participant Worker as "Pooled Worker Thread 1 - Lives Forever"
    participant Map as "ThreadLocalMap - Weak Key, Strong Value"
    participant Req2 as "Request 2 - No or Late Auth"

    Req1->>Worker: Assigned to Worker #1
    Worker->>Map: TENANT.set("tenant-A")
    Req1--xWorker: Exception / return WITHOUT TENANT.remove()!
    Note over Map: Strong ref keeps "tenant-A" (or heavy context) pinned in Old Gen!
    Req2->>Worker: Reuses Worker #1
    Worker->>Map: TENANT.get() -> returns stale "tenant-A"! (Wrong tenant!)
```

### Thread Execution Flow
1. Worker threads in server pools **never die**, so their `ThreadLocalMap` persists across requests.
2. Each `Entry` holds a `WeakReference` to the `ThreadLocal` key and a **strong reference** to the value. Even if the key is collected, the strong value stays pinned in Old Gen until that thread expunges stale entries (or hits OOM).
3. If Request 1 exits without `remove()`, Request 2 on the same pooled thread reads Request 1's leftover `tenantId`.

**Fix:** Always clear in `finally` using `TENANT.remove()` (never `set(null)`), or migrate to **`ScopedValue`** (auto-unbound on scope exit).

---

## 10. `StampedLock` Self-Deadlock on Nested Call

> **File:** [`DeadlockOnNestedMethod.java`](./DeadlockOnNestedMethod.java)  
> **Symptom:** A single thread acquires `stampedLock.writeLock()` in `methodA()` and calls `methodB()`, which also calls `stampedLock.writeLock()`. That single thread hangs forever.

### Visual Flow

```mermaid
flowchart TD
    A["Thread 1 enters methodA()"] --> B["stamp1 = lock.writeLock() -> Succeeds (lock held)"]
    B --> C["methodA() calls methodB() on SAME Thread 1"]
    C --> D["stamp2 = lock.writeLock()"]
    D --> E{"StampedLock tracks owner thread?"}
    E -->|"NO (Non-Reentrant!)"| F["Thread 1 blocks waiting for ITSELF -> Self-Deadlock!"]
```

### Thread Execution Flow
1. `StampedLock` issues opaque `long stamp` tokens and **does not track which thread owns the lock** (for high-throughput optimistic reads).
2. In `methodA()`, Thread 1 acquires the write lock. When it calls `methodB()`, `methodB()` calls `writeLock()` again.
3. `StampedLock` only sees *"write lock is currently taken"*, so Thread 1 parks waiting for itself to call `unlockWrite(stamp1)`—a permanent single-thread deadlock.

**Fix:** Acquire `writeLock()` only at public entry points and extract an internal `methodBUnlocked()` helper, or switch to `ReentrantLock` / `ReentrantReadWriteLock` if reentrancy is required.

---

## 11. `EventBus.publish()` Deadlocks with `unsubscribe()`

> **File:** [`HiddenDeadloack.java`](./HiddenDeadloack.java)  
> **Symptom:** `EventBus.publish()` iterates over listeners inside `synchronized (this)`. Meanwhile, a listener thread holding its own lock calls `unsubscribe()` -> permanent deadlock.

### Visual Flow

```mermaid
sequenceDiagram
    participant T1 as "Thread 1 - publish"
    participant Bus as "EventBus Lock - this"
    participant LLock as "Listener Lock"
    participant T2 as "Thread 2 - cleanup"

    T1->>Bus: Acquire EventBus lock
    T2->>LLock: Acquire Listener lock
    Note over T1,T2: Opposite lock acquisition order (AB - BA)!
    T1->>LLock: Call alien listener.onEvent() -> waits for Listener lock
    T2->>Bus: Call bus.unsubscribe() -> waits for EventBus lock
    Note over T1,T2: DEADLOCK!
```

### Thread Execution Flow
1. **Thread 1** holds `EventBus` lock and invokes an **alien method** (`listener.onEvent()`), which tries to acquire `Listener` lock (`EventBus -> Listener`).
2. **Thread 2** holds `Listener` lock and calls `bus.unsubscribe()`, which tries to acquire `EventBus` lock (`Listener -> EventBus`).
3. Both threads wait forever for each other's lock.

**Fix (Open Call):** Copy a snapshot (`List.copyOf(listeners)`) inside a tiny `synchronized` block and invoke `onEvent()` **outside** the lock (or use `CopyOnWriteArrayList`).

---

## 12. `ConcurrentHashMap.computeIfAbsent()` Stalls Keys / Throws `Recursive update`

> **File:** [`ConcurrentHashMapStalling.java`](./ConcurrentHashMapStalling.java)  
> **Symptom:** (a) A 2-second HTTP call inside `computeIfAbsent()` stalls unrelated keys. (b) A recursive `map.put(otherKey, val)` inside `computeIfAbsent()` throws `IllegalStateException: Recursive update`.

### Visual Flow

```mermaid
sequenceDiagram
    participant T1 as "Thread 1 - Key K1"
    participant Bin as "CHM Hash Bin Lock - synchronized ReservationNode"
    participant T2 as "Thread 2 - Unrelated Key K2 in same bin"
    participant HTTP as "Slow HTTP API - 2s"

    Note over T1,T2: BUG: Blocking inside computeIfAbsent()
    T1->>Bin: computeIfAbsent(K1) acquires exclusive bin lock
    T1->>HTTP: 2s HTTP call while HOLDING bin lock!
    T2->>Bin: get/put(K2) hashes to same bin -> BLOCKED for 2s!
    T1--xBin: Recursive map.put(otherKey) -> IllegalStateException: Recursive update!
```

```mermaid
sequenceDiagram
    participant T1 as "Thread 1 - Key K1"
    participant CHM as "ConcurrentHashMap"
    participant T2 as "Thread 2 - Same Key K1"
    participant HTTP as "Slow HTTP API - 2s"

    Note over T1,T2: FIX: Single-Flight CompletableFuture Coalescing
    T1->>CHM: putIfAbsent(K1, newFuture) [nanosecond lock!]
    T2->>CHM: putIfAbsent(K1, otherFuture) -> gets existing newFuture!
    T2->>T2: Awaits newFuture.join() outside CHM lock
    T1->>HTTP: Calls 2s HTTP API with NO bin lock held!
    HTTP-->>T1: Response
    T1->>T2: newFuture.complete(result) -> both threads return!
```

### Thread Execution Flow
1. `computeIfAbsent()` inserts a `ReservationNode` and holds a **`synchronized` bin lock** for the entire lambda execution.
2. Any unrelated key hashing to the same bucket (or table resize) blocks for 2 seconds, and re-entering the map inside the lambda triggers `IllegalStateException: Recursive update` (Java 9+).
3. With **`putIfAbsent(key, newFuture)`**, the map lock is held for nanoseconds; the slow HTTP call executes **outside** the map lock, and concurrent callers for the same key coalesce onto `inFlight.join()`.

**Fix:** Never perform blocking I/O or recursive map writes inside `computeIfAbsent()`. Use `putIfAbsent` + `CompletableFuture` coalescing (and `cache.remove(key, newFuture)` on failure).

---

## 13. `ThreadPoolExecutor(4, 32, 60s, new LinkedBlockingQueue<>())` Stuck at 4 Threads

> **File:** [`ThreadScalingIssue.java`](./ThreadScalingIssue.java)  
> **Symptom:** Under heavy load, CPU is 30%, latency climbs, and only 4 threads run despite `maximumPoolSize = 32`.

### Visual Flow

```mermaid
flowchart TD
    Submit["executor.execute(task)"] --> C1{"runningThreads < corePoolSize (4)?"}
    C1 -->|Yes| SpawnCore["Create Core Thread (1..4)"]
    C1 -->|No| Q{"workQueue.offer(task) succeeds?"}
    Q -->|"Unbounded LinkedBlockingQueue ALWAYS True"| Enqueued["Queued Forever -> maxPoolSize=32 NEVER Reached!"]
    Q -->|"Bounded Queue Full (e.g. ArrayBlockingQueue(100))"| C2{"runningThreads < maxPoolSize (32)?"}
    C2 -->|Yes| SpawnMax["Scale Up Worker Thread (5..32)"]
    C2 -->|No| Reject["RejectedExecutionHandler (CallerRunsPolicy / AbortPolicy)"]
```

### Thread Execution Flow
1. For tasks `1..4`, `ThreadPoolExecutor` creates 4 core threads.
2. For tasks `5+`, it tries `workQueue.offer(task)` **before** checking `maximumPoolSize`.
3. Because `new LinkedBlockingQueue<>()` defaults to capacity `Integer.MAX_VALUE`, `offer()` never returns `false`—so tasks pile up in memory and threads `5..32` are never created.
4. Replacing it with a **bounded** `ArrayBlockingQueue<>(100)` means tasks `105..132` fail `offer()`, triggering scaling from `4 -> 32` threads, and tasks beyond `132` trigger `RejectedExecutionHandler`.

**Fix:** Always use a bounded queue (`ArrayBlockingQueue` or bounded `LinkedBlockingQueue(cap)`, or `SynchronousQueue` to scale immediately before queueing) plus an explicit `RejectedExecutionHandler`.
