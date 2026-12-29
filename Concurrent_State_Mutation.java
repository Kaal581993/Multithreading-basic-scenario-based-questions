/**
* Scenario: Thread 1 reads head node A of a lock-free stack and gets paused.
* Thread 2 pops A, pops B, and pushes A back.
* Thread 1 resumes, calls head.compareAndSet(A, newNext) — it succeeds,
* corrupting the stack because A’s structure changed
* */

//Fix: Use AtomicStampedReference<T>, pairing the reference with a monotonic integer
// version stamp (compareAndSet(expectedRef, newRef, expectedStamp, expectedStamp + 1)).
//
// 1. Why the Stack Corrupts (The ABA Problem)
// Suppose the stack starts as: head -> A -> B -> C
// Thread 1 reads oldHead = A and newNext = A.next (B), then pauses right before compareAndSet.
// Thread 2 pops A, pops B, and pushes the reused node A back -> stack is now
// head -> A -> C (B was already popped!).
// Thread 1 resumes and calls head.compareAndSet(A, B).
// in AtomicReference.compareAndSet only checks identity (head == A), not whether head
//  changed in between.
// head is A again, so CAS succeeds and sets head = B—resurrecting popped node B and dropping C.
//
// This problem was discussed in DSA
//
//

import java.util.concurrent.atomic.AtomicStampedReference;

public class Concurrent_State_Mutation<T> {

    public static final class Node<T> {
        final T value;
        Node<T> next;

        public Node(T value) {
            this.value = value;
        }
    }

    // Pairs the head reference with a monotonic version stamp to defeat ABA.
    private final AtomicStampedReference<Node<T>> head =
            new AtomicStampedReference<>(null, 0);

    public void push(Node<T> node) {
        int[] stampHolder = new int[1];
        while (true) {
            Node<T> oldHead = head.get(stampHolder); // atomic read of (ref, stamp)
            int oldStamp = stampHolder[0];
            node.next = oldHead;

            if (head.compareAndSet(oldHead, node, oldStamp, oldStamp + 1)) {
                return;
            }
        }
    }

    public Node<T> pop() {
        int[] stampHolder = new int[1];
        while (true) {
            Node<T> oldHead = head.get(stampHolder); // atomic read of (ref, stamp)
            if (oldHead == null) {
                return null;
            }
            int oldStamp = stampHolder[0];
            Node<T> newNext = oldHead.next;

            // Succeeds ONLY if BOTH head == oldHead AND stamp == oldStamp
            if (head.compareAndSet(oldHead, newNext, oldStamp, oldStamp + 1)) {
                return oldHead;
            }
        }
    }
}
