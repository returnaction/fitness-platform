package io.github.returnaction.fitness.mobile

import java.io.IOException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class UploadLink(val number: Int, val url: String, val headers: Map<String, String>)
internal class UploadBatch(val links: List<UploadLink>, val confirmed: List<Int>)
internal enum class Receipt { CONFIRMED, MISSING, VERIFYING, CONFLICT }
internal class BatchRejected : Exception()
internal class UploadPaused : Exception()

internal interface UploadApi {
    fun urls(numbers: List<Int>): UploadBatch
    fun confirm(parts: Map<Int, String?>): Map<Int, Receipt>
    fun readLimit(): Int
}

// The presence of a number, including a null version, forbids PUT until the server returns MISSING.
internal class DeliveryJournal(private val queue: CapturePartQueue, total: Int) {
    val pending = (-1 until total - 1).toMutableSet()
    val uncertain = linkedMapOf<Int, String?>()

    init {
        queue.readRecord("delivery", 1024 * 1024) {
            pending.clear()
            repeat(readInt()) { pending.add(readInt()) }
            repeat(readInt()) { uncertain[readInt()] = readUTF().ifEmpty { null } }
        }
    }

    fun save() = queue.saveRecord("delivery") {
        writeInt(pending.size)
        pending.forEach { writeInt(it) }
        writeInt(uncertain.size)
        uncertain.forEach { (number, version) ->
            writeInt(number)
            writeUTF(version.orEmpty())
        }
    }

    fun confirmed(number: Int) {
        queue.removeConfirmed(number)
        uncertain.remove(number)
        pending.remove(number)
    }
}

internal class VideoDelivery(
    private val api: UploadApi,
    private val journal: DeliveryJournal,
    private var limit: Int,
    private val active: () -> Boolean,
    private val put: (UploadLink) -> String?,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    // False asks WorkManager to continue with backoff. The next run first verifies ambiguous PUTs.
    fun run(parallelism: Int, quickRetries: Boolean): Boolean {
        val executor = Executors.newFixedThreadPool(parallelism)
        try {
            val delays = if (quickRetries) listOf(0L, 2000L, 4000L, 8000L) else listOf(0L)
            for (delay in delays) {
                if (journal.pending.isEmpty()) return true
                if (!active()) throw UploadPaused()
                if (delay > 0) sleep(delay)
                confirm(journal.uncertain.keys.toList())
                sendPending(executor, parallelism)
            }
            return journal.pending.isEmpty()
        } finally {
            executor.shutdownNow()
        }
    }

    // Only the coordinator writes the journal. A delayed PUT occupies one slot, not the whole batch.
    private fun sendPending(executor: ExecutorService, parallelism: Int) {
        val completed = ExecutorCompletionService<Pair<Int, String?>>(executor)
        var inFlight = 0

        fun collect() {
            val ready = mutableListOf<Int>()
            while (inFlight > 0) {
                if (!active()) throw UploadPaused()
                // Group fast responses, but release ready parts if the next response stalls.
                val result = completed.poll(250, TimeUnit.MILLISECONDS) ?: break
                val (number, version) = result.get()
                journal.uncertain[number] = version
                ready.add(number)
                inFlight--
            }
            if (ready.isNotEmpty()) {
                journal.save()
                confirm(ready.sorted())
            }
        }

        val fresh = journal.pending.filterNot(journal.uncertain::containsKey)
        batches(fresh) { numbers ->
            val batch = try {
                api.urls(numbers)
            } catch (_: IOException) {
                // Do not request dozens of later batches if the signing service is unavailable.
                while (inFlight > 0) collect()
                return
            }
            if (!active()) throw UploadPaused()
            val returned = batch.confirmed + batch.links.map { it.number }
            require(returned.sorted() == numbers.sorted())
            batch.confirmed.forEach(journal::confirmed)
            batch.links.forEach { journal.uncertain[it.number] = null }
            journal.save() // No blind second PUT after a crash.
            for (link in batch.links) {
                completed.submit { link.number to upload(link) }
                inFlight++
            }
            do {
                collect()
            } while (inFlight >= parallelism)
        }
        while (inFlight > 0) collect()
    }

    private fun upload(link: UploadLink): String? {
        if (!active()) return null
        return try {
            put(link)
        } catch (_: IOException) {
            null
        } catch (_: IncompleteCapture) {
            null
        }
    }

    private fun confirm(numbers: List<Int>) = batches(numbers) { batch ->
        val results = try {
            api.confirm(batch.associateWith(journal.uncertain::get))
        } catch (_: IOException) {
            // Keep this batch uncertain. Other numbers can still be uploaded and confirmed.
            return@batches
        }
        if (!active()) throw UploadPaused()
        require(results.keys == batch.toSet())
        results.forEach { (number, state) ->
            when (state) {
                Receipt.CONFIRMED -> journal.confirmed(number)
                Receipt.MISSING -> journal.uncertain.remove(number)
                Receipt.VERIFYING -> Unit
                // Discard the conflicting hint, never PUT again without a proven MISSING.
                Receipt.CONFLICT -> journal.uncertain[number] = null
            }
        }
        journal.save()
    }

    private inline fun batches(numbers: List<Int>, request: (List<Int>) -> Unit) {
        var offset = 0
        var resized = false
        while (offset < numbers.size) {
            if (!active()) throw UploadPaused()
            val batch = numbers.subList(offset, offset + minOf(limit, numbers.size - offset))
            try {
                request(batch)
                offset += batch.size
            } catch (_: BatchRejected) {
                if (resized) throw UploadPaused()
                val smaller = api.readLimit()
                if (smaller !in 1 until batch.size) throw UploadPaused()
                limit = smaller
                resized = true
            }
        }
    }
}
