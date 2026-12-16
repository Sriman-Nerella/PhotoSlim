package com.photoslim.convert

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat

/**
 * Reports which encoder HeifWriter can use. HeifWriter prefers a dedicated HEIC image
 * encoder and otherwise uses an HEVC video encoder in constant-quality mode.
 */
object HeicCapability {

    data class Info(val supported: Boolean, val encoderName: String?, val kind: String)

    fun detect(): Info {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
        codecs.firstOrNull { supports(it, MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC) }?.let {
            return Info(true, it.name, "HEIC image encoder")
        }
        codecs.firstOrNull { supports(it, MediaFormat.MIMETYPE_VIDEO_HEVC) && hevcCq(it) }?.let {
            return Info(true, it.name, "HEVC encoder (CQ)")
        }
        codecs.firstOrNull { supports(it, MediaFormat.MIMETYPE_VIDEO_HEVC) }?.let {
            return Info(true, it.name, "HEVC encoder (no CQ mode, quality may vary)")
        }
        return Info(false, null, "No HEIC or HEVC encoder on this device")
    }

    private fun supports(info: MediaCodecInfo, mime: String) =
        info.supportedTypes.any { it.equals(mime, ignoreCase = true) }

    private fun hevcCq(info: MediaCodecInfo): Boolean = runCatching {
        info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).encoderCapabilities
            ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ) == true
    }.getOrDefault(false)
}
