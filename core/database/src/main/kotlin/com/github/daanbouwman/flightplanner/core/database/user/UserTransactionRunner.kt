package com.github.daanbouwman.flightplanner.core.database.user

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection

/**
 * Runs a group of user-database writes as one unit: all of them commit, or none.
 *
 * Marking a route flown is two writes — a logbook row and the aircraft's flown
 * flag — and undoing it is two more. Committed separately, a failure between
 * them leaves a logbook row with no matching fleet update, and a retry then logs
 * the same flight twice. Callers that pair writes go through this instead.
 *
 * An interface with a [Passthrough] default so unit tests keep their fakes;
 * the Room-backed one is [RoomUserTransactionRunner].
 */
interface UserTransactionRunner {
    suspend fun <R> inTransaction(block: suspend () -> R): R

    companion object {
        val Passthrough: UserTransactionRunner = object : UserTransactionRunner {
            override suspend fun <R> inTransaction(block: suspend () -> R): R = block()
        }
    }
}

/**
 * The production [UserTransactionRunner]: an immediate transaction on the
 * writer connection. DAO calls made inside [inTransaction]'s block run on that
 * same connection, so an exception thrown from the block rolls every one of them
 * back.
 */
class RoomUserTransactionRunner(private val db: UserDatabase) : UserTransactionRunner {
    override suspend fun <R> inTransaction(block: suspend () -> R): R =
        db.useWriterConnection { transactor -> transactor.immediateTransaction { block() } }
}
