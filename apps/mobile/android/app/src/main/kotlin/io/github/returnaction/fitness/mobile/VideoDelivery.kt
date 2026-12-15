package io.github.returnaction.fitness.mobile

import java.io.IOException
import java.util.concurrent.Executors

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
                try {
                    // Verify only the numbers already uncertain at the beginning of this pass.
                    confirm(journal.uncertain.keys.toList())
                    val fresh = journal.pending.filterNot(journal.uncertain::containsKey)
                    batches(fresh) { numbers ->
                        val batch = api.urls(numbers)
                        if (!active()) throw UploadPaused()
                        val returned = batch.confirmed + batch.links.map { it.number }
                        require(returned.sorted() == numbers.sorted())
                        batch.confirmed.forEach(journal::confirmed)
                        batch.links.forEach { journal.uncertain[it.number] = null }
                        journal.save() // crash or lost response requires reconciliation, never a blind second PUT
                        val futures = batch.links.associate { link ->
                            link.number to executor.submit<String?> {
                                if (!active()) return@submit null
                                try {
                                    put(link)
                                } catch (_: IOException) {
                                    null
                                } catch (_: IncompleteCapture) {
                                    null
                                }
                            }
                        }
                        futures.forEach { (number, version) -> journal.uncertain[number] = version.get() }
                        journal.save()
                        confirm(futures.keys.toList())
                    }
                } catch (_: IOException) {
                    // Retry transient Gateway failures. The encrypted journal retains every disputed number.
                }
            }
            return journal.pending.isEmpty()
        } finally {
            executor.shutdownNow()
        }
    }

    private fun confirm(numbers: List<Int>) = batches(numbers) { batch ->
        val results = api.confirm(batch.associateWith(journal.uncertain::get))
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

    private fun batches(numbers: List<Int>, request: (List<Int>) -> Unit) {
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
