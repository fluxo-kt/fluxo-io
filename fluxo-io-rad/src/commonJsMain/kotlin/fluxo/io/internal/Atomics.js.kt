package fluxo.io.internal

// Plain fields: Kotlin objects never cross threads on JS or Wasm, where a worker has its own heap.

internal actual class AtomicInt actual constructor(var value: Int) {
    actual fun compareAndSet(expected: Int, newValue: Int): Boolean {
        val matches = value == expected
        if (matches) value = newValue
        return matches
    }
}

internal actual class AtomicLong actual constructor(var value: Long) {
    actual fun compareAndSet(expected: Long, newValue: Long): Boolean {
        val matches = value == expected
        if (matches) value = newValue
        return matches
    }

    actual fun addAndGet(delta: Long): Long {
        value += delta
        return value
    }
}

internal actual class AtomicReference<T>(var value: T) {
    actual fun compareAndSet(expected: T, newValue: T): Boolean {
        val matches = value === expected
        if (matches) value = newValue
        return matches
    }
}

internal actual fun <T> atomicReference(value: T): AtomicReference<T> = AtomicReference(value)

internal actual fun AtomicInt.load(): Int = value
internal actual fun AtomicLong.load(): Long = value
internal actual fun <T> AtomicReference<T>.load(): T = value
