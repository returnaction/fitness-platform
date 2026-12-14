package io.github.returnaction.fitness.mobile

internal data class CaptureProfile(
    val maxDurationSeconds: Int,
    val videoBitrate: Int = 2_000_000,
    val audioBitrate: Int = 96_000,
) {
    init {
        require(maxDurationSeconds > 0 && videoBitrate > 0 && audioBitrate > 0)
    }

    // 157.2 MB for the standard 600 s profile plus 92.8 MB of headroom.
    fun requiredBytes(): Long {
        val bits = (videoBitrate.toLong() + audioBitrate) * maxDurationSeconds
        return (bits + 7) / 8 + 92_800_000L
    }
}

internal enum class PreviewFailure {
    PERMISSION_DENIED, MICROPHONE_UNAVAILABLE, LOW_BATTERY, DEVICE_OVERHEATED,
    INSUFFICIENT_STORAGE, CAMERA_UNAVAILABLE,
}

internal class CapturePreflight(
    private val minBatteryPercent: Int,
    private val availableBytes: () -> Long,
) {
    fun check(
        profile: CaptureProfile,
        microphoneAvailable: Boolean,
        batteryPercent: Int,
        pluggedIn: Boolean,
        overheated: Boolean,
    ): PreviewFailure? = when {
        !microphoneAvailable -> PreviewFailure.MICROPHONE_UNAVAILABLE
        !pluggedIn && batteryPercent < minBatteryPercent -> PreviewFailure.LOW_BATTERY
        overheated -> PreviewFailure.DEVICE_OVERHEATED
        availableBytes() < profile.requiredBytes() -> PreviewFailure.INSUFFICIENT_STORAGE
        else -> null
    }
}
