package com.lab.cache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// A fixed-size cache that evicts the least recently used entry when it is full. get and put are O(1):
// the HashMap finds a key's node directly, and the doubly linked list keeps the nodes in order of use,
// most recent next to HEAD, least recent next to TAIL. The two always change together.
//
//   map:   "A" ──┐   "B" ──┐   "C" ──┐
//                ▼         ▼         ▼
//   list:  HEAD ⇄ [C] ⇄ [A] ⇄ [B] ⇄ TAIL
//                most recent    least recent: evicted first
public class LruCache<K, V> {

    private static final class Node<K, V> {
        final K key;                  // kept so eviction, which starts from the node, can remove it from the map
        V value;
        Node<K, V> prev;
        Node<K, V> next;

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private final int capacity;
    private final Map<K, Node<K, V>> map;
    // Sentinels: always there, never hold data. Every real node has a neighbour on both sides,
    // so unlink and addFirst never need a null check.
    private final Node<K, V> head = new Node<>(null, null);
    private final Node<K, V> tail = new Node<>(null, null);

    public LruCache(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1, got " + capacity);
        }
        this.capacity = capacity;
        this.map = new HashMap<>(capacity * 4 / 3 + 1);        // big enough that it never has to resize
        head.next = tail;
        tail.prev = head;
    }

    // Every public method holds the same lock. Even get needs it: it moves the node to the front, so a
    // "read" changes the list. One lock is simple and correct; Caffeine avoids it with read buffers, and
    // Redis avoids the list altogether by approximating LRU.

    // The value, or null if the key isn't cached. A hit makes the key the most recently used.
    public synchronized V get(K key) {
        Objects.requireNonNull(key, "key");
        Node<K, V> node = map.get(key);
        if (node == null) {
            return null;
        }
        moveToFront(node);
        return node.value;
    }

    // Stores the value as the most recently used. If that makes the cache too big, the least recently
    // used entry is evicted. Updating a key that is already cached never evicts anything.
    public synchronized void put(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");           // null is how get says "miss"
        Node<K, V> node = map.get(key);
        if (node != null) {
            node.value = value;
            moveToFront(node);
            return;
        }
        node = new Node<>(key, value);
        map.put(key, node);
        addFirst(node);
        if (map.size() > capacity) {
            Node<K, V> lru = tail.prev;
            unlink(lru);
            map.remove(lru.key);
        }
    }

    public synchronized int size() {
        return map.size();
    }

    // Empties the cache: the map, and the list back to just HEAD ⇄ TAIL.
    public synchronized void clear() {
        map.clear();
        head.next = tail;
        tail.prev = head;
    }

    public int capacity() {
        return capacity;
    }

    // For tests: the keys walking the list from HEAD to TAIL.
    synchronized List<K> keysMostRecentFirst() {
        List<K> keys = new ArrayList<>(map.size());
        for (Node<K, V> n = head.next; n != tail; n = n.next) {
            keys.add(n.key);
        }
        return keys;
    }

    private void moveToFront(Node<K, V> node) {
        unlink(node);
        addFirst(node);
    }

    // Connects the node's neighbours to each other. O(1) because the node knows its prev.
    private void unlink(Node<K, V> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
    }

    // Inserts the node right after HEAD: HEAD ⇄ node ⇄ (old first).
    private void addFirst(Node<K, V> node) {
        node.prev = head;
        node.next = head.next;
        head.next.prev = node;
        head.next = node;
    }
}
