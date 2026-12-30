package dev.streamdl.app.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** What the sound goes to, as far as it matters for how late it is there: Bluetooth, or anything else. [onChange] gets its [name]. */
internal class SoundOutput(context: Context, private val onChange: (String) -> Unit) : AudioDeviceCallback() {
    private val audio = context.getSystemService(AudioManager::class.java)

    /** As the settings know it ([PlayerPrefs.soundDelay]). */
    val name: String
        get() = if (audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().any { it.type in WIRELESS }) "bluetooth" else "other"

    private var last: String? = null

    /** [onChange] is called now, and each time it is another one. */
    fun watch() {
        look()
        audio?.registerAudioDeviceCallback(this, null)
    }

    fun leave() {
        audio?.unregisterAudioDeviceCallback(this)
    }

    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = look()
    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = look()

    private fun look() {
        val now = name
        if (now == last) return
        last = now
        onChange(now)
    }

    private companion object {
        /** (An older Android does not know all of them, and never names those.) */
        val WIRELESS = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }
}
