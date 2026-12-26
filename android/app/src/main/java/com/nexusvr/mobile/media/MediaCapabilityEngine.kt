package com.nexusvr.mobile.media

import android.media.MediaCodecList
import android.os.Build

data class DecoderCapability(
    val codecLabel: String,
    val mimeType: String,
    val decoderName: String,
    val isHardwareAccelerated: Boolean
)

/**
 * Media Engine hardware decoder inspector.
 * Inspects Android MediaCodecList for zero-copy hardware video decoding support.
 */
class MediaCapabilityEngine {

    fun inspectHardwareDecoders(): List<DecoderCapability> {
        val targetMimes = listOf(
            "video/avc" to "H.264 (AVC)",
            "video/hevc" to "H.265 (HEVC)",
            "video/av01" to "AV1"
        )
        val allCodecs = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        val results = mutableListOf<DecoderCapability>()

        for ((mime, label) in targetMimes) {
            val matching = allCodecs.filter { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            for (info in matching) {
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    !info.name.startsWith("OMX.google.", ignoreCase = true) &&
                        !info.name.startsWith("c2.android.", ignoreCase = true)
                }
                results.add(
                    DecoderCapability(
                        codecLabel = label,
                        mimeType = mime,
                        decoderName = info.name,
                        isHardwareAccelerated = isHw
                    )
                )
            }
        }
        return results.sortedByDescending { it.isHardwareAccelerated }
    }
}
