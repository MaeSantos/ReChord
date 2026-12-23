package com.music.bitchord.playback.audio.bitperfect.route

import android.os.Build

/** Per-device quirks as data, so a new one never becomes a branch in the planner. */
internal data class DeviceProfile(
    /** Direct PCM depths to try first; null keeps the default ladder. */
    val depthOrder: List<Int>? = null,
    /** Prefer Direct PCM ahead of AAudio Exclusive in AUTO mode (e.g. LG Quad DAC ESS HAL). */
    val preferDirectPcm: Boolean = false,
    /** How long an AudioTrack may go without presenting frames before the route is abandoned. */
    val progressTimeoutMs: Long = 1_500L,
    /**
     * Whether Direct PCM may probe and open `ENCODING_PCM_FLOAT` as a 24-bit container.
     * False on devices whose `direct_pcm` HAL only accepts integer PCM (e.g. LG Quad DAC).
     */
    val allowFloatDirectPcm: Boolean = true,
)

internal object DeviceProfiles {
    /** Keyed by Android USB product name. Empty: the default ladder fits every USB DAC seen so far. */
    private val usbOverrides = emptyMap<String, DeviceProfile>()

    /**
     * LG Quad DAC phones expose ESS `direct_pcm` on integer PCM only (`PCM_16_BIT`,
     * `PCM_8_24_BIT`, `PCM_24_BIT_PACKED`, `PCM_32_BIT` — verified on LM-V500N audio policy),
     * never `PCM_FLOAT`. On Android 12+ (API 31+), widening 16-bit losslessly to integer 24/32-bit
     * avoids the 48 kHz primary mixer; on Android 10-11 (API 29-30), public `AudioFormat` lacks
     * integer 24/32-bit encodings so `PCM_FLOAT` must stay disabled to prevent silent mixer fallback.
     */
    private val LG_QUAD_DAC_PROFILE = DeviceProfile(
        depthOrder = listOf(24, 32, 16),
        preferDirectPcm = true,
        progressTimeoutMs = 2_000L,
        allowFloatDirectPcm = false,
    )

    /** Dedicated Android Hi-Res DAPs expose `direct_pcm` HALs and often omit AAudio Exclusive. */
    private val ANDROID_DAP_PROFILE = DeviceProfile(
        depthOrder = null,
        preferDirectPcm = true,
        progressTimeoutMs = 2_500L,
    )

    private val LG_QUAD_DAC_MODEL_PREFIXES = listOf(
        "LGM-V30", "LG-H93", "H930", "H931", "H932", "H933",
        "LG-VS996", "VS996", "LG-US998", "US998", "LG-LS998", "LS998", "LG-AS998", "AS998",
        "LM-V35", "LM-V40", "LM-V50", "LM-V51", "LM-V60",
        "LM-G71", "LM-G81", "LM-G82", "LM-G85",
    )

    private val DAP_MANUFACTURERS = setOf("FIIO", "HIBY", "SHANLING", "IBASSO", "CAYIN", "ASTELL&KERN")

    fun forUsbOutput(productName: String): DeviceProfile = usbOverrides[productName] ?: DeviceProfile()

    fun forWiredJack(
        productName: String,
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
    ): DeviceProfile {
        val mfg = manufacturer.trim().uppercase()
        val mdl = model.trim().uppercase()
        if ((mfg == "LGE" || mfg == "LG" || mfg.startsWith("LG ")) &&
            LG_QUAD_DAC_MODEL_PREFIXES.any { mdl.startsWith(it) }
        ) {
            return LG_QUAD_DAC_PROFILE
        }
        if (mfg in DAP_MANUFACTURERS || (mfg == "SONY" && mdl.startsWith("NW-"))) {
            return ANDROID_DAP_PROFILE
        }
        return usbOverrides[productName] ?: DeviceProfile()
    }
}
