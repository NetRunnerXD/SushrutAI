package ai.sushrut.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executor

/**
 * Routes a voice conversation so replies come out of the LOUDSPEAKER (or a headset the person connected), while the
 * phone's echo canceller can still remove the reply from the microphone.
 *
 * Call mode (MODE_IN_COMMUNICATION + voice-communication audio) is what lets the platform echo canceller see the
 * reply on most phones (Motorola included), but on its own it plays like a phone call: through the EARPIECE.
 * v5 asked for the speaker once and trusted the answer; on Sounak's phone the route still ended up on the earpiece.
 * Now the route is chosen explicitly (headset > loudspeaker, never the earpiece), verified after it is set, re-asserted
 * whenever the platform moves it back to the earpiece, and the player checks the device its track really plays on.
 * If the loudspeaker cannot be held in call mode, the conversation leaves call mode and plays as media on the
 * loudspeaker (the mic keeps the VOICE_COMMUNICATION source with AcousticEchoCanceler/NoiseSuppressor, and the
 * barge-in detector switches to its no-AEC threshold).
 * Every routing decision is logged under the SushrutAudio tag.
 */
object ConversationAudio {
    private const val TAG = "SushrutAudio"

    /** Audio usage for replies: voice communication while the call route is active, media otherwise. */
    @Volatile var usage: Int = AudioAttributes.USAGE_MEDIA
        private set

    /** True when the echo canceller can see the reply (call route active). */
    val echoCancelled: Boolean get() = usage == AudioAttributes.USAGE_VOICE_COMMUNICATION

    /** Human-readable current route, for logs. */
    @Volatile var route: String = "none"
        private set

    private var previousMode = AudioManager.MODE_NORMAL
    private var previousSpeaker = false
    private var active = false
    private var am: AudioManager? = null
    private var reasserts = 0
    private var listener: Any? = null   // AudioManager.OnCommunicationDeviceChangedListener on API 31+
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun start(context: Context) {
        if (active) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        this.am = am
        reasserts = 0
        runCatching {
            previousMode = am.mode
            @Suppress("DEPRECATION")
            previousSpeaker = am.isSpeakerphoneOn
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            active = true
            usage = AudioAttributes.USAGE_VOICE_COMMUNICATION
            if (!applyRoute(am, "start")) {
                Log.w(TAG, "call route would stay on the earpiece; playing as media on the loudspeaker instead")
                fallbackToMedia(am)
            }
            if (Build.VERSION.SDK_INT >= 31 && echoCancelled) watch(am)
        }.onFailure {
            Log.w(TAG, "could not set up the conversation route: ${it.message}")
            runCatching { am.mode = previousMode }
            usage = AudioAttributes.USAGE_MEDIA; route = "media (speaker)"; active = true
        }
    }

    @Synchronized
    fun stop(context: Context) {
        if (!active) return
        val am = this.am ?: context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                (listener as? AudioManager.OnCommunicationDeviceChangedListener)?.let { am.removeOnCommunicationDeviceChangedListener(it) }
                am.clearCommunicationDevice()
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = previousSpeaker
            am.mode = previousMode
        }
        listener = null
        Log.i(TAG, "route released (mode restored to $previousMode)")
        usage = AudioAttributes.USAGE_MEDIA
        route = "none"
        active = false
    }

    /** Called by the player when its track is up: if the reply is really on the earpiece, move it. */
    @Synchronized
    fun ensureNotEarpiece(routedType: Int?) {
        if (!active || routedType != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) return
        val am = am ?: return
        Log.w(TAG, "reply track is on the EARPIECE (route was $route); fixing")
        if (!echoCancelled || !applyRoute(am, "track on earpiece")) fallbackToMedia(am)
    }

    /** Headset if one is connected, otherwise the loudspeaker. Returns false if the earpiece would remain. */
    private fun applyRoute(am: AudioManager, why: String): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = am.availableCommunicationDevices
            val pick = PREFERRED.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
            val ok = pick != null && am.setCommunicationDevice(pick)
            val now = am.communicationDevice?.type
            route = "call → ${name(now)}"
            Log.i(TAG, "route ($why): available=${devices.map { name(it.type) }}, picked=${name(pick?.type)}, set=$ok, now=${name(now)}")
            // The platform may apply the device a moment later; only a confirmed earpiece counts as failure
            return ok && now != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        } else {
            @Suppress("DEPRECATION")
            val headset = am.isWiredHeadsetOn || am.isBluetoothScoOn
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = !headset
            @Suppress("DEPRECATION")
            val on = am.isSpeakerphoneOn
            route = if (headset) "call → headset" else "call → speaker"
            Log.i(TAG, "route ($why): headset=$headset, speakerphone=$on")
            return headset || on
        }
    }

    /** Leave call mode: replies play as media (the loudspeaker by default), the person still hears them. */
    private fun fallbackToMedia(am: AudioManager) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                (listener as? AudioManager.OnCommunicationDeviceChangedListener)?.let { am.removeOnCommunicationDeviceChangedListener(it) }
                am.clearCommunicationDevice()
            }
            listener = null
            am.mode = AudioManager.MODE_NORMAL
        }
        usage = AudioAttributes.USAGE_MEDIA
        route = "media (speaker)"
        Log.i(TAG, "route: media mode, usage=MEDIA, mic keeps VOICE_COMMUNICATION + AEC/NS effects")
    }

    /** Puts the loudspeaker back if the platform moves the call route to the earpiece mid-conversation. */
    private fun watch(am: AudioManager) {
        if (Build.VERSION.SDK_INT < 31) return
        val l = AudioManager.OnCommunicationDeviceChangedListener { device ->
            synchronized(this) {
                if (!active || !echoCancelled) return@synchronized
                Log.i(TAG, "communication device changed → ${name(device?.type)}")
                if (device?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                    if (++reasserts <= 3) main.post { synchronized(this) { if (active && echoCancelled && !applyRoute(am, "re-assert #$reasserts")) fallbackToMedia(am) } }
                    else fallbackToMedia(am)
                } else route = "call → ${name(device?.type)}"
            }
        }
        am.addOnCommunicationDeviceChangedListener(Executor { it.run() }, l)
        listener = l
    }

    private fun name(type: Int?): String = when (type) {
        null -> "none"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt-sco"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bt-a2dp"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired-headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired-headphones"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb-headset"
        else -> if (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) "ble-headset" else "type$type"
    }

    /** Headsets first (the person chose them), then the loudspeaker — never the earpiece. */
    private val PREFERRED = buildList {
        add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        if (Build.VERSION.SDK_INT >= 31) { add(AudioDeviceInfo.TYPE_BLE_HEADSET) }
        add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        add(AudioDeviceInfo.TYPE_USB_HEADSET)
        add(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }
}
