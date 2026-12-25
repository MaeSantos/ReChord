/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.music.bitchord.playback.audio

import android.media.AudioFormat
import com.music.bitchord.data.settings.BitPerfectMode
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.data.settings.WiredHiResDriver
import com.music.bitchord.playback.AudioRouting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEndpointRegistryTest {

    @Test
    fun android14UsbNeverSilentlyHijacksDirectUsb() {
        val mode = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_ANDROID,
            wiredHiResDriver = WiredHiResDriver.AUTO,
            selectedOutputKind = null,
            hasUsbDirectDevice = true,
            hasAndroidUsbDevice = false,
            hasWiredHiResDevice = false,
            hasBluetoothOutput = false,
            sdkInt = 34,
        )
        assertEquals(BitPerfectMode.OFF, mode)
    }

    @Test
    fun android14UsbActivatesWhenAndroidUsbDevicePresent() {
        val mode = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_ANDROID,
            wiredHiResDriver = WiredHiResDriver.AUTO,
            selectedOutputKind = null,
            hasUsbDirectDevice = true,
            hasAndroidUsbDevice = true,
            hasWiredHiResDevice = false,
            hasBluetoothOutput = false,
            sdkInt = 34,
        )
        assertEquals(BitPerfectMode.USB_ANDROID, mode)
    }

    @Test
    fun android14DirectUsbOptInWorks() {
        val mode = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_DIRECT,
            wiredHiResDriver = WiredHiResDriver.AUTO,
            selectedOutputKind = null,
            hasUsbDirectDevice = true,
            hasAndroidUsbDevice = true,
            hasWiredHiResDevice = false,
            hasBluetoothOutput = false,
            sdkInt = 34,
        )
        assertEquals(BitPerfectMode.USB_DIRECT, mode)
    }

    @Test
    fun dapWiredHiResEngagesAutoAndRespectsStandardAudioTrackOverride() {
        val autoMode = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_DIRECT,
            wiredHiResDriver = WiredHiResDriver.AUTO,
            selectedOutputKind = null,
            hasUsbDirectDevice = false,
            hasAndroidUsbDevice = false,
            hasWiredHiResDevice = true,
            hasBluetoothOutput = false,
            sdkInt = 31,
        )
        assertEquals(BitPerfectMode.DAP_EXCLUSIVE, autoMode)

        val standardOverride = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_DIRECT,
            wiredHiResDriver = WiredHiResDriver.STANDARD_AUDIO_TRACK,
            selectedOutputKind = null,
            hasUsbDirectDevice = false,
            hasAndroidUsbDevice = false,
            hasWiredHiResDevice = true,
            hasBluetoothOutput = false,
            sdkInt = 31,
        )
        assertEquals(BitPerfectMode.OFF, standardOverride)

        val directPcmApi29 = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_DIRECT,
            wiredHiResDriver = WiredHiResDriver.DIRECT_PCM,
            selectedOutputKind = null,
            hasUsbDirectDevice = false,
            hasAndroidUsbDevice = false,
            hasWiredHiResDevice = true,
            hasBluetoothOutput = false,
            sdkInt = 29,
        )
        assertEquals(BitPerfectMode.DAP_EXCLUSIVE, directPcmApi29)

        val directPcmApi28 = AudioPathPlanner.resolveEffectiveBitPerfectMode(
            configuredMode = BitPerfectMode.USB_DIRECT,
            wiredHiResDriver = WiredHiResDriver.DIRECT_PCM,
            selectedOutputKind = null,
            hasUsbDirectDevice = false,
            hasAndroidUsbDevice = false,
            hasWiredHiResDevice = true,
            hasBluetoothOutput = false,
            sdkInt = 28,
        )
        assertEquals(BitPerfectMode.OFF, directPcmApi28)
    }

    @Test
    fun theNewestConnectionTakesOverUnlessAnOutputIsPicked() {
        fun mode(newest: AudioRouting.Kind?, picked: AudioRouting.Kind? = null) =
            AudioPathPlanner.resolveEffectiveBitPerfectMode(
                configuredMode = BitPerfectMode.USB_DIRECT,
                wiredHiResDriver = WiredHiResDriver.AUTO,
                selectedOutputKind = picked,
                hasUsbDirectDevice = true,
                hasAndroidUsbDevice = false,
                hasWiredHiResDevice = true,
                hasBluetoothOutput = true,
                sdkInt = 31,
                newestOutputKind = newest,
            )
        // Order unknown: the USB DAC leads.
        assertEquals(BitPerfectMode.USB_DIRECT, mode(newest = null))
        assertEquals(BitPerfectMode.USB_DIRECT, mode(newest = AudioRouting.Kind.USB))
        assertEquals(BitPerfectMode.OFF, mode(newest = AudioRouting.Kind.BLUETOOTH))
        assertEquals(BitPerfectMode.DAP_EXCLUSIVE, mode(newest = AudioRouting.Kind.WIRED))
        assertEquals(BitPerfectMode.USB_DIRECT, mode(AudioRouting.Kind.BLUETOOTH, picked = AudioRouting.Kind.USB))
    }

    @Test
    fun floatOutputPreservesHiResOnDapUsbAndLdacWhileKeepingSpeakerAndPcm16Safe() {
        // Phone speaker always stays 16-bit
        assertFalse(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisedEncodings = intArrayOf(AudioFormat.ENCODING_PCM_FLOAT),
                directFloatSupported = true,
                directPcm24Or32Supported = true,
                bluetoothCodecBitDepth = null,
            ),
        )
        // DAP wired 4.4mm with Direct 24/32-bit preserves Float32 in AUTO
        assertTrue(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.AUTO,
                routeKind = AudioRouting.Kind.WIRED,
                advertisedEncodings = intArrayOf(),
                directFloatSupported = false,
                directPcm24Or32Supported = true,
                bluetoothCodecBitDepth = null,
            ),
        )
        // USB DAC advertising 32-bit preserves Float32 in AUTO and FLOAT_32
        assertTrue(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.AUTO,
                routeKind = AudioRouting.Kind.USB,
                advertisedEncodings = intArrayOf(AudioFormat.ENCODING_PCM_32BIT),
                directFloatSupported = false,
                directPcm24Or32Supported = false,
                bluetoothCodecBitDepth = null,
            ),
        )
        // Explicit 16-bit always stays 16-bit
        assertFalse(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.WIRED,
                advertisedEncodings = intArrayOf(AudioFormat.ENCODING_PCM_FLOAT),
                directFloatSupported = true,
                directPcm24Or32Supported = true,
                bluetoothCodecBitDepth = null,
            ),
        )
        // Bluetooth LDAC 24-bit uses Float32; AAC 16-bit stays 16-bit
        assertTrue(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.AUTO,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisedEncodings = intArrayOf(),
                directFloatSupported = false,
                directPcm24Or32Supported = false,
                bluetoothCodecBitDepth = 24,
            ),
        )
        assertFalse(
            AudioPathPlanner.shouldEnableFloatOutput(
                requestedMode = OutputPcmMode.AUTO,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisedEncodings = intArrayOf(),
                directFloatSupported = false,
                directPcm24Or32Supported = false,
                bluetoothCodecBitDepth = 16,
            ),
        )
    }

    @Test
    fun carProjectionRequiresBothCarModeAndRemoteSubmixAndDisablesPlanner() {
        // Android Auto projection (UI_MODE_TYPE_CAR + TYPE_REMOTE_SUBMIX) disables bit-perfect.
        assertTrue(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_CAR,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
            ),
        )
        // Normal-mode screen recording / Live Caption (REMOTE_SUBMIX without car mode) does NOT disable bit-perfect.
        assertFalse(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_NORMAL,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
            ),
        )
        // Standalone car head unit or car launcher (car mode without REMOTE_SUBMIX) still allows USB/wired DACs.
        assertFalse(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_CAR,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
            ),
        )
        assertFalse(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_CAR,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_USB_DEVICE),
            ),
        )
        val plan = com.music.bitchord.playback.audio.bitperfect.route.OutputRoutePlanner.plan(
            com.music.bitchord.playback.audio.bitperfect.route.RoutingInputs(
                settings = com.music.bitchord.playback.audio.bitperfect.route.SettingsSnapshot(
                    mode = BitPerfectMode.USB_DIRECT,
                    wiredDriver = WiredHiResDriver.AUTO,
                    convert = false,
                ),
                device = com.music.bitchord.playback.audio.bitperfect.route.DeviceSnapshot(
                    sdkInt = 34,
                    usbDirect = com.music.bitchord.playback.audio.bitperfect.route.UsbDirectSnapshot(
                        attachment = "usb:1",
                        permitted = true,
                        formatSupported = true,
                        volumeMode = com.music.bitchord.playback.audio.bitperfect.UsbVolumeMode.HARDWARE,
                    ),
                    isCarProjection = true,
                ),
                format = com.music.bitchord.playback.audio.bitperfect.route.StreamFormat(44_100, 2, 16),
            ),
        )
        assertEquals(BitPerfectMode.OFF, plan.mode)
        assertTrue(plan.candidates.isEmpty())
    }

    @Test
    fun carProjectionCoversWiredUsbAccessoryAndCompanionControllerWithoutLockingHomeDacs() {
        // Wired Android Auto (UI_MODE_TYPE_CAR + TYPE_USB_ACCESSORY) disables bit-perfect.
        assertTrue(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_CAR,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY),
            ),
        )
        // Wireless Android Auto before REMOTE_SUBMIX appears: UI_MODE_TYPE_CAR + companion controller.
        assertTrue(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_CAR,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                autoCompanionConnected = true,
            ),
        )
        // Lingering background gearhead controller AFTER leaving the car (UI_MODE_TYPE_NORMAL)
        // must NOT lock out home USB DACs.
        assertFalse(
            AudioPathPlanner.isCarProjectionRoute(
                uiModeType = android.content.res.Configuration.UI_MODE_TYPE_NORMAL,
                outputDeviceTypes = listOf(android.media.AudioDeviceInfo.TYPE_USB_DEVICE),
                autoCompanionConnected = true,
            ),
        )
        // TYPE_USB_ACCESSORY is never classified as Kind.USB (only real UAC USB DACs are).
        assertEquals(null, AudioRouting.kindOf(android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY))
    }

    @Test
    fun remoteSpeakerActiveIsolatesCastAndWearOsFromExclusiveRoutePlanner() {
        val plan = com.music.bitchord.playback.audio.bitperfect.route.OutputRoutePlanner.plan(
            com.music.bitchord.playback.audio.bitperfect.route.RoutingInputs(
                settings = com.music.bitchord.playback.audio.bitperfect.route.SettingsSnapshot(
                    mode = BitPerfectMode.USB_DIRECT,
                    wiredDriver = WiredHiResDriver.AUTO,
                    convert = true,
                ),
                device = com.music.bitchord.playback.audio.bitperfect.route.DeviceSnapshot(
                    sdkInt = 34,
                    usbDirect = com.music.bitchord.playback.audio.bitperfect.route.UsbDirectSnapshot(
                        attachment = "usb:1",
                        permitted = true,
                        formatSupported = true,
                        volumeMode = com.music.bitchord.playback.audio.bitperfect.UsbVolumeMode.HARDWARE,
                    ),
                    wired = com.music.bitchord.playback.audio.bitperfect.route.WiredSnapshot(
                        attachment = "wired:1",
                        directDepths = mapOf(44_100 to setOf(24)),
                    ),
                    remoteSpeakerActive = true,
                ),
                format = com.music.bitchord.playback.audio.bitperfect.route.StreamFormat(44_100, 2, 16),
            ),
        )
        assertEquals(BitPerfectMode.OFF, plan.mode)
        assertTrue(plan.candidates.isEmpty())
    }

    @Test
    fun usbCChargerDockAndUnroutedWiredSinksDoNotMasqueradeAsWiredHeadphones() {
        // USB-C chargers on many OEM HALs expose TYPE_DOCK or TYPE_DOCK_ANALOG.
        assertFalse(AudioRouting.isExplicitWiredType(android.media.AudioDeviceInfo.TYPE_DOCK))
        assertFalse(AudioRouting.isExplicitWiredType(android.media.AudioDeviceInfo.TYPE_DOCK_ANALOG))
        assertEquals(null, AudioRouting.kindOf(android.media.AudioDeviceInfo.TYPE_DOCK))
        assertEquals(null, AudioRouting.kindOf(android.media.AudioDeviceInfo.TYPE_DOCK_ANALOG))

        // Real wired headphones remain explicitly wired.
        assertTrue(AudioRouting.isExplicitWiredType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(AudioRouting.isExplicitWiredType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(AudioRouting.Kind.WIRED, AudioRouting.kindOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES))

        // Charging a speakerless DAP via USB-C (TYPE_DOCK) must not disable its built-in DAC promotion.
        val dapCharging = listOf(
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            android.media.AudioDeviceInfo.TYPE_DOCK,
        )
        assertEquals(
            AudioRouting.Kind.WIRED,
            AudioRouting.kindOfType(
                type = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                allTypes = dapCharging,
                speakerlessDap = true,
            ),
        )

        // API 33+ active media route guard: only ignore explicit wired sinks when Android routes
        // USAGE_MEDIA exclusively to the built-in speaker.
        assertTrue(
            AudioRouting.shouldIgnoreExplicitWired(
                listOf(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            ),
        )
        assertFalse(AudioRouting.shouldIgnoreExplicitWired(null))
        assertFalse(AudioRouting.shouldIgnoreExplicitWired(emptyList()))
        assertFalse(
            AudioRouting.shouldIgnoreExplicitWired(
                listOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
            ),
        )
        assertFalse(
            AudioRouting.shouldIgnoreExplicitWired(
                listOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        assertFalse(
            AudioRouting.shouldIgnoreExplicitWired(
                listOf(
                    android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                ),
            ),
        )
    }

    @Test
    fun unroutedWiredTrackerKeepsPhantomHiddenAcrossBluetoothAndUnplugWhilePreservingRealHeadphones() {
        val tracker = AudioRouting.UnroutedWiredTracker()
        val speaker = 1 to android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val phantomWired = 42 to android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
        val bluetooth = 77 to android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val realHeadphones = 99 to android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES

        // 1. Charger plugs in on speaker: phantom wired sink is hidden and marked.
        val hiddenOnSpeaker = tracker.hiddenIds(
            devices = listOf(speaker, phantomWired),
            mediaRoutedTypes = setOf(speaker.second),
        )
        assertEquals(setOf(phantomWired.first), hiddenOnSpeaker)
        assertTrue(tracker.isMarkedUnrouted(phantomWired.first))

        // 2. Bluetooth connects while charger stays plugged in: phantom MUST stay hidden so it never
        //    appears as a new wired arrival or steals playback from Bluetooth.
        val hiddenOnBluetooth = tracker.hiddenIds(
            devices = listOf(speaker, phantomWired, bluetooth),
            mediaRoutedTypes = setOf(bluetooth.second),
        )
        assertEquals(setOf(phantomWired.first), hiddenOnBluetooth)
        assertTrue(tracker.isMarkedUnrouted(phantomWired.first))

        // 3. Charger unplugs, and an unrelated output query runs BEFORE onAudioDevicesRemoved:
        //    the unrouted mark must survive until consumeUnrouted() reads and clears it.
        val hiddenAfterUnplug = tracker.hiddenIds(
            devices = listOf(speaker, bluetooth),
            mediaRoutedTypes = setOf(bluetooth.second),
        )
        assertTrue(hiddenAfterUnplug.isEmpty())
        assertTrue(tracker.isMarkedUnrouted(phantomWired.first))
        assertEquals(setOf(phantomWired.first), tracker.consumeUnrouted(listOf(phantomWired.first)))
        assertFalse(tracker.isMarkedUnrouted(phantomWired.first))

        // 4. Real 3.5mm headphones plug in and Android routes media to them: visible and recorded as routed.
        val hiddenOnRealWired = tracker.hiddenIds(
            devices = listOf(speaker, realHeadphones),
            mediaRoutedTypes = setOf(realHeadphones.second),
        )
        assertTrue(hiddenOnRealWired.isEmpty())
        assertFalse(tracker.isMarkedUnrouted(realHeadphones.first))

        // 5. User switches OS Media Output to speaker while real headphones remain plugged in:
        //    already-routed headphones stay visible in the picker so the user can switch back.
        val hiddenAfterOsSpeakerSwitch = tracker.hiddenIds(
            devices = listOf(speaker, realHeadphones),
            mediaRoutedTypes = setOf(speaker.second),
        )
        assertTrue(hiddenAfterOsSpeakerSwitch.isEmpty())
        assertFalse(tracker.isMarkedUnrouted(realHeadphones.first))

        // 6. Late-settling real headphone: briefly seen on speaker, then Android routes media to it -> unhidden.
        val lateReal = 105 to android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        assertEquals(
            setOf(lateReal.first),
            tracker.hiddenIds(
                devices = listOf(speaker, lateReal),
                mediaRoutedTypes = setOf(speaker.second),
            ),
        )
        assertTrue(
            tracker.hiddenIds(
                devices = listOf(speaker, lateReal),
                mediaRoutedTypes = setOf(lateReal.second),
            ).isEmpty(),
        )
        assertFalse(tracker.isMarkedUnrouted(lateReal.first))
    }
}
