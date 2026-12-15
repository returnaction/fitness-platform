package io.github.returnaction.fitness.mobile

import org.junit.Assert.*
import org.junit.Test

class UploadStateTest {
    @Test
    fun progressCarriesAuthoritativeTotalsWithoutKeysOrLocalAccumulation() {
        val origin = mapOf(
            "taskId" to "task", "attemptId" to "attempt", "registrationChallengeId" to "registration",
            "deviceId" to "device",
        )
        val batch = UploadProgress(SubmissionStatus.UPLOADING, 3, 2, 2_370_000_000L, 4_720_000_000L)
        val expected = mapOf(
            "accountId" to "owner", "taskId" to "task", "attemptId" to "attempt", "status" to "UPLOADING",
            "confirmedParts" to 2, "totalParts" to 3, "confirmedBytes" to 2_370_000_000L,
            "totalBytes" to 4_720_000_000L,
        )
        repeat(2) {
            batch.checkBatch(setOf(0, 1), mapOf(0 to Receipt.CONFIRMED, 1 to Receipt.VERIFYING))
            assertEquals(expected, batch.event("owner", origin))
        }
        val read = UploadState(
            SubmissionStatus.VERIFYING, 0, 5, 3, listOf(-1, 0), listOf(1), 2,
            2_370_000_000L, 4_720_000_000L, null,
        )
        assertEquals(expected + ("status" to "VERIFYING"), read.progress.event("owner", origin))
    }

    @Test
    fun completeCountersAloneNeverReportSuccessAndIncompleteBatchesCannotClaimIt() {
        val origin = mapOf("taskId" to "task", "attemptId" to "attempt")
        val verifying = UploadProgress(SubmissionStatus.VERIFYING, 2, 2, 100, 100)
        assertEquals("VERIFYING", verifying.event("owner", origin)["status"])
        val success = UploadProgress(SubmissionStatus.UPLOADED, 2, 2, 100, 100)
        success.checkBatch(setOf(0), mapOf(0 to Receipt.CONFIRMED))
        assertEquals("UPLOADED", success.event("owner", origin)["status"])
        assertThrows(IllegalArgumentException::class.java) {
            UploadProgress(SubmissionStatus.UPLOADED, 2, 1, 30, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UploadProgress(SubmissionStatus.UPLOADED, 2, 2, 99, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            success.checkBatch(setOf(-1, 0), mapOf(-1 to Receipt.CONFIRMED, 0 to Receipt.MISSING))
        }
        assertThrows(IllegalArgumentException::class.java) {
            success.checkBatch(setOf(-1), mapOf(0 to Receipt.CONFIRMED))
        }
        assertThrows(IllegalArgumentException::class.java) {
            success.checkBatch(setOf(1), mapOf(1 to Receipt.CONFIRMED))
        }
        assertThrows(IllegalArgumentException::class.java) {
            UploadProgress(SubmissionStatus.FAILED, 2, 0, 0, 100).event("owner", origin)
        }
    }

    @Test
    fun restartUsesServerTimeAndRoundsRemainingBudgetDown() {
        val deadline = "2026-12-13T20:05:00Z"
        assertEquals(2010L, uploadDeadline(10, "2026-12-13T20:04:58Z", deadline))
        assertEquals(2009L, uploadDeadline(10, "2026-12-13T20:04:58.000001Z", deadline))
        assertEquals(10L, uploadDeadline(10, deadline, deadline))
        assertEquals(10L, uploadDeadline(10, "2026-12-13T20:07:00Z", deadline))
        assertThrows(IllegalArgumentException::class.java) {
            uploadDeadline(0, "2026-12-13T20:04:58+01:00", deadline)
        }
    }

    @Test
    fun partialOrInconsistentGetCannotAuthorizeDeletion() {
        fun read(
            confirmed: List<Int> = listOf(-1, 0), pending: List<Int> = listOf(1),
            count: Int = 2, bytes: Long = 100, status: SubmissionStatus = SubmissionStatus.UPLOADING,
            reason: String? = null,
        ) = UploadState(status, 1000, 5, 3, confirmed, pending, count, bytes, 200, reason)

        assertFalse(read().terminal)
        assertFalse(read(status = SubmissionStatus.VERIFYING).terminal)
        assertTrue(read(status = SubmissionStatus.FAILED, reason = "UPLOAD_DEADLINE_PASSED").terminal)
        assertTrue(read(status = SubmissionStatus.FAILED, reason = "INTEGRITY_CHECK_FAILED").terminal)
        // Refusals before a submission exists belong to GET 11 only.
        assertThrows(IllegalArgumentException::class.java) {
            read(status = SubmissionStatus.FAILED, reason = "TASK_UNAVAILABLE")
        }
        assertTrue(read(listOf(-1, 0, 1), emptyList(), 3, 200, SubmissionStatus.UPLOADED).terminal)
        assertThrows(IllegalArgumentException::class.java) { read(confirmed = listOf(0, -1)) }
        assertThrows(IllegalArgumentException::class.java) { read(pending = listOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { read(count = 0) }
        assertThrows(IllegalArgumentException::class.java) { read(bytes = 200) }
        assertThrows(IllegalArgumentException::class.java) { read(status = SubmissionStatus.FAILED) }
        assertThrows(IllegalArgumentException::class.java) { read(status = SubmissionStatus.UPLOADED) }
    }

    @Test
    fun lateConnectionCannotStartAfterCancellationEvenWhenClockIsStillWithinBudget() {
        val connections = UploadConnections { true }
        connections.cancel()
        assertThrows(UploadPaused::class.java) {
            connections.connect<Unit>("http://127.0.0.1/part") { error("Unexpected request") }
        }
    }

    @Test
    fun temporaryIdentityOutageEscapesAccessRetryUnlessTheOwnerLeft() {
        val reply = UploadAccessReply()
        reply.error("identity_unavailable", null, null)
        var requests = 0
        assertThrows(UploadAccessUnavailable::class.java) {
            withUploadAccess<Unit>({ "old" }, { reply.await { true } }) {
                requests++
                throw InvalidUploadAccess()
            }
        }
        assertEquals(1, requests)
        assertNull(reply.await { false })
        assertNull(UploadAccessReply().apply { notImplemented() }.await { true })
        assertEquals("new", UploadAccessReply().apply { success("new") }.await { true })
    }

    @Test
    fun gatewayAccessRetriesOnceOnlyWithAnotherCredential() {
        val seen = mutableListOf<String>()
        val result = withUploadAccess({ "old" }, { "new" }) {
            seen.add(it)
            if (it == "old") throw InvalidUploadAccess()
            "done"
        }
        assertEquals("done", result)
        assertEquals(listOf("old", "new"), seen)
        for (replacement in listOf(null, "old", "new")) {
            seen.clear()
            var refreshes = 0
            assertThrows(UploadPaused::class.java) {
                withUploadAccess<Unit>({ "old" }, { refreshes++; replacement }) {
                    seen.add(it)
                    throw InvalidUploadAccess()
                }
            }
            assertEquals(1, refreshes)
            assertEquals(if (replacement == "new") listOf("old", "new") else listOf("old"), seen)
        }
        assertThrows(UploadPaused::class.java) {
            withUploadAccess<Unit>({ "old" }, { error("No refresh for a permanent denial") }) {
                throw UploadPaused()
            }
        }
    }
}
