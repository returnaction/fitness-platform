import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import java.util.UUID

/** Независимая запись полей по TVP1 из примеров 029, без Android и сети. */
object KotlinVectors {
    private fun JsonObject.text(name: String) = get(name).asString
    private fun JsonObject.bytes(name: String) = Base64.getUrlDecoder().decode(text(name))
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun DataOutputStream.uuid(value: String) {
        val id = UUID.fromString(value)
        writeLong(id.mostSignificantBits)
        writeLong(id.leastSignificantBits)
    }

    private fun DataOutputStream.commitment(body: JsonObject) {
        writeInt(body["partNumber"].asInt)
        writeLong(body["sizeBytes"].asLong)
        writeInt(body["durationMs"].asInt)
        write(body.bytes("sha256"))
        val hasPrevious = !body["previousCommitmentHash"].isJsonNull
        writeBoolean(hasPrevious)
        if (hasPrevious) write(body.bytes("previousCommitmentHash"))
    }

    private fun DataOutputStream.manifest(value: JsonObject) {
        uuid(value.text("attemptId"))
        uuid(value.text("deviceId"))
        uuid(value.text("finalPromptId"))
        writeInt(value["mediaPartCount"].asInt)
        writeLong(value["totalDurationMs"].asLong)
        writeLong(value["totalBytes"].asLong)
        write(value.bytes("lastCommitmentHash"))
        val parts = value.getAsJsonArray("parts")
        writeInt(parts.size())
        parts.forEach {
            writeInt(it.asJsonObject["partNumber"].asInt)
            write(it.asJsonObject.bytes("commitmentHash"))
        }
    }

    fun encode(example: JsonObject, request: JsonObject): ByteArray {
        val result = ByteArrayOutputStream()
        val path = request.text("path").split('/')
        val operation = request["operation"].asInt
        val body = request["body"].takeUnless { it.isJsonNull }?.asJsonObject
        DataOutputStream(result).use {
            when (operation) {
                3 -> {
                    it.writeBytes("VIDEO_PROOF_DEVICE_REGISTRATION_V1")
                    it.uuid(requireNotNull(body).text("registrationChallengeId"))
                    it.write(example.bytes("challenge"))
                    it.write(hash(example.bytes("publicKeySpki")))
                }
                5, 6, 7, 8, 10 -> {
                    val tag = when (operation) {
                        5 -> "CAPTURE_START"
                        6 -> "PROMPT_COMPLETE"
                        7 -> "COMMITMENT"
                        8 -> "FINAL_PROMPT"
                        else -> "ABORT"
                    }
                    it.writeBytes("VIDEO_PROOF_${tag}_V1")
                    it.uuid(path[5])
                    if (operation == 6) it.uuid(path[7])
                    it.uuid(example.text("deviceId"))
                    if (operation == 7) it.commitment(requireNotNull(body))
                    if (operation == 10) it.writeBytes(requireNotNull(body).text("reason"))
                }
                9 -> {
                    it.writeBytes("VIDEO_PROOF_FINISH_V1")
                    it.manifest(requireNotNull(body).getAsJsonObject("manifest"))
                }
                in 11..14 -> {
                    it.writeBytes("VIDEO_PROOF_REQUEST_V1")
                    it.writeByte(operation)
                    it.uuid(request.getAsJsonObject("headers").text("X-Device-Id"))
                    it.uuid(path[5])
                    it.write(hash(request.text("rawBody").toByteArray()))
                }
                else -> error("Unknown operation")
            }
        }
        return result.toByteArray()
    }

    fun sign(message: ByteArray, key: PrivateKey): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(message)
            sign()
        }

    fun verify(message: ByteArray, signature: ByteArray, key: PublicKey): Boolean =
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(message)
            verify(signature)
        }
}
