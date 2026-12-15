package io.github.returnaction.fitness.mobile

import android.content.Context
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// A unique chain serializes recordings even across different Flutter engines. WorkManager gets only
// the attempt ID. Neither credentials nor presigned URLs may be written to its database.
class VideoUploadWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    companion object {
        private const val CHAIN = "video-delivery-v1"
        @Volatile private var session: UploadSession? = null
        @Volatile private var running: UploadConnections? = null

        // Never reuse elapsedRealtime from another boot. Only the original WorkRequest can use
        // the finish response, once, in this process. All other runs must start with GET 14.
        private class Start(val limit: Int, val total: Int, val deadline: Long)
        private val fresh = mutableMapOf<UUID, Start>()

        @Synchronized
        fun pause(context: Context) {
            session = null
            fresh.clear()
            running?.cancel()
            UploadAccessStore(context).clear()
            WorkManager.getInstance(context).cancelUniqueWork(CHAIN).result.get()
        }

        internal fun enqueue(context: Context, args: Map<*, *>, queue: CapturePartQueue, deadline: Long) {
            schedule(context, args, queue, Start(
                args["maxPartsPerRequest"] as Int, args["totalParts"] as Int, deadline,
            ))
        }

        internal fun recover(context: Context, args: Map<*, *>, queue: CapturePartQueue) {
            schedule(context, args, queue, null)
        }

        @Synchronized
        private fun schedule(context: Context, args: Map<*, *>, queue: CapturePartQueue, start: Start?) {
            require(queue.origin().all { (key, value) -> args[key] == value })
            if (queue.uploadFailureCode() != null) return
            val submission = UUID.fromString(args["submissionId"] as String)
            val previous = queue.readRecord("submission") { UUID.fromString(readUTF()) }
            require(previous == null || previous == submission)
            if (previous == null) queue.saveRecord("submission") { writeUTF(submission.toString()) }
            val owner = args["accountId"] as String
            val baseUrl = args["baseUrl"] as String
            val access = args["access"] as String
            val active = session
            if (active == null || active.owner != owner || active.baseUrl != baseUrl) {
                if (active != null) pause(context)
                val next = UploadSession(owner, baseUrl, access)
                UploadAccessStore(context).write(next)
                session = next
            } else if (active.access != access) {
                UploadAccessStore(context).write(UploadSession(owner, baseUrl, access))
                active.access = access
            }
            val request = OneTimeWorkRequest.Builder(VideoUploadWorker::class.java)
                .setInputData(Data.Builder().putString("attempt", args["attemptId"] as String).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(CHAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get()
            if (start != null && previous == null) fresh[request.id] = start
        }

        @Synchronized
        private fun current(context: Context): UploadSession? =
            session ?: UploadAccessStore(context).read()?.also { session = it }
    }

    @Volatile private var transport: UploadConnections? = null
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var failed = false

    override fun doWork(): Result = try {
        deliver()
    } catch (_: UploadAccessUnavailable) {
        Result.retry()
    } catch (_: UploadPaused) {
        // A permanent denial must neither delete files nor cancel the next recording in the chain.
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }

    private fun deliver(): Result {
        val current = current(applicationContext) ?: return Result.success()
        val attempt = inputData.getString("attempt") ?: return Result.success()
        val origin = CaptureFiles.origins(applicationContext, current.owner)
            .firstOrNull { it["attemptId"] == attempt } ?: return Result.success()
        val files = CaptureFiles(applicationContext, origin + ("accountId" to current.owner))
        val attemptId = UUID.fromString(attempt)
        val start = synchronized(Companion) { fresh.remove(id) }
        return files.withDelivery(attemptId) { queue ->
            if (queue.uploadFailureCode() != null) return@withDelivery Result.success()
            val submission = queue.readRecord("submission") { UUID.fromString(readUTF()) }
                ?: return@withDelivery Result.success()
            deliver(current, origin, queue, submission, start) { files.delete(attemptId) }
        } ?: Result.success()
    }

    private fun refresh(current: UploadSession, sent: String, valid: () -> Boolean): String? {
        if (!valid()) return null
        val latest = current.access
        if (latest != sent) return latest
        val answer = UploadFlutter.refresh(current.owner, sent, valid)
        return synchronized(Companion) {
            if (!valid()) return null
            if (current.access != sent) return current.access
            if (answer.isNullOrBlank() || answer == sent) return null
            UploadAccessStore(applicationContext).write(UploadSession(current.owner, current.baseUrl, answer))
            current.access = answer
            answer
        }
    }

    private fun deliver(
        current: UploadSession,
        origin: Map<String, String>,
        queue: CapturePartQueue,
        submission: UUID,
        start: Start?,
        onComplete: () -> Unit,
    ): Result {
        val device = UUID.fromString(origin.getValue("deviceId"))
        val registration = UUID.fromString(origin.getValue("registrationChallengeId"))
        fun valid() = !isStopped && session === current
        // A parallel attempt read in Flutter may already have confirmed a terminal failure.
        fun active() = valid() && SystemClock.elapsedRealtime() < deadline && !queue.failureRecorded()
        fun finish(state: UploadState) {
            val code = state.failure
            if (code == null) {
                onComplete()
                return
            }
            failed = true
            synchronized(CapturePartsChannel::class.java) {
                queue.saveUploadFailure(code)
            }
            UploadFlutter.failed(current.owner, origin, code, ::valid)
        }
        if (!valid() || !DeviceRegistrationKeys.android.hasKey(current.owner, registration)) return Result.success()
        // The manifest cannot shrink between finish (or the recovery GET) and the last batch.
        var total = start?.total
        fun report(progress: UploadProgress) {
            require(total == null || total == progress.totalParts)
            total = progress.totalParts
            UploadFlutter.progress(current.owner, origin, progress) { valid() && !failed }
        }
        fun gateway(client: UploadConnections, allowed: () -> Boolean) = UploadGateway(
            client, current.baseUrl, submission, device, { current.access }, { refresh(current, it, allowed) }, ::report,
        ) {
            DeviceRegistrationKeys.android.signCapture(current.owner, registration, it)
        }
        fun track(client: UploadConnections) {
            transport = client
            running = client
        }
        val connections = UploadConnections(::active)
        val api = gateway(connections, ::active)
        val timer = Executors.newSingleThreadScheduledExecutor()
        fun arm(value: Long) {
            deadline = minOf(deadline, value)
            timer.schedule(Runnable { connections.cancel() }, deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS)
        }
        track(connections)
        try {
            val state = if (start == null || start.deadline <= SystemClock.elapsedRealtime()) api.read() else null
            if (!valid()) return Result.success()
            if (state?.terminal == true) {
                finish(state)
                return Result.success()
            }
            val journal = DeliveryJournal(queue, state?.total ?: checkNotNull(start).total)
            journal.start(state)
            if (state?.status == SubmissionStatus.VERIFYING) return Result.success()
            arm(state?.deadline ?: checkNotNull(start).deadline)
            val delivery = VideoDelivery(api, journal, state?.limit ?: checkNotNull(start).limit, ::active, { link ->
                val bytes = try {
                    queue.media(link.number)
                } catch (_: java.io.FileNotFoundException) {
                    throw IncompleteCapture()
                }
                try {
                    connections.put(link, bytes)
                } finally {
                    bytes.fill(0)
                }
            }, reread = {
                val latest = api.read()
                if (!valid()) throw UploadPaused()
                if (latest.status != SubmissionStatus.UPLOADING) throw ReadSubmission(latest)
                arm(latest.deadline)
                journal.start(latest)
                latest.limit
            }, onLost = { UploadFlutter.lost(current.owner, origin) { valid() && !failed } })
            val parallelism = applicationContext.resources.getInteger(R.integer.parallel_video_uploads)
            val complete = delivery.run(parallelism, runAttemptCount == 0)
            if (complete && valid()) onComplete()
            return if (complete || !active() || journal.onlyLost) Result.success() else Result.retry()
        } catch (read: ReadSubmission) {
            // A 409 from Video Proof is not proof of failure. Stop PUTs, then read the result.
            connections.cancel()
            if (!valid()) return Result.success()
            val latest = read.state ?: gateway(UploadConnections(::valid).also(::track), ::valid).read()
            if (!valid()) return Result.success()
            if (latest.terminal) finish(latest) else DeliveryJournal(queue, latest.total).start(latest)
            return Result.success()
        } finally {
            transport?.cancel()
            if (running === transport) running = null
            transport = null
            timer.shutdownNow()
        }
    }

    override fun onStopped() {
        transport?.cancel()
    }
}
