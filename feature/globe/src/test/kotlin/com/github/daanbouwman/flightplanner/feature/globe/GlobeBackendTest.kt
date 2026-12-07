package com.github.daanbouwman.flightplanner.feature.globe

import com.google.android.filament.Engine
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test

class GlobeBackendTest {

    @Test
    fun `engineBackends maps AUTO to Vulkan then OpenGL and pins explicit choices`() {
        GlobeBackend.AUTO.engineBackends() shouldBe listOf(Engine.Backend.VULKAN, Engine.Backend.OPENGL)
        GlobeBackend.VULKAN.engineBackends() shouldBe listOf(Engine.Backend.VULKAN)
        GlobeBackend.OPENGL.engineBackends() shouldBe listOf(Engine.Backend.OPENGL)
    }

    @Test
    fun `FilamentReport summary reflects requested and active backends`() {
        val openglAuto = FilamentReport(
            support = GlobeStatus.Available,
            nativeLibraryLoaded = true,
            activeBackend = "OPENGL",
            requestedBackend = GlobeBackend.AUTO.name,
            featureLevel = "FEATURE_LEVEL_1",
        )
        openglAuto.summary() shouldContain "OPENGL backend active (requested AUTO)"

        val vulkanReport = FilamentReport(
            support = GlobeStatus.Available,
            nativeLibraryLoaded = true,
            activeBackend = "VULKAN",
            requestedBackend = GlobeBackend.VULKAN.name,
            featureLevel = "FEATURE_LEVEL_3",
        )
        vulkanReport.summary() shouldContain "Vulkan backend active"
    }
}
