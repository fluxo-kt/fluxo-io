package fluxo.io.internal

internal actual typealias AtomicInt = java.util.concurrent.atomic.AtomicInteger
internal actual typealias AtomicLong = java.util.concurrent.atomic.AtomicLong
internal actual typealias AtomicReference<T> = java.util.concurrent.atomic.AtomicReference<T>

internal actual fun <T> atomicReference(value: T): AtomicReference<T> = AtomicReference(value)

internal actual fun AtomicInt.load(): Int = get()
internal actual fun AtomicLong.load(): Long = get()
internal actual fun <T> AtomicReference<T>.load(): T = get()
