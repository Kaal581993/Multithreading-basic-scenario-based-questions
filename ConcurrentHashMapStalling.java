/**
* Q13: ConcurrentHashMap.computeIfAbsent() Stalls Unrelated Keys or
* Throws IllegalStateException
* Scenario: (a) Calling a 2-second HTTP request inside map.computeIfAbsent(k, ...)
* stalls unrelated keys.
*          (b) Calling map.put(otherKey, val) recursively inside
* computeIfAbsent throws IllegalStateException: Recursive update. Why?
* Root Cause: computeIfAbsent() holds an exclusive bucket/bin lock while
* executing the mapping lambda. Any other key hashing to the same bin blocks
* (or recursive mutation triggers an illegal state error in Java 9+).
* Fix: Never do slow network I/O or recursive map writes inside computeIfAbsent()
* — use CompletableFuture single-flight coalescing (putIfAbsent(key, newFuture)) so the lock is held only for nanoseconds!
*/


//Here is the explanation and interview-ready solution for
// [ConcurrentHashMapStalling.java]
// (file:///home/kaal/Java_Play_Programming/ConcurrentHashMapStalling.java#L1-L12).

// ---

// ### 1. Why Both Issues Happen

// Inside `ConcurrentHashMap.computeIfAbsent(key, mappingFunction)`,
//  the JVM places a temporary placeholder (`ReservationNode`) in the
// hash bucket and acquires an **exclusive `synchronized` bin lock** on it for
// the entire duration of `mappingFunction`:

// - **(a) Why unrelated keys stall:** Any other key that hashes to the **same bucket/bin**
// (or any operation triggering a table resize) must wait for that `synchronized` bin lock—so
// a 2-second HTTP call freezes unrelated keys. *(On Java 21 Virtual Threads, doing blocking
// I/O inside `computeIfAbsent`'s `synchronized` bin lock also **pins** the carrier thread!)*
// - **(b) Why recursive `put` throws `IllegalStateException: Recursive update`:**
//  In Java 9+, `ConcurrentHashMap` detects when the mapping lambda tries to mutate a
// locked bin/table re-entrantly (e.g., `map.put(otherKey, val)` landing in that locked bin) and fails fast with `IllegalStateException: Recursive update` instead of deadlocking.

---

//### 2. Interview Code Example (Single-Flight `CompletableFuture` Coalescing)

//Keep the map mutation to **nanoseconds** by storing a `CompletableFuture` with
//  `putIfAbsent`, then run the slow HTTP call (or any recursive map writes) **outside**
// the map lock:


java
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class ConcurrentHashMapStalling {

    private final ConcurrentHashMap<String, CompletableFuture<String>> cache =
            new ConcurrentHashMap<>();

    public String getOrFetch(String key) {
        CompletableFuture<String> existing = cache.get(key);
        if (existing != null) {
            return existing.join();
        }

        CompletableFuture<String> newFuture = new CompletableFuture<>();
        // Lock held only for nanoseconds to insert the placeholder future
        CompletableFuture<String> inFlight = cache.putIfAbsent(key, newFuture);
        if (inFlight != null) {
            return inFlight.join(); // Coalesce onto the single in-flight HTTP call
        }

        // Only the winning thread executes the slow HTTP call — NO bin lock held!
        try {
            String result = callSlowHttpApi(key);
            newFuture.complete(result);
            return result;
        } catch (Throwable ex) {
            cache.remove(key, newFuture); // Evict failed future so callers can retry
            newFuture.completeExceptionally(ex);
            throw ex;
        }
    }

    private String callSlowHttpApi(String key) {
        // Safe: 2s HTTP call won't stall other keys, and recursive cache.put(...) won't throw
        return "value-for-" + key;
    }
}


/**
### 3. Key Interview Takeaways

1. **Single-flight coalescing:** If 100 threads request the same missing `key`
    simultaneously, only **1** HTTP request fires; the other 99 await `inFlight.join()`
without holding any `ConcurrentHashMap` lock.
2. **Always clean up failures with `cache.remove(key, newFuture)`:** Using the 2-argument
`remove(key, value)` ensures transient HTTP errors aren't cached forever and won't
accidentally remove a newer entry inserted by another thread.
3. **Avoid `computeIfAbsent` for blocking I/O in Java 21:** Because `computeIfAbsent`
    uses a `synchronized` bin lock internally, `putIfAbsent` + `CompletableFuture` also
    prevents **virtual-thread carrier pinning** during the HTTP call.
4. **Even simpler if duplicate calls are acceptable:** For pure non-coalesced caching, do
`get()` -> HTTP call -> `putIfAbsent()`, though `CompletableFuture` avoids cache stampedes.

    */
