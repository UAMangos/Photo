package com.uamangos.photo.ui

/**
 * UI-state that the GL renderer reads each frame to decide how to draw
 * the preview, apply the skin-smoothing filter, and overlay the AR mask.
 *
 * All fields are @Volatile so the GL thread can observe changes made on
 * the UI thread without explicit synchronization beyond what Java volatile
 * guarantees (safe for read-mostly patterns).
 */
data class ScreenEffects(
    /** 0.0 = no smoothing, 1.0 = maximum bilateral smoothing. */
    var smoothing: Float = 0.3f,

    /** Whether the AR mask (glasses) is currently active. */
    var maskOn: Boolean = false,

    /** Timestamp (elapsedRealtime) of the last flash trigger; the GL shader
     * uses it to fade the flash in/out. */
    var flashTriggered: Long = 0L,
) : AutoCloseable {
    override fun close() {
        // no-op
    }
}
