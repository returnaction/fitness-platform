package io.github.returnaction.fitness.mobile

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal enum class SubmissionStatus { UPLOADING, VERIFYING, UPLOADED, FAILED }

// Operations 13 and 14 return whole-submission totals, even on a repeated batch.
internal class UploadProgress(
    val status: SubmissionStatus,
    val totalParts: Int,
    private val confirmedParts: Int,
    private val confirmedBytes: Long,
    private val totalBytes: Long,
) {
    init {
        require(totalParts >= 2 && confirmedParts in 0..totalParts)
        require(totalBytes > 0 && confirmedBytes in 0..totalBytes)
        require((confirmedParts == 0) == (confirmedBytes == 0L))
        require((confirmedParts == totalParts) == (confirmedBytes == totalBytes))
        require(status != SubmissionStatus.UPLOADED || confirmedParts == totalParts)
    }

    fun checkBatch(expected: Set<Int>, receipts: Map<Int, Receipt>) {
        require(status != SubmissionStatus.FAILED && receipts.keys == expected)
        require(expected.all { it in -1 until totalParts - 1 })
        val confirmed = receipts.values.count { it == Receipt.CONFIRMED }
        require(confirmed <= confirmedParts && receipts.size - confirmed <= totalParts - confirmedParts)
    }

    fun event(owner: String, origin: Map<String, String>): Map<String, Any> {
        // FAILED has a separate durable receipt with its failure code.
        require(status != SubmissionStatus.FAILED)
        return mapOf(
            "accountId" to owner, "taskId" to origin.getValue("taskId"),
            "attemptId" to origin.getValue("attemptId"), "status" to status.name,
            "confirmedParts" to confirmedParts, "totalParts" to totalParts,
            "confirmedBytes" to confirmedBytes, "totalBytes" to totalBytes,
        )
    }
}

// GET 14 is the sole source of a new monotonic budget after a reboot. Android 24/25
// have no java.time; keep sub-millisecond precision until after subtracting the instants.
internal fun uploadDeadline(startedAt: Long, serverTime: String, uploadDeadlineAt: String): Long {
    val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
        isLenient = false
    }
    fun nanos(value: String): Long {
        require(value.endsWith('Z'))
        val instant = value.dropLast(1)
        val whole = instant.substringBefore('.')
        val fraction = instant.substringAfter('.', "")
        require(fraction.length <= 9 && fraction.all { it in '0'..'9' } && !instant.endsWith('.'))
        val date = requireNotNull(format.parse(whole))
        require(format.format(date) == whole)
        return Math.addExact(Math.multiplyExact(date.time, 1_000_000L), fraction.padEnd(9, '0').toLong())
    }
    val remaining = Math.subtractExact(nanos(uploadDeadlineAt), nanos(serverTime))
    return Math.addExact(startedAt, remaining.coerceAtLeast(0) / 1_000_000L)
}

internal class UploadState(
    val status: SubmissionStatus,
    val deadline: Long,
    val limit: Int,
    val total: Int,
    val confirmed: List<Int>,
    unconfirmed: List<Int>,
    confirmedParts: Int,
    confirmedBytes: Long,
    totalBytes: Long,
    val failure: String?,
) {
    val progress = UploadProgress(status, total, confirmedParts, confirmedBytes, totalBytes)

    init {
        require(limit > 0 && confirmedParts == confirmed.size)
        require(confirmed.size + unconfirmed.size == total)
        require(confirmed.zipWithNext().all { (a, b) -> a < b })
        require(unconfirmed.zipWithNext().all { (a, b) -> a < b })
        require((confirmed + unconfirmed).sorted().withIndex().all { (index, n) -> n == index - 1 })
        if (status == SubmissionStatus.FAILED) {
            require(failure == "INTEGRITY_CHECK_FAILED" || failure == "UPLOAD_DEADLINE_PASSED")
        } else {
            require(failure == null)
        }
    }

    val terminal get() = status == SubmissionStatus.FAILED || status == SubmissionStatus.UPLOADED
}

internal class ReadSubmission(val state: UploadState? = null) : Exception()
