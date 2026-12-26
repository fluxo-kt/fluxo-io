package fluxo.io.internal

internal actual typealias AtomicInt = kotlin.concurrent.AtomicInt
internal actual typealias AtomicLong = kotlin.concurrent.AtomicLong
internal actual typealias AtomicReference<T> = kotlin.concurrent.AtomicReference<T>

internal actual fun <T> atomicReference(value: T): AtomicReference<T> = AtomicReference(value)

internal actual fun AtomicInt.load(): Int = value
internal actual fun AtomicLong.load(): Long = value
internal actual fun <T> AtomicReference<T>.load(): T = value
