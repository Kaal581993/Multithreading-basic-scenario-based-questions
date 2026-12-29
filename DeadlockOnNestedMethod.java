/**
* Q11: StampedLock Deadlocks Itself on Nested Method Call
* Scenario: Method A acquires stampedLock.writeLock() and calls
* Method B, which also calls stampedLock.writeLock(). Same single thread hangs forever! Why?
* Root Cause: Unlike synchronized and ReentrantLock, StampedLock is NOT reentrant.
* Fix: Refactor so inner helpers assume the lock is already held (never re-acquire),
* or switch to ReentrantLock.
*/



// 1. Why a Single Thread Deadlocks Itself
// Unlike synchronized and ReentrantLock / ReentrantReadWriteLock,
// StampedLock does NOT track which thread owns the lock (it only issues an opaque long stamp token).
// When methodA() acquires writeLock() and calls methodB(), methodB() calls writeLock() again.
// StampedLock only checks “is a write lock currently held?”—not “by whom?”—so
//  the thread blocks waiting for itself to unlock, hanging forever.
// 2. Two Fixes (Interview Code Example)
// Fix 1 (Keep StampedLock): Acquire writeLock() only at public entry points
//  and extract an *Unlocked() private helper that assumes the lock is already held.
// Fix 2 (Need reentrancy): Switch to ReentrantLock or ReentrantReadWriteLock,
//  which track owner thread + hold count.
//

import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

public class DeadlockOnNestedMethod {

    // BAD: Same thread re-acquires non-reentrant StampedLock -> self-deadlock
    static class BuggyService {
        private final StampedLock lock = new StampedLock();
        private int count = 0;

        public void methodA() {
            long stamp = lock.writeLock();
            try {
                count++;
                methodB(); // hangs here forever!
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        public void methodB() {
            long stamp = lock.writeLock();
            try {
                count += 10;
            } finally {
                lock.unlockWrite(stamp);
            }
        }
    }

    // FIX 1: Keep StampedLock, delegate to an unlocked internal helper
    static class FixedStampedService {
        private final StampedLock lock = new StampedLock();
        private int count = 0;

        public void methodA() {
            long stamp = lock.writeLock();
            try {
                count++;
                methodBUnlocked(); // never re-acquires lock
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        public void methodB() {
            long stamp = lock.writeLock();
            try {
                methodBUnlocked();
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        // Caller must already hold writeLock
        private void methodBUnlocked() {
            count += 10;
        }
    }

    // FIX 2: Use ReentrantReadWriteLock (or ReentrantLock) when nested locking is needed
    static class FixedReentrantService {
        private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
        private int count = 0;

        public void methodA() {
            rwLock.writeLock().lock();
            try {
                count++;
                methodB(); // safe: reentrant hold count goes 1 -> 2
            } finally {
                rwLock.writeLock().unlock();
            }
        }

        public void methodB() {
            rwLock.writeLock().lock();
            try {
                count += 10;
            } finally {
                rwLock.writeLock().unlock(); // hold count goes 2 -> 1
            }
        }
    }
}
