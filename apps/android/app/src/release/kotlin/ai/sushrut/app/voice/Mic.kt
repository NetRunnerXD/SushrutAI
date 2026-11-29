package ai.sushrut.app.voice

import ai.sushrut.voice.AndroidMic
import ai.sushrut.voice.MicSource
import android.content.Context

/** Release builds always use the real microphone. */
@Suppress("UNUSED_PARAMETER")
fun micSource(context: Context): MicSource = AndroidMic()
