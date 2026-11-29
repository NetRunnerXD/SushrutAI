package ai.sushrut.voice

/** Speech-to-text for one finished utterance (16 kHz mono PCM16). */
interface Transcriber {
    val name: String
    suspend fun transcribe(pcm: ShortArray, lang: String): Transcript
}

data class Transcript(val text: String, val lang: String? = null, val lowConfidence: Boolean = false)

/** Text-to-speech that returns audio (WAV), or null when this engine has no voice for [lang] (device TTS then speaks). */
interface Synthesizer {
    val name: String
    suspend fun synthesize(text: String, lang: String): ByteArray?
}

class SpeechUnavailable(message: String) : Exception(message)
