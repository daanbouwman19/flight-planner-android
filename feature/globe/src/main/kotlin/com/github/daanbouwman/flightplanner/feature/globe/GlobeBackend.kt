package com.github.daanbouwman.flightplanner.feature.globe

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
