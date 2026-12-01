@file:JvmName("FluxoIoLogger")

package fluxo.io

import kotlin.jvm.JvmName
import kotlinx.atomicfu.atomic


internal var LOGGER by atomic<((String, Throwable?) -> Unit)?>(initial = null)
    private set

/** Installs a diagnostic callback on the reporting thread. Its failures are ignored. */
@JvmName("setLogger")
public fun setFluxoIoLogger(logger: (String, Throwable?) -> Unit) {
    LOGGER = { message, cause ->
        try {
            logger(message, cause)
        } catch (_: Throwable) {
            // Deferred cleanup can log in a read's finally block. Preserve that read's outcome.
        }
    }
}
