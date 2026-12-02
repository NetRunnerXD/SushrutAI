package ai.sushrut.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seen on the phone: gemini-3.8-live typed as the text model made every written answer fail. */
class ModelSettingsTest {
    @Test fun `live models are recognised`() {
        assertTrue(AppSettings.isLiveModel("gemini-3.8-live"))
        assertTrue(AppSettings.isLiveModel(" Gemini-2.5-Flash-Native-Audio-Preview "))
        assertFalse(AppSettings.isLiveModel("gemini-3.8-flash"))
    }

    @Test fun `a live model never becomes the text model`() {
        assertEquals(AppSettings.DEFAULT_GEMINI_MODEL, AppSettings.usableModel("gemini-3.8-live"))
        assertEquals(AppSettings.DEFAULT_GEMINI_MODEL, AppSettings.usableModel(" gemini-3.8-pro "))
        assertEquals(AppSettings.DEFAULT_GEMINI_MODEL, AppSettings.usableModel("gemini-2.5-flash"))   // retired
        assertEquals("gemini-3.5-flash-lite", AppSettings.usableModel("Gemini 3.5 Flash Lite"))
    }

    /** Google closes the Live connection at setup for these ("unexpected model name format"). */
    @Test fun `typed model names are tidied or refused`() {
        assertEquals("gemini-3.8-live", AppSettings.usableLiveModel("Gemini 3.8-live"))
        assertEquals("gemini-3.8-live", AppSettings.usableLiveModel(" gemini-3.8-live "))
        assertEquals("gemini-3.8-live", AppSettings.usableLiveModel("models/gemini-3.8-live"))
        assertEquals(AppSettings.DEFAULT_LIVE_MODEL, AppSettings.usableLiveModel("gemini-3.8-live!"))
        assertEquals(AppSettings.DEFAULT_GEMINI_MODEL, AppSettings.usableModel("Gemini 3.1 Flash Lite"))
        assertEquals(AppSettings.DEFAULT_GEMINI_MODEL, AppSettings.usableModel("gemini/3.8"))
        assertEquals(AppSettings.FLASH_LIVE_MODEL, AppSettings.usableLiveModel("gemini-3.1-flash-live-preview"))
    }

    @Test fun `a live name stored in the text box moves to the voice model`() {
        assertEquals(AppSettings.DEFAULT_LIVE_MODEL, AppSettings.usableLiveModel(null, "gemini-3.9-live"))
        assertEquals("gemini-3.8-live", AppSettings.usableLiveModel("gemini-3.8-live", AppSettings.FLASH_LIVE_MODEL))
        assertEquals(AppSettings.FLASH_LIVE_MODEL, AppSettings.usableLiveModel(null, AppSettings.FLASH_LIVE_MODEL))
        assertEquals(AppSettings.DEFAULT_LIVE_MODEL, AppSettings.usableLiveModel("gemini-3.8-flash", null))
    }

    @Test fun `gemini 4 live, live translate, and gemini 3_5 transcribe are accepted`() {
        assertEquals(AppSettings.GEMINI_4_LIVE_MODEL, AppSettings.usableLiveModel("Gemini 4 Live"))
        assertEquals(AppSettings.GEMINI_4_LIVE_TRANSLATE_MODEL, AppSettings.usableLiveModel("Gemini 4 Live Translate"))
        assertEquals(AppSettings.DEFAULT_TRANSCRIBE_MODEL, AppSettings.usableTranscribeModel("Gemini 3.5 Transcribe"))
        assertEquals(AppSettings.DEFAULT_TRANSCRIBE_MODEL, AppSettings.usableTranscribeModel("unknown-model"))
    }
}
