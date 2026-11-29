package ai.sushrut.voice

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Decides which Gemini Live audio is played, turn after turn (pure: unit-tested across many turns).
 *
 * The gate is closed only to drop the rest of a generation the person talked over (a barge-in) or after a
 * session pause. It reopens at every boundary of a model turn: a server Interrupted or TurnComplete ends the old
 * generation, so the next audio is a NEW model turn and is always played in native mode. The person's new words
 * (Heard) and our own text turns ([onOwnTurn]) open it as well.
 *
 * v5.1 bug: audio was also dropped whenever the UI state was INTERRUPTED. A barge-in or server interrupt during a
 * reply put the state there, and only the arrival of played audio could move it out (UtteranceReady), which the drop
 * itself prevented: every later reply was silent. Usually it struck on the 3rd reply, once the loudspeaker's echo
 * or a context note interrupted a reply. The UI state no longer gates audio; only [paused] does.
 */
class LiveAudioGate(
    private val native: Boolean,
    private val open: AtomicBoolean = AtomicBoolean(false),
    private val log: (String) -> Unit = {},
) {
    /** Model turns that have started playing so far. */
    var turns = 0
        private set
    /** A model turn is streaming (audio arrived since the last boundary). */
    var inTurn = false
        private set
    /** The person talked over the current generation: its remaining audio is dropped until the server ends it. */
    var bargedIn = false
        private set
    var dropped = 0
        private set

    val isOpen: Boolean get() = open.get()

    init { if (native) open.set(true) }

    fun set(value: Boolean) = open.set(value)

    /** The person's words were transcribed (a new turn from them): its answer may play. */
    fun onHeard() { if (native) { open.set(true) } }

    /** Our own text turn (safety message, follow-up question): its answer must be heard. */
    fun onOwnTurn() { open.set(true); bargedIn = false }

    /** The phone detected the person talking over the reply: drop the rest of this generation. */
    fun onBargeIn() { open.set(false); bargedIn = true; log("gate closed: barge-in during model turn #$turns") }

    /** The server stopped the generation: whatever comes next belongs to a new answer. */
    fun onServerInterrupted() { endTurn("server interrupted") }

    /** The server finished the generation (also after tool-only turns). */
    fun onTurnComplete() { endTurn("turn complete") }

    /** The session was paused by the person (or lost audio focus to a call): nothing plays until resumed. */
    fun onPause() { open.set(false) }
    fun onResume() { if (native) open.set(true) }

    private fun endTurn(why: String) {
        if (inTurn || bargedIn) log("model turn #$turns ended ($why); gate ${if (native) "open" else "unchanged"} for the next one")
        inTurn = false
        bargedIn = false
        if (native) open.set(true)
    }

    /**
     * An audio chunk arrived. Returns true when it should be played; [newTurn] is invoked with the turn number when it
     * is the first chunk of a new model turn.
     */
    fun accept(paused: Boolean, newTurn: (Int) -> Unit = {}): Boolean {
        if (paused || !open.get()) {
            if (dropped++ % 25 == 0) log("live audio dropped: gate=${open.get()} paused=$paused bargedIn=$bargedIn turn=#$turns")
            return false
        }
        if (!inTurn) { inTurn = true; turns++; newTurn(turns) }
        return true
    }
}
