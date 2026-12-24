package fluxo.io.rad

/**
 * The default section size of the file factories: everything after the offset.
 *
 * Not `-1`: a caller's wrong length calculation yields `-1` easily, and would then open the whole
 * file instead of failing the bounds check. No real calculation yields the minimum value.
 */
internal const val REST_OF_DATA: Long = Long.MIN_VALUE

/** [REST_OF_DATA] for one mapping, whose size is an [Int]. */
internal const val REST_OF_MAPPING: Int = Int.MIN_VALUE
