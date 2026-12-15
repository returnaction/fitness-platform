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
        @Volatile private var session: Session? = null
        @Volatile private var running: UploadConnections? = null

        private class Session(val owner: String, val baseUrl: String, @Volatile var access: String)

        fun pause() {
            session = null
            running?.cancel()
        }

        internal fun enqueue(context: Context, args: Map<*, *>, queue: CapturePartQueue, deadline: Long) {
            val owner = args["accountId"] as String
            val baseUrl = args["baseUrl"] as String
            val access = args["access"] as String
            val active = session
            if (active == null || active.owner != owner || active.baseUrl != baseUrl) {
                pause()
                session = Session(owner, baseUrl, access)
            } else {
                active.access = access
            }
            val attempt = args["attemptId"] as String
            require(queue.origin().all { (key, value) -> args[key] == value })
            queue.saveRecord("submission") {
                writeUTF(args["submissionId"] as String)
                writeInt(args["maxPartsPerRequest"] as Int)
                writeInt(args["totalParts"] as Int)
                writeLong(deadline)
            }
            val request = OneTimeWorkRequest.Builder(VideoUploadWorker::class.java)
                .setInputData(Data.Builder().putString("attempt", attempt).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(CHAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get()
        }
    }

    override fun doWork(): Result = try {
        deliver()
    } catch (_: UploadPaused) {
        // A permanent denial must neither delete files nor cancel the next recording in the chain.
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }

    private fun deliver(): Result {
        val current = session ?: return Result.retry()
        val attempt = inputData.getString("attempt") ?: return Result.success()
        val origin = CaptureFiles.origins(applicationContext, current.owner)
            .firstOrNull { it["attemptId"] == attempt } ?: return Result.success()
        val files = CaptureFiles(applicationContext, origin + ("accountId" to current.owner))
        val id = UUID.fromString(attempt)
        return files.withDelivery(id) { queue ->
            deliver(current, origin, queue) { files.delete(id) }
        } ?: Result.success()
    }

    private fun deliver(
        current: Session,
        origin: Map<String, String>,
        queue: CapturePartQueue,
        onComplete: () -> Unit,
    ): Result {
        return queue.readRecord("submission") {
            val submission = UUID.fromString(readUTF())
            val limit = readInt()
            val total = readInt()
            val deadline = readLong()
            val device = UUID.fromString(origin.getValue("deviceId"))
            val registration = UUID.fromString(origin.getValue("registrationChallengeId"))
            fun active() = !isStopped && session === current && SystemClock.elapsedRealtime() < deadline
            if (!active()) return@readRecord Result.success()
            val connections = UploadConnections(::active)
            val api = UploadGateway(connections, current.baseUrl, submission, device, { current.access }) {
                DeviceRegistrationKeys.android.signCapture(current.owner, registration, it)
            }
            val delivery = VideoDelivery(api, DeliveryJournal(queue, total), limit, ::active, { link ->
                val bytes = queue.media(link.number)
                try {
                    connections.put(link, bytes)
                } finally {
                    bytes.fill(0)
                }
            })
            val timer = Executors.newSingleThreadScheduledExecutor()
            running = connections
            try {
                timer.schedule(Runnable { connections.cancel() }, deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS)
                val parallelism = applicationContext.resources.getInteger(R.integer.parallel_video_uploads)
                val complete = delivery.run(parallelism, runAttemptCount == 0)
                // Every number including init has a server receipt. Timeout or pause alone never cleans up.
                if (complete && active()) onComplete()
                if (complete || !active()) Result.success() else Result.retry()
            } finally {
                connections.cancel()
                running = null
                timer.shutdownNow()
            }
        } ?: Result.success()
    }

    override fun onStopped() {
        running?.cancel()
    }
}
