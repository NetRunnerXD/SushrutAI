package ai.sushrut.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Routes a voice conversation like a call, so the phone's echo canceller can remove the reply from the microphone.
 *
 * Replies used to play as "assistant" audio. On many phones (Motorola included) the echo canceller only knows about
 * call audio, so the mic heard the readout at full volume: the app took it for the person interrupting and stopped
 * the reply, and Gemini Live heard itself and cancelled its own answer. In call mode the reply goes to a headset when
 * one is connected, otherwise to the loudspeaker (not the earpiece), and the players use voice-communication audio.
 */
object ConversationAudio {
    /** Audio usage for replies: voice communication while the conversation route is active. */
    @Volatile var usage: Int = AudioAttributes.USAGE_ASSISTANT
        private set

    /** True when the echo canceller can see the reply (call route active). */
    val echoCancelled: Boolean get() = usage == AudioAttributes.USAGE_VOICE_COMMUNICATION

    private var previousMode = AudioManager.MODE_NORMAL
    private var active = false

    @Synchronized
    fun start(context: Context) {
        if (active) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            previousMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val routed = if (Build.VERSION.SDK_INT >= 31) {
                val devices = am.availableCommunicationDevices
                val pick = PREFERRED.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
                pick != null && am.setCommunicationDevice(pick)
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = !(am.isWiredHeadsetOn || am.isBluetoothScoOn)
                true
            }
            if (routed) {
                usage = AudioAttributes.USAGE_VOICE_COMMUNICATION
                active = true
            } else {
                am.mode = previousMode
            }
        }.onFailure { usage = AudioAttributes.USAGE_ASSISTANT }
    }

    @Synchronized
    fun stop(context: Context) {
        if (!active) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            am.mode = previousMode
        }
        usage = AudioAttributes.USAGE_ASSISTANT
        active = false
    }

    /** Headsets first (the person chose them), then the loudspeaker — never the earpiece. */
    private val PREFERRED = buildList {
        add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        if (Build.VERSION.SDK_INT >= 31) { add(AudioDeviceInfo.TYPE_BLE_HEADSET) }
        add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_USB_HEADSET)
        add(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
