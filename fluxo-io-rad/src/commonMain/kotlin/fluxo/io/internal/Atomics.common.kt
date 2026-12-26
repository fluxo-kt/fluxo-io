package fluxo.io.internal

/*
 * The few atomics this library needs, mapped to what each platform already ships.
 *
 * The core must bring no other library along. AtomicFU stays a dependency of every Native, JS and
 * Wasm consumer even after its compiler plugin has inlined it, and `kotlin.concurrent.atomics` is
 * experimental: a published binary built on it can stop linking against a later standard library.
 * Replace this file with that API once it is stable.
 */

internal expect class AtomicInt(value: Int) {
    fun compareAndSet(expected: Int, newValue: Int): Boolean
}

internal expect class AtomicLong(value: Long) {
    fun compareAndSet(expected: Long, newValue: Long): Boolean
    fun addAndGet(delta: Long): Long
}

/**
 * [compareAndSet] compares by identity on every platform. Created by [atomicReference]: an
 * `expect` constructor must also match the type parameter's name, which differs between the JDK
 * and Kotlin/Native.
 */
internal expect class AtomicReference<T> {
    fun compareAndSet(expected: T, newValue: T): Boolean
}

internal expect fun <T> atomicReference(value: T): AtomicReference<T>

internal expect fun AtomicInt.load(): Int
internal expect fun AtomicLong.load(): Long
internal expect fun <T> AtomicReference<T>.load(): T
