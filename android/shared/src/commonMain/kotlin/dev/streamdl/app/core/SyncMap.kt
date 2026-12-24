package dev.streamdl.app.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** The few `ConcurrentHashMap` operations the UI uses, for common code: a map behind a lock. */
class SyncMap<K, V> {
    private val lock = SynchronizedObject()
    private val map = HashMap<K, V>()

    operator fun get(key: K): V? = synchronized(lock) { map[key] }

    operator fun set(key: K, value: V) {
        synchronized(lock) { map[key] = value }
    }

    /** The value before, or null. */
    fun put(key: K, value: V): V? = synchronized(lock) { map.put(key, value) }

    fun remove(key: K): V? = synchronized(lock) { map.remove(key) }

    /** Removes [key] only while it still maps to [value]. */
    fun remove(key: K, value: V): Boolean = synchronized(lock) {
        if (map.containsKey(key) && map[key] == value) {
            map.remove(key)
            true
        } else {
            false
        }
    }

    fun snapshot(): Map<K, V> = synchronized(lock) { HashMap(map) }
}
