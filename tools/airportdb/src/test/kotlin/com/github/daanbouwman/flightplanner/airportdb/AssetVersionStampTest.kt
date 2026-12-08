package com.github.daanbouwman.flightplanner.airportdb

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import java.nio.file.Files
import kotlin.test.Test

class AssetVersionStampTest {

    @Test
    fun `stamp formats identity hash followed by 64 lowercase hex sha256 chars`() {
        val dir = Files.createTempDirectory("asset-version-test").toFile()
        try {
            val db = dir.resolve("airports.db").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val stamp = assetVersionStamp("abc123", db)
            stamp shouldMatch Regex("^abc123:[0-9a-f]{64}$")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `stamp is deterministic for identical inputs`() {
        val dir = Files.createTempDirectory("asset-version-det").toFile()
        try {
            val a = dir.resolve("a.db").apply { writeText("same-contents") }
            val b = dir.resolve("b.db").apply { writeText("same-contents") }
            assetVersionStamp("hash1", a) shouldBe assetVersionStamp("hash1", b)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `stamp changes when database contents change even with same identity hash`() {
        val dir = Files.createTempDirectory("asset-version-diff").toFile()
        try {
            val db = dir.resolve("airports.db")
            db.writeText("snapshot-august")
            val first = assetVersionStamp("sameHash", db)

            db.writeText("snapshot-september")
            val second = assetVersionStamp("sameHash", db)

            first shouldNotBe second
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `stamp changes when schema identity hash changes for identical database bytes`() {
        val dir = Files.createTempDirectory("asset-version-schema").toFile()
        try {
            val db = dir.resolve("airports.db").apply { writeText("identical") }
            assetVersionStamp("schemaV1", db) shouldNotBe assetVersionStamp("schemaV2", db)
        } finally {
            dir.deleteRecursively()
        }
    }
}
