package io.github.returnaction.fitness.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal class UploadGateway(
    private val connections: UploadConnections,
    baseUrl: String,
    private val submission: UUID,
    private val device: UUID,
    private val token: () -> String,
    private val sign: (ByteArray) -> String,
) : UploadApi {
    private val path = baseUrl.trimEnd('/') + "/api/v1/video-proof/submissions/$submission"

    override fun urls(numbers: List<Int>): UploadBatch {
        val body = JSONObject().put("partNumbers", JSONArray(numbers))
        val response = call(12, "/upload-urls", body)
        require(response.getString("submissionId") == submission.toString())
        val links = response.getJSONArray("uploads")
        val confirmed = response.getJSONArray("alreadyConfirmedPartNumbers")
        return UploadBatch(
            List(links.length()) { index ->
                val link = links.getJSONObject(index)
                val headers = link.getJSONObject("requiredHeaders")
                UploadLink(
                    link.get("partNumber") as Int, link.getString("url"),
                    headers.keys().asSequence().associateWith { headers.getString(it) },
                )
            },
            List(confirmed.length()) { confirmed.get(it) as Int },
        )
    }

    override fun confirm(parts: Map<Int, String?>): Map<Int, Receipt> {
        val items = JSONArray()
        parts.forEach { (number, version) ->
            val part = JSONObject().put("partNumber", number)
            if (version != null) part.put("versionId", version)
            items.put(part)
        }
        val response = call(13, "/confirm-parts", JSONObject().put("parts", items))
        val results = response.getJSONArray("results")
        require(results.length() == parts.size)
        return (0 until results.length()).associate { index ->
            val item = results.getJSONObject(index)
            val number = item.get("partNumber") as Int
            number to Receipt.valueOf(item.getString("status"))
        }
    }

    override fun readLimit(): Int {
        val response = call(14, "", null)
        require(response.getString("submissionId") == submission.toString())
        if (response.getString("status") != "UPLOADING") throw UploadPaused()
        return response.get("maxPartsPerRequest") as Int
    }

    private fun call(operation: Int, suffix: String, body: JSONObject?): JSONObject {
        val bytes = body?.toString()?.toByteArray() ?: byteArrayOf()
        val signature = sign(CaptureProof.request(operation, device, submission, bytes))
        return connections.connect(path + suffix) {
            setRequestProperty("Authorization", "Bearer " + token())
            setRequestProperty("X-Device-Id", device.toString())
            setRequestProperty("X-Device-Signature", signature)
            if (body != null) {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                send(bytes)
            }
            when (responseCode) {
                200 -> JSONObject(inputStream.bufferedReader().use { it.readText() })
                400 -> throw BatchRejected()
                429, in 500..599 -> throw IOException("Video service unavailable")
                else -> throw UploadPaused()
            }
        }
    }
}
