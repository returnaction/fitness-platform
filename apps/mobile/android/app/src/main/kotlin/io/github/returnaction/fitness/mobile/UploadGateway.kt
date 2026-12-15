package io.github.returnaction.fitness.mobile

import android.os.SystemClock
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
    private val refresh: (String) -> String?,
    private val onProgress: (UploadProgress) -> Unit,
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
        val receipts = (0 until results.length()).associate { index ->
            val item = results.getJSONObject(index)
            val number = item.get("partNumber") as Int
            number to Receipt.valueOf(item.getString("status"))
        }
        val progress = UploadProgress(
            SubmissionStatus.valueOf(response.getString("status")),
            response.get("totalParts") as Int, response.get("confirmedParts") as Int,
            response.bytes("confirmedBytes"), response.bytes("totalBytes"),
        )
        progress.checkBatch(parts.keys, receipts)
        onProgress(progress)
        if (progress.status == SubmissionStatus.VERIFYING) throw ReadSubmission()
        return receipts
    }

    private fun JSONObject.bytes(key: String) = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw IllegalArgumentException()
    }

    fun read(): UploadState {
        val startedAt = SystemClock.elapsedRealtime()
        val response = call(14, "", null)
        require(response.getString("submissionId") == submission.toString())
        fun numbers(key: String) = response.getJSONArray(key).let { values ->
            List(values.length()) { values.get(it) as Int }
        }
        val state = UploadState(
            SubmissionStatus.valueOf(response.getString("status")),
            uploadDeadline(startedAt, response.getString("serverTime"), response.getString("uploadDeadlineAt")),
            response.get("maxPartsPerRequest") as Int, response.get("totalParts") as Int,
            numbers("confirmedPartNumbers"), numbers("unconfirmedPartNumbers"),
            response.get("confirmedParts") as Int, response.bytes("confirmedBytes"), response.bytes("totalBytes"),
            response.get("failureCode").let { if (it === JSONObject.NULL) null else it as String },
        )
        if (state.status != SubmissionStatus.FAILED) onProgress(state.progress)
        return state
    }

    override fun readLimit(): Int {
        val state = read()
        if (state.status != SubmissionStatus.UPLOADING || state.deadline <= SystemClock.elapsedRealtime()) {
            throw ReadSubmission(state)
        }
        return state.limit
    }

    private fun call(operation: Int, suffix: String, body: JSONObject?): JSONObject {
        val bytes = body?.toString()?.toByteArray() ?: byteArrayOf()
        return withUploadAccess(token, refresh) { access ->
            val signature = sign(CaptureProof.request(operation, device, submission, bytes))
            connections.connect(path + suffix) {
                setRequestProperty("Authorization", "Bearer " + access)
                setRequestProperty("X-Device-Id", device.toString())
                setRequestProperty("X-Device-Signature", signature)
                if (body != null) {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    send(bytes)
                }
                when (responseCode) {
                    200 -> JSONObject(inputStream.bufferedReader().use { it.readText() })
                    400 -> if (body == null) throw UploadPaused() else throw BatchRejected()
                    401, 409 -> {
                        val raw = errorStream?.bufferedReader()?.use { it.readText() } ?: throw UploadPaused()
                        val code = JSONObject(raw).optJSONObject("error")?.optString("code")
                        if (responseCode == 401 && code == "invalid_access_token") throw InvalidUploadAccess()
                        if (responseCode == 409 && body != null &&
                            code in setOf("invalid_submission_state", "upload_deadline_passed")) throw ReadSubmission()
                        throw UploadPaused()
                    }
                    429, in 500..599 -> throw IOException("Video service unavailable")
                    else -> throw UploadPaused()
                }
            }
        }
    }
}
