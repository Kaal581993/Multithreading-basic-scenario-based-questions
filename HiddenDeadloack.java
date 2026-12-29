/**
* Scenario: EventBus.publish() iterates over listeners inside synchronized (this).
* One listener calls unsubscribe() from another thread holding its own lock → deadlock cycle!
* Fix (Open Call): Copy a snapshot of listeners inside the short synchronized block
* (or use CopyOnWriteArrayList), then invoke callbacks outside the lock.
*/

//1. Why the Deadlock Happens (Alien Method Inside a Lock)
// Calling listener.onEvent(event) inside synchronized (this) invokes an
//  alien method whose internal locks EventBus cannot control, creating an
// AB–BA lock-ordering cycle:
// Thread 1 (publish): Acquires EventBus lock -> calls
//  listener.onEvent() -> tries to acquire Listener lock.
// Thread 2 (Listener cleanup): Acquires Listener lock -> calls
// eventBus.unsubscribe() -> tries to acquire EventBus lock.
// Both threads hold one lock and wait forever for the other.
//  (Bonus bug: even on a single thread, if onEvent() calls unsubscribe(this)
// while iterating, ArrayList throws ConcurrentModificationException.)
//
//


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class HiddenDeadloack {

    interface Listener {
        void onEvent(String event);
    }

    // BAD: Invokes alien method while holding EventBus lock -> AB-BA deadlock
    static class BuggyEventBus {
        private final List<Listener> listeners = new ArrayList<>();

        public synchronized void subscribe(Listener l) { listeners.add(l); }
        public synchronized void unsubscribe(Listener l) { listeners.remove(l); }

        public synchronized void publish(String event) {
            for (Listener l : listeners) {
                l.onEvent(event); // holds `this` lock while listener may take its own lock
            }
        }
    }

    // FIX 1 (Open Call): Snapshot under lock, notify outside lock
    static class OpenCallEventBus {
        private final List<Listener> listeners = new ArrayList<>();

        public synchronized void subscribe(Listener l) { listeners.add(l); }
        public synchronized void unsubscribe(Listener l) { listeners.remove(l); }

        public void publish(String event) {
            List<Listener> snapshot;
            synchronized (this) {
                snapshot = List.copyOf(listeners); // or new ArrayList<>(listeners)
            }
            for (Listener l : snapshot) {
                l.onEvent(event); // Open call: NO lock held!
            }
        }
    }

    // FIX 2: CopyOnWriteArrayList (best when publish() >> subscribe()/unsubscribe())
    static class CowEventBus {
        private final List<Listener> listeners = new CopyOnWriteArrayList<>();

        public void subscribe(Listener l) { listeners.add(l); }
        public void unsubscribe(Listener l) { listeners.remove(l); }

        public void publish(String event) {
            for (Listener l : listeners) {
                l.onEvent(event); // iterates immutable snapshot without holding a lock
            }
        }
    }
}


// 3. Key Interview Follow-Ups
// Open Call (List.copyOf / new ArrayList<>) vs CopyOnWriteArrayList:
// CopyOnWriteArrayList copies the entire backing array on every subscribe()/unsubscribe()
// ($O(N)$ writes). Use Open Call (or ConcurrentHashMap.newKeySet())
// if listeners subscribe/unsubscribe frequently; use CopyOnWriteArrayList
// when reads (publish) vastly outnumber writes.
// Benign snapshot race: A listener that just called unsubscribe() on
//  Thread 2 might still receive one already-snapshotted event from Thread 1
// if publish() grabbed the snapshot just before unsubscribe().
//  Listeners that care should guard against post-unsubscribe delivery with an active flag.
// Private lock object: In production, prefer private final Object lock = new Object()
//  instead of synchronized (this) so external callers can’t accidentally lock on your
//  EventBus instance.
