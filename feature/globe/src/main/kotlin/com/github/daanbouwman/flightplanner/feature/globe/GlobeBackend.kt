package com.github.daanbouwman.flightplanner.feature.globe

import androidx.compose.runtime.compositionLocalOf
import com.github.daanbouwman.flightplanner.feature.globe.render.GlobeSession
import com.google.android.filament.Engine

/**
 * Which rendering backend Filament attempts when bringing up the 3D globe.
 *
 * [AUTO] prefers Vulkan and falls back to OpenGL ES; [VULKAN] and [OPENGL] pin a single
 * backend for diagnostics or hardware whose Vulkan driver misbehaves.
 */
enum class GlobeBackend {
    AUTO,
    VULKAN,
    OPENGL,
}

/**
 * Whether persisted globe-backend settings have loaded and been applied to [GlobeSession].
 *
 * `MainActivity` sets this to `false` until DataStore delivers the user's [GlobeBackend]
 * preference and applies it via [setPreferredGlobeBackend], preventing a restored globe from
 * acquiring an interim `AUTO`/Vulkan session before switching to `OPENGL`. Defaults to `true`
 * so previews and tests without `MainActivity` acquire immediately.
 */
val LocalGlobeBackendReady = compositionLocalOf { true }

internal fun GlobeBackend.engineBackends(): List<Engine.Backend> = when (this) {
    GlobeBackend.AUTO -> listOf(Engine.Backend.VULKAN, Engine.Backend.OPENGL)
    GlobeBackend.VULKAN -> listOf(Engine.Backend.VULKAN)
    GlobeBackend.OPENGL -> listOf(Engine.Backend.OPENGL)
}

/** Updates the preferred backend for future globe sessions, tearing down a live session when changed. */
fun setPreferredGlobeBackend(backend: GlobeBackend) {
    GlobeSession.setPreferredBackend(backend)
}

fun preferredGlobeBackend(): GlobeBackend = GlobeSession.preferredBackend
