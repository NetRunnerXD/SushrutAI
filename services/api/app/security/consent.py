"""Purpose-scoped consent (DPDP Act 2023 s.6 / DPDP Rules 2025 r.3)."""
from __future__ import annotations

from fastapi import HTTPException
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Consent

from app.config import get_settings

_GEMINI = get_settings().llm_backend == "gemini"
# A new version when the processing changes, so people see and accept the new wording
# 2026-12-v2: the Gemini free-tier wording (Google may keep what is sent and people at Google may review it), also
# used by the Telegram bot's photo question
NOTICE_VERSION = "2026-12-v2" + ("-gemini" if _GEMINI else "")

PURPOSES: dict[str, dict] = {
    "core_service": {
        "required": True,
        "en": ("Process the health information you enter (symptoms, profile, prescriptions, photos) to answer your "
               "questions. On this service the answers are written by Google's Gemini API (servers outside India), "
               "which receives your questions, the health context needed to answer them and photos you attach. "
               "Your records are stored encrypted on SushrutAI's server.") if _GEMINI else
              ("Process the health information you enter (symptoms, profile, prescriptions) on this "
               "device/server to answer your questions. Processed by local AI models only."),
        "hi": ("आपके द्वारा दर्ज स्वास्थ्य जानकारी (लक्षण, प्रोफ़ाइल, पर्चे, फ़ोटो) को आपके प्रश्नों का उत्तर देने के लिए संसाधित "
               "करना। इस सेवा पर उत्तर Google की Gemini API (भारत के बाहर सर्वर) लिखती है, जिसे आपके प्रश्न, ज़रूरी स्वास्थ्य "
               "जानकारी और लगाई गई फ़ोटो भेजी जाती हैं। आपके रिकॉर्ड SushrutAI के सर्वर पर एन्क्रिप्ट करके रखे जाते हैं।") if _GEMINI else
              ("आपके द्वारा दर्ज स्वास्थ्य जानकारी (लक्षण, प्रोफ़ाइल, पर्चे) को आपके प्रश्नों का उत्तर देने के लिए "
               "इसी डिवाइस/सर्वर पर संसाधित करना। केवल स्थानीय AI मॉडल द्वारा।"),
    },
    "history_storage": {
        "required": False,
        "en": "Save your chats, prescriptions and reports in your encrypted health history.",
        "hi": "आपकी बातचीत, पर्चे और रिपोर्ट आपके एन्क्रिप्टेड स्वास्थ्य इतिहास में सहेजना।",
    },
    "cloud_speech": {
        "required": False,
        "en": "Send voice audio to India-hosted speech services (Bhashini, Sarvam AI) when local "
              "speech recognition is unavailable. Audio is not stored by SushrutAI.",
        "hi": "स्थानीय वाक् पहचान उपलब्ध न होने पर आवाज़ को भारत में होस्ट की गई सेवाओं (भाषिणी, सर्वम AI) को भेजना।",
    },
    "cloud_llm_deidentified": {
        "required": False,
        "en": "For complex questions, send a de-identified summary (no name, phone, ID numbers, or "
              "images) to a free cloud AI service (Groq, servers outside India).",
        "hi": "जटिल प्रश्नों के लिए, पहचान हटाया गया सारांश (नाम, फ़ोन, आईडी या चित्र नहीं) एक मुफ़्त क्लाउड AI "
              "सेवा (Groq, भारत के बाहर सर्वर) को भेजना।",
    },
    "cloud_llm_full": {
        "required": False,
        "en": "When you choose Gemini as the answer model: send your questions, the health context needed to "
              "answer them, and attached photos to Google's Gemini API (servers outside India). On Google's free "
              "tier, Google may keep what is sent, use it to improve its AI, and people at Google may look at it. "
              "SushrutAI does not keep the photos it sends; only the details you choose to save are kept.",
        "hi": "जब आप उत्तर के लिए Gemini चुनें: आपके प्रश्न, उत्तर के लिए ज़रूरी स्वास्थ्य जानकारी और लगाई गई फ़ोटो "
              "Google की Gemini API (भारत के बाहर सर्वर) को भेजना। Google के मुफ़्त स्तर पर Google भेजी गई जानकारी रख "
              "सकता है, अपने AI को बेहतर बनाने में इस्तेमाल कर सकता है, और Google के लोग इसे देख सकते हैं। SushrutAI "
              "भेजी गई फ़ोटो नहीं रखता; केवल वही जानकारी रखी जाती है जो आप सहेजना चुनें।",
    },
    "cloud_llm_live": {
        "required": False,
        "en": "When you choose a Gemini Live voice: send your microphone audio, and for Talk live the health "
              "context needed to answer, to Google (servers outside India). Audio is not stored by SushrutAI. "
              "Google's free tier may use what is sent to improve its products.",
        "hi": "जब आप Gemini Live आवाज़ चुनें: आपकी माइक्रोफ़ोन की आवाज़, और लाइव बात के लिए उत्तर हेतु ज़रूरी "
              "स्वास्थ्य जानकारी, Google (भारत के बाहर सर्वर) को भेजना। SushrutAI आवाज़ सहेजता नहीं। Google का "
              "मुफ़्त स्तर भेजी गई जानकारी का उपयोग अपने उत्पाद सुधारने के लिए कर सकता है।",
    },
    "cloud_voice": {
        "required": False,
        "en": "When you choose Sarvam AI or ElevenLabs for voice: send your voice recordings and the text to be "
              "read aloud to that service (Sarvam: India; ElevenLabs: outside India).",
        "hi": "जब आप आवाज़ के लिए Sarvam AI या ElevenLabs चुनें: आपकी आवाज़ की रिकॉर्डिंग और पढ़कर सुनाया जाने "
              "वाला पाठ उस सेवा को भेजना (Sarvam: भारत; ElevenLabs: भारत के बाहर)।",
    },
    "model_improvement": {
        "required": False,
        "en": "Use your corrections to prescription readings (de-identified) to improve SushrutAI's models.",
        "hi": "पर्चा पढ़ने में आपके सुधारों (पहचान हटाकर) का उपयोग SushrutAI मॉडल सुधारने के लिए करना।",
    },
}


async def active_purposes(db: AsyncSession, user_id: str) -> set[str]:
    rows = await db.scalars(
        select(Consent.purpose).where(Consent.user_id == user_id, Consent.withdrawn_at.is_(None))
    )
    return set(rows)


async def require(db: AsyncSession, user_id: str, purpose: str) -> None:
    if purpose not in await active_purposes(db, user_id):
        raise HTTPException(403, f"Consent '{purpose}' is required for this action")
