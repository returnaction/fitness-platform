package io.github.returnaction.fitness.mobile

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
internal class DeliveryJournal(private val queue: CapturePartQueue, val total: Int) {
    val pending = (-1 until total - 1).toMutableSet()
    val uncertain = linkedMapOf<Int, String?>()
    private val lost = mutableSetOf<Int>()
    private val unavailable = ConcurrentHashMap.newKeySet<Int>()
    private var persisted = false
    val onlyLost get() = pending.isNotEmpty() && lost.containsAll(pending)

    companion object {
        fun hasLostPart(queue: CapturePartQueue) = DeliveryJournal(queue, 0).lost.isNotEmpty()
    }

    init {
        try {
            load()
        } catch (_: IncompleteCapture) {
            // Treat a damaged authenticated journal as lost history, never as permission to PUT.
        }
    }

    private fun load() {
        queue.readRecord("delivery", 1024 * 1024) {
            pending.clear()
            repeat(readInt()) { pending.add(readInt()) }
            repeat(readInt()) { uncertain[readInt()] = readUTF().ifEmpty { null } }
            if (available() > 0) repeat(readInt()) { lost.add(readInt()) }
            persisted = true
        }
    }

    // On a fresh finish we know no PUT was started. On recovery an absent journal
    // means *every* unconfirmed number could already have reached object storage.
    fun start(state: UploadState?) {
        if (state != null) {
            require(state.total == total)
            state.confirmed.forEach(::confirmed)
        }
        for (number in pending) {
            if (!queue.hasPart(number)) unavailable.add(number)
            if ((!persisted && state != null || number in unavailable || number in lost) &&
                number !in uncertain) uncertain[number] = null
        }
        save()
    }

    fun unreadable(number: Int) {
        unavailable.add(number)
    }

    fun missing(number: Int): Boolean {
        if (number in unavailable) {
            uncertain[number] = null
            return lost.add(number)
        }
        uncertain.remove(number)
        lost.remove(number)
        return false
    }

    fun save() = queue.saveRecord("delivery") {
        writeInt(pending.size)
        pending.forEach { writeInt(it) }
        writeInt(uncertain.size)
        uncertain.forEach { (number, version) ->
            writeInt(number)
            writeUTF(version.orEmpty())
        }
        writeInt(lost.size)
        lost.forEach { writeInt(it) }
        persisted = true
    }

    fun confirmed(number: Int) {
        queue.removeConfirmed(number)
        uncertain.remove(number)
        pending.remove(number)
        lost.remove(number)
    }
}

internal class VideoDelivery(
    private val api: UploadApi,
    private val journal: DeliveryJournal,
    private var limit: Int,
    private val active: () -> Boolean,
    private val put: (UploadLink) -> String?,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val reread: () -> Int = { limit },
    private val onLost: () -> Unit = {},
) {
    private var confirmationUnknown = false
    // False asks WorkManager to continue with backoff. The next run first verifies ambiguous PUTs.
    fun run(parallelism: Int, quickRetries: Boolean): Boolean {
        val executor = Executors.newFixedThreadPool(parallelism)
        try {
            val delays = if (quickRetries) listOf(0L, 2000L, 4000L, 8000L) else listOf(0L)
            for (delay in delays) {
                if (journal.pending.isEmpty()) return true
                if (!active()) throw UploadPaused()
                if (delay > 0) sleep(delay)
                if (!active()) throw UploadPaused()
                if (confirmationUnknown) {
                    limit = reread()
                    confirmationUnknown = false
                }
                confirm(journal.uncertain.keys.toList())
                sendPending(executor, parallelism)
                if (journal.onlyLost) return false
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
            journal.unreadable(link.number)
            null
        }
    }

    private fun confirm(numbers: List<Int>) = batches(numbers) { batch ->
        val results = try {
            api.confirm(batch.associateWith(journal.uncertain::get))
        } catch (_: IOException) {
            // Keep this batch uncertain. Other numbers can still be uploaded and confirmed.
            confirmationUnknown = true
            return@batches
        }
        if (!active()) throw UploadPaused()
        require(results.keys == batch.toSet())
        var lost = false
        results.forEach { (number, state) ->
            when (state) {
                Receipt.CONFIRMED -> journal.confirmed(number)
                Receipt.MISSING -> if (journal.missing(number)) lost = true
                Receipt.VERIFYING -> Unit
                // Discard the conflicting hint, never PUT again without a proven MISSING.
                Receipt.CONFLICT -> journal.uncertain[number] = null
            }
        }
        journal.save()
        if (lost) onLost()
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
