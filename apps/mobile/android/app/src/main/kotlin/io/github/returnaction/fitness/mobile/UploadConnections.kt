package io.github.returnaction.fitness.mobile

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.encoding.Base64

internal class UploadConnections(private val active: () -> Boolean) {
    private val current = ConcurrentHashMap.newKeySet<HttpURLConnection>()

    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        current.forEach { it.disconnect() }
    }

    fun <T> connect(address: String, request: HttpURLConnection.() -> T): T {
        val url = URL(address)
        require(url.protocol in setOf("http", "https") && url.userInfo == null)
        val connection = url.openConnection() as HttpURLConnection
        current.add(connection)
        try {
            if (cancelled || !active()) throw UploadPaused()
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            return connection.request()
        } finally {
            current.remove(connection)
            connection.disconnect()
        }
    }

    // No Gateway client, token, device headers or multipart envelope on the storage connection.
    fun put(link: UploadLink, bytes: ByteArray): String? {
        val headers = link.headers
        val content = if (link.number == -1) "video/mp4" else "video/iso.segment"
        require(headers.size == 4 && headers["Content-Type"] == content &&
            headers["Content-Length"] == bytes.size.toString() && headers["If-None-Match"] == "*" &&
            headers["x-amz-checksum-sha256"] == Base64.encode(CaptureCommitment.hash(bytes)))
        return connect(link.url) {
            requestMethod = "PUT"
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            send(bytes)
            if (responseCode in 200..299) getHeaderField("x-amz-version-id")?.takeUnless { it.isBlank() } else null
        }
    }
}

internal fun HttpURLConnection.send(bytes: ByteArray) {
    doOutput = true
    setFixedLengthStreamingMode(bytes.size)
    outputStream.use { it.write(bytes) }
}
