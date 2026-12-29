/**
* Q13: ConcurrentHashMap.computeIfAbsent() Stalls Unrelated Keys or
* Throws IllegalStateException
* Scenario: (a) Calling a 2-second HTTP request inside map.computeIfAbsent(k, ...)
* stalls unrelated keys. (b) Calling map.put(otherKey, val) recursively inside
* computeIfAbsent throws IllegalStateException: Recursive update. Why?
* Root Cause: computeIfAbsent() holds an exclusive bucket/bin lock while
* executing the mapping lambda. Any other key hashing to the same bin blocks
* (or recursive mutation triggers an illegal state error in Java 9+).
* Fix: Never do slow network I/O or recursive map writes inside computeIfAbsent()
* — use CompletableFuture single-flight coalescing (putIfAbsent(key, newFuture)) so the lock is held only for nanoseconds!
*/
