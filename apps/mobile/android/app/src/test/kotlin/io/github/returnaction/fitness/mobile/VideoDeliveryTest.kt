package io.github.returnaction.fitness.mobile

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

class VideoDeliveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = SecretKeySpec(ByteArray(32), "AES")
    // Windows File.renameTo cannot replace an existing journal as Android rename(2) does.
    private fun files(directory: java.io.File = folder.newFolder()) = CapturePartQueue(directory, { source, target ->
        java.nio.file.Files.move(source.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        true
    }) { key }

    private val queue by lazy { files() }
    private val payload = byteArrayOf(0, 5, -127, -1, 0)
    private val headers = mapOf(
        "Content-Type" to "video/iso.segment",
        "Content-Length" to payload.size.toString(),
        "If-None-Match" to "*",
        "x-amz-checksum-sha256" to Base64.encode(CaptureCommitment.hash(payload)),
    )

    @Test
    fun decryptsAuthenticatedBytesAndSendsExactlyOneRawPutWithoutGatewayHeaders() {
        queue.save(0, 100, payload, CaptureCommitment.hash(payload), null, "signature")
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val received = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        check(b >= 0)
                        head.append(b.toChar())
                    }
                    val body = ByteArray(payload.size)
                    java.io.DataInputStream(input).readFully(body)
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nx-amz-version-id: version\r\n\r\n".toByteArray(),
                    )
                    head.toString() to body
                }
            }
            Thread(received).start()
            val link = UploadLink(0, "http://127.0.0.1:${server.localPort}/part?signature=synthetic", headers)
            val client = UploadConnections { true }
            assertEquals("version", client.put(link, queue.media(0)))
            val (head, bytes) = received.get(5, TimeUnit.SECONDS)
            assertArrayEquals(payload, bytes)
            assertTrue(head.startsWith("PUT /part?signature=synthetic HTTP/1.1"))
            headers.forEach { (name, value) -> assertTrue(head.contains("$name: $value", true)) }
            assertFalse(head.contains("authorization", true))
            assertFalse(head.contains("x-device", true))
            assertFalse(head.contains("multipart", true))
            assertThrows(IllegalArgumentException::class.java) {
                client.put(UploadLink(0, link.url, headers + ("Authorization" to "unexpected")), payload)
            }
        }
        queue.save(1, 100, payload, ByteArray(32), null, "signature")
        assertThrows(IncompleteCapture::class.java) { queue.media(1) }
    }

    private class Gateway : UploadApi {
        val requests = mutableListOf<List<Int>>()
        val receipts = mutableListOf<Map<Int, String?>>()
        var urlsUnavailable = false
        var urlsLimit = 5
        var confirmLimit = 5
        var reads = 0
        var verdict: (Int) -> Receipt = { Receipt.CONFIRMED }
        var alreadyConfirmed: (Int) -> Boolean = { false }

        override fun urls(numbers: List<Int>): UploadBatch {
            requests.add(numbers)
            if (urlsUnavailable) throw java.io.IOException()
            if (numbers.size > urlsLimit) throw BatchRejected()
            val (confirmed, pending) = numbers.partition(alreadyConfirmed)
            return UploadBatch(pending.map { UploadLink(it, "", emptyMap()) }, confirmed)
        }

        override fun confirm(parts: Map<Int, String?>): Map<Int, Receipt> {
            receipts.add(parts)
            if (parts.size > confirmLimit) throw BatchRejected()
            return parts.keys.associateWith(verdict)
        }

        override fun readLimit(): Int {
            reads++
            return 3
        }
    }

    @Test
    fun resizesEitherPostAndKeepsVersionsWhileSplitting() {
        for (urls in listOf(true, false)) {
            val api = Gateway()
            if (urls) api.urlsLimit = 3 else api.confirmLimit = 3
            val files = files()
            val delivery = VideoDelivery(api, DeliveryJournal(files, 6), 5, { true }, { "v${it.number}" })
            assertTrue(delivery.run(3, false))
            assertEquals(1, api.reads)
            assertEquals(if (urls) listOf(5, 3, 3) else listOf(5, 1), api.requests.map { it.size })
            assertEquals(if (urls) listOf(3, 3) else listOf(5, 3, 2, 1), api.receipts.map { it.size })
            api.receipts.forEach { batch -> batch.forEach { (number, version) -> assertEquals("v$number", version) } }
            assertTrue(DeliveryJournal(files, 6).pending.isEmpty())
        }
    }

    @Test
    fun failureOfPart12ConfirmsOthersRetriesOnlyMissingAndHandsOffAfterThreeDelays() {
        val api = Gateway()
        api.verdict = { if (it == 12) Receipt.MISSING else Receipt.CONFIRMED }
        val journal = DeliveryJournal(queue, 16)
        journal.pending.removeAll { it < 10 }
        (10..14).forEach { queue.save(it, 100, payload, CaptureCommitment.hash(payload), ByteArray(32), "signed") }
        val calls = ConcurrentLinkedQueue<Int>()
        val delays = mutableListOf<Long>()
        val concurrent = AtomicInteger()
        val peak = AtomicInteger()
        val started = CountDownLatch(3)
        val delivery = VideoDelivery(api, journal, 5, { true }, {
            calls.add(it.number)
            val count = concurrent.incrementAndGet()
            peak.updateAndGet { previous -> maxOf(previous, count) }
            started.countDown()
            check(started.await(5, TimeUnit.SECONDS))
            concurrent.decrementAndGet()
            if (it.number == 12) throw java.io.IOException()
            "version"
        }, { delays.add(it) })
        assertFalse(delivery.run(3, true))
        assertEquals(3, peak.get())
        assertEquals(listOf(2000L, 4000L, 8000L), delays)
        assertEquals(listOf(10, 11, 12, 12, 12, 12, 13, 14), calls.sorted())
        assertEquals(setOf(12), DeliveryJournal(queue, 16).pending)
        assertNotNull(queue.description(12))
        listOf(10, 11, 13, 14).forEach { assertNull(queue.description(it)) }
        api.verdict = { Receipt.CONFIRMED }
        assertTrue(delivery.run(3, false))
        assertNull(queue.description(12))
    }

    @Test
    fun unavailableSigningServiceGetsOneRequestPerPass() {
        val api = Gateway().apply { urlsUnavailable = true }
        val journal = DeliveryJournal(queue, 21)
        val delivery = VideoDelivery(api, journal, 5, { true }, { error("No link") }, {})
        assertFalse(delivery.run(3, true))
        assertEquals(List(4) { listOf(-1, 0, 1, 2, 3) }, api.requests)
        assertTrue(journal.uncertain.isEmpty())
        assertEquals(21, journal.pending.size)
    }

    @Test
    fun slowPutLeavesSlotsForNextBatchAndDoesNotDelayReadyReceipts() {
        val journal = DeliveryJournal(queue, 21)
        journal.pending.removeAll { it < 10 }
        val api = Gateway()
        val release = CountDownLatch(1)
        val ready = mutableSetOf<Int>()
        api.verdict = { number ->
            ready.add(number)
            if (ready.containsAll(listOf(10, 11, 13, 14, 15, 16, 17, 18, 19))) release.countDown()
            Receipt.CONFIRMED
        }
        val calls = ConcurrentLinkedQueue<Int>()
        val delivery = VideoDelivery(api, journal, 5, { true }, { link ->
            calls.add(link.number)
            if (link.number == 12) check(release.await(5, TimeUnit.SECONDS))
            "v${link.number}"
        })
        assertTrue(delivery.run(3, false))
        assertEquals((10..19).toList(), calls.sorted())
        assertEquals(mapOf(12 to "v12"), api.receipts.last())
        assertTrue(DeliveryJournal(queue, 21).pending.isEmpty())
    }

    @Test
    fun timedOutConfirmationDoesNotBlockLaterPartsOrAllowAnotherPut() {
        val api = Gateway()
        val journal = DeliveryJournal(queue, 21)
        journal.pending.removeAll { it < 10 }
        api.verdict = { if (it == 12) throw java.io.IOException("504") else Receipt.CONFIRMED }
        val calls = ConcurrentLinkedQueue<Int>()
        val delivery = VideoDelivery(api, journal, 5, { true }, {
            calls.add(it.number)
            "v${it.number}"
        }, {})
        assertFalse(delivery.run(3, true))
        assertEquals((10..19).toList(), calls.sorted())
        val saved = DeliveryJournal(queue, 21)
        assertEquals((10..14).toSet(), saved.pending)
        assertEquals(saved.pending.associateWith { "v$it" }, saved.uncertain)
        api.verdict = { Receipt.CONFIRMED }
        assertTrue(VideoDelivery(api, saved, 5, { true }, { error("Repeated PUT") }).run(3, false))
    }

    @Test
    fun verifyingRetainsVersionAndFileWithoutASecondPutAndBlocksNoOtherNumber() {
        queue.save(0, 100, payload, CaptureCommitment.hash(payload), ByteArray(32), "signed")
        val api = Gateway()
        api.verdict = { if (it == 0) Receipt.VERIFYING else Receipt.CONFIRMED }
        val calls = ConcurrentLinkedQueue<Int>()
        val delivery = VideoDelivery(api, DeliveryJournal(queue, 7), 5, { true }, {
            calls.add(it.number)
            "saved"
        }, {})
        assertFalse(delivery.run(3, true))
        assertEquals((-1..5).toList(), calls.sorted())
        assertEquals(mapOf(0 to "saved"), DeliveryJournal(queue, 7).uncertain)
        assertArrayEquals(payload, queue.media(0))
        api.verdict = { Receipt.CONFIRMED }
        val retry = VideoDelivery(api, DeliveryJournal(queue, 7), 5, { true }, { error("Repeated PUT") })
        assertTrue(retry.run(3, false))
        assertNull(queue.description(0))
    }

    @Test
    fun lateUrlsAndReceiptsNeverDeleteAfterLogout() {
        for (logoutOnUrls in listOf(true, false)) {
            val files = files()
            files.save(-1, 0, payload, CaptureCommitment.hash(payload), null, "signed")
            var active = true
            val api = Gateway()
            api.alreadyConfirmed = {
                if (logoutOnUrls) active = false
                logoutOnUrls
            }
            api.verdict = {
                active = false
                Receipt.CONFIRMED
            }
            val delivery = VideoDelivery(api, DeliveryJournal(files, 1), 5, { active }, { "version" })
            assertThrows(UploadPaused::class.java) { delivery.run(3, false) }
            assertArrayEquals(payload, files.media(-1))
            assertEquals(setOf(-1), DeliveryJournal(files, 1).pending)
        }
    }

    @Test
    fun conflictDropsVersionHintAndDoesNotBlockLaterBatches() {
        val api = Gateway()
        api.verdict = { if (it == 0) Receipt.CONFLICT else Receipt.CONFIRMED }
        val calls = ConcurrentLinkedQueue<Int>()
        val delivery = VideoDelivery(api, DeliveryJournal(queue, 6), 5, { true }, {
            calls.add(it.number)
            "version"
        }, {})
        assertFalse(delivery.run(3, true))
        assertEquals((-1..4).toList(), calls.sorted())
        assertEquals(listOf(listOf(-1, 0, 1, 2, 3), listOf(4)), api.requests)
        assertEquals("version", api.receipts.first().getValue(0))
        assertEquals(mapOf(0 to null), api.receipts.last())
        assertEquals(mapOf(0 to null), DeliveryJournal(queue, 6).uncertain)
    }

    @Test
    fun damagedGcmTagDoesNotPreventDeliveryOfOtherParts() {
        val dir = folder.newFolder()
        val files = files(dir)
        for (number in -1..1) {
            val previous = if (number == -1) null else ByteArray(32)
            files.save(number, 100, payload, CaptureCommitment.hash(payload), previous, "signed")
        }
        val part = java.io.File(dir, "0.part")
        val bytes = part.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        part.writeBytes(bytes)
        assertThrows(IncompleteCapture::class.java) { files.media(0) }
        val api = Gateway()
        api.verdict = { if (it == 0) Receipt.MISSING else Receipt.CONFIRMED }
        val delivery = VideoDelivery(api, DeliveryJournal(files, 3), 5, { true }, {
            assertArrayEquals(payload, files.media(it.number))
            "version"
        })
        assertFalse(delivery.run(3, false))
        assertEquals(mapOf(-1 to "version", 0 to null, 1 to "version"), api.receipts.single())
        assertEquals(setOf(0), DeliveryJournal(files, 3).pending)
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test
    fun tvp1HashesExactRawBodyOfEachCommand() {
        val device = UUID.fromString("56dc835a-6c77-484b-9169-efb22be9db91")
        val id = UUID.fromString("f79c0cee-26ac-47a1-933a-8fd6889bbf97")
        val vectors = listOf(
            """{"partNumbers":[-1,0]}""" to "LXtJYSG0QdJANCEileqyU4QpFf3pxKdW90xMY1bqlys",
            """{"parts":[{"partNumber":0,"versionId":"v-00001"},{"partNumber":1}]}""" to
                "RWFIuHyuIHLI3oOZsrPsHiGwKB5MQ68I6VGQuKf5CE0",
            "" to "yls6EgU5BON4yrl6sVP-M7wL4h_n0r0j2Q36hw4142s",
        )
        vectors.forEachIndexed { index, (body, expected) ->
            val bytes = CaptureProof.request(12 + index, device, id, body.toByteArray())
            assertEquals(expected, CaptureCommitment.base64.encode(CaptureCommitment.hash(bytes)))
        }
    }
}
