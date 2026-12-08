package com.github.daanbouwman.flightplanner.airportdb

import java.io.File
import java.security.MessageDigest

private const val BUFFER_BYTES = 64 * 1024

/** Returns the lowercase SHA-256 hex digest of [file]. */
fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(BUFFER_BYTES)
    file.inputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString(separator = "") { byte ->
        "%02x".format(byte)
    }
}

/**
 * Formats the version sidecar content (`<identityHash>:<sha256>`) read by
 * `AirportAssetInstaller`.
 *
 * Combining the Room [identityHash] with the content SHA-256 of [dbFile]
 * guarantees an on-device refresh whenever either the schema entities change or
 * the OurAirports dataset refreshes under the same schema.
 */
fun assetVersionStamp(identityHash: String, dbFile: File): String =
    "$identityHash:${sha256Hex(dbFile)}"
