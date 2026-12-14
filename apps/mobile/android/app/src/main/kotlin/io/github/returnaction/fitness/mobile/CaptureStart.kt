package io.github.returnaction.fitness.mobile

/** Both streams must supply data before the original camera start deadline. */
internal class CaptureStart(private val deadlineMs: Long) {
    private var frame = false
    private var audio = false

    fun frameReceived() { frame = true }
    fun audioReceived() { audio = true }

    fun status(nowMs: Long): Status = when {
        nowMs >= deadlineMs -> Status.EXPIRED
        frame && audio -> Status.READY
        else -> Status.WAITING
    }

    enum class Status { WAITING, READY, EXPIRED }
}

/** Once both streams are running, the camera start deadline no longer applies. */
internal class CaptureDeadlines(
    val task: Long,
    started: Long,
    maxDurationSeconds: Int,
    initialPromptTimeoutSeconds: Int,
) {
    private val limit = started + maxDurationSeconds * 1000L
    private val initial = started + initialPromptTimeoutSeconds * 1000L
    var next = minOf(task, limit, initial)
        private set

    fun expired(now: Long): String? = when {
        now < next -> null
        next == task -> "TASK_DEADLINE_PASSED"
        next == limit -> "CAPTURE_TIMEOUT"
        else -> "INITIAL_PROMPT_TIMEOUT"
    }

    fun initialReceived(now: Long): String? {
        expired(now)?.let { return it }
        next = minOf(task, limit)
        return null
    }
}
