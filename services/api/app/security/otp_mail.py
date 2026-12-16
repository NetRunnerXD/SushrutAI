"""The sign-in code email, in every language the app speaks (app.langs). A plain-text part (reads the same in
every mail app) and an HTML part with the code large and one button. The button opens the app with the code
already filled in; the code works on its own too, e.g. when the email is read on another device. Wording should be
checked by a native speaker of each language before launch."""
from __future__ import annotations

from email.message import EmailMessage
from html import escape

# lang: (subject, body). {code} and {minutes} are filled in.
TEMPLATES: dict[str, tuple[str, str]] = {
    "en": ("Your SushrutAI sign-in code",
           "Your SushrutAI sign-in code is {code}. It expires in {minutes} minutes. Do not share it with anyone.\n\n"
           "If you did not ask for this code, you can ignore this email."),
    "hi": ("आपका SushrutAI साइन-इन कोड",
           "आपका SushrutAI साइन-इन कोड {code} है। यह {minutes} मिनट में समाप्त हो जाएगा। इसे किसी से साझा न करें।\n\n"
           "अगर आपने यह कोड नहीं माँगा था, तो इस ईमेल को अनदेखा करें।"),
    "bn": ("আপনার SushrutAI সাইন-ইন কোড",
           "আপনার SushrutAI সাইন-ইন কোড হল {code}। এটির মেয়াদ {minutes} মিনিটে শেষ হবে। কাউকে এই কোড জানাবেন না।\n\n"
           "আপনি যদি এই কোড না চেয়ে থাকেন, এই ইমেলটি উপেক্ষা করুন।"),
    "ta": ("உங்கள் SushrutAI உள்நுழைவு குறியீடு",
           "உங்கள் SushrutAI உள்நுழைவு குறியீடு {code}. இது {minutes} நிமிடங்களில் காலாவதியாகும். இதை யாருடனும் பகிர வேண்டாம்.\n\n"
           "நீங்கள் இந்தக் குறியீட்டைக் கேட்கவில்லை என்றால், இந்த மின்னஞ்சலைப் புறக்கணிக்கலாம்."),
    "te": ("మీ SushrutAI సైన్-ఇన్ కోడ్",
           "మీ SushrutAI సైన్-ఇన్ కోడ్ {code}. ఇది {minutes} నిమిషాల్లో గడువు ముగుస్తుంది. దీన్ని ఎవరితోనూ పంచుకోవద్దు.\n\n"
           "మీరు ఈ కోడ్ అడగకపోతే, ఈ ఇమెయిల్‌ను పట్టించుకోకండి."),
    "mr": ("तुमचा SushrutAI साइन-इन कोड",
           "तुमचा SushrutAI साइन-इन कोड {code} आहे. तो {minutes} मिनिटांत संपेल. तो कोणालाही सांगू नका.\n\n"
           "तुम्ही हा कोड मागितला नसेल, तर या ईमेलकडे दुर्लक्ष करा."),
    "gu": ("તમારો SushrutAI સાઇન-ઇન કોડ",
           "તમારો SushrutAI સાઇન-ઇન કોડ {code} છે. તે {minutes} મિનિટમાં સમાપ્ત થશે. તેને કોઈની સાથે શેર કરશો નહીં.\n\n"
           "જો તમે આ કોડ માંગ્યો ન હોય, તો આ ઇમેઇલને અવગણો."),
    "kn": ("ನಿಮ್ಮ SushrutAI ಸೈನ್-ಇನ್ ಕೋಡ್",
           "ನಿಮ್ಮ SushrutAI ಸೈನ್-ಇನ್ ಕೋಡ್ {code}. ಇದು {minutes} ನಿಮಿಷಗಳಲ್ಲಿ ಅವಧಿ ಮುಗಿಯುತ್ತದೆ. ಇದನ್ನು ಯಾರೊಂದಿಗೂ ಹಂಚಿಕೊಳ್ಳಬೇಡಿ.\n\n"
           "ನೀವು ಈ ಕೋಡ್ ಕೇಳದಿದ್ದರೆ, ಈ ಇಮೇಲ್ ಅನ್ನು ನಿರ್ಲಕ್ಷಿಸಿ."),
    "ml": ("നിങ്ങളുടെ SushrutAI സൈൻ-ഇൻ കോഡ്",
           "നിങ്ങളുടെ SushrutAI സൈൻ-ഇൻ കോഡ് {code} ആണ്. ഇത് {minutes} മിനിറ്റിനുള്ളിൽ കാലഹരണപ്പെടും. ഇത് ആരുമായും പങ്കിടരുത്.\n\n"
           "നിങ്ങൾ ഈ കോഡ് ആവശ്യപ്പെട്ടില്ലെങ്കിൽ, ഈ ഇമെയിൽ അവഗണിക്കുക."),
    "pa": ("ਤੁਹਾਡਾ SushrutAI ਸਾਈਨ-ਇਨ ਕੋਡ",
           "ਤੁਹਾਡਾ SushrutAI ਸਾਈਨ-ਇਨ ਕੋਡ {code} ਹੈ। ਇਹ {minutes} ਮਿੰਟਾਂ ਵਿੱਚ ਖ਼ਤਮ ਹੋ ਜਾਵੇਗਾ। ਇਸਨੂੰ ਕਿਸੇ ਨਾਲ ਸਾਂਝਾ ਨਾ ਕਰੋ।\n\n"
           "ਜੇ ਤੁਸੀਂ ਇਹ ਕੋਡ ਨਹੀਂ ਮੰਗਿਆ ਸੀ, ਤਾਂ ਇਸ ਈਮੇਲ ਨੂੰ ਅਣਡਿੱਠਾ ਕਰੋ।"),
    "or": ("ଆପଣଙ୍କ SushrutAI ସାଇନ୍-ଇନ୍ କୋଡ୍",
           "ଆପଣଙ୍କ SushrutAI ସାଇନ୍-ଇନ୍ କୋଡ୍ ହେଉଛି {code}। ଏହା {minutes} ମିନିଟରେ ସମାପ୍ତ ହେବ। ଏହାକୁ କାହା ସହ ଅଂଶୀଦାର କରନ୍ତୁ ନାହିଁ।\n\n"
           "ଯଦି ଆପଣ ଏହି କୋଡ୍ ମାଗି ନାହାନ୍ତି, ଏହି ଇମେଲକୁ ଅଣଦେଖା କରନ୍ତୁ।"),
    "as": ("আপোনাৰ SushrutAI চাইন-ইন ক'ড",
           "আপোনাৰ SushrutAI চাইন-ইন ক'ড হৈছে {code}। ই {minutes} মিনিটত শেষ হ'ব। ইয়াক কাৰো লগত শ্বেয়াৰ নকৰিব।\n\n"
           "আপুনি যদি এই ক'ড বিচৰা নাই, তেন্তে এই ইমেইলটো আওকাণ কৰক।"),
    "ur": ("آپ کا SushrutAI سائن اِن کوڈ",
           "آپ کا SushrutAI سائن اِن کوڈ {code} ہے۔ یہ {minutes} منٹ میں ختم ہو جائے گا۔ اسے کسی کے ساتھ شیئر نہ کریں۔\n\n"
           "اگر آپ نے یہ کوڈ نہیں مانگا تھا تو اس ای میل کو نظر انداز کریں۔"),
}


BUTTON = "Continue in SushrutAI"  # English in every language until the labels are translated and checked


def code_email(to: str, sender: str, code: str, lang: str, minutes: int, link: str | None = None) -> EmailMessage:
    subject, body = TEMPLATES.get(lang) or TEMPLATES["en"]
    msg = EmailMessage()
    msg["From"] = sender
    msg["To"] = to
    msg["Subject"] = subject
    local = body.format(code=code, minutes=minutes)
    en = TEMPLATES["en"][1].format(code=code, minutes=minutes)
    text = local if lang == "en" else f"{local}\n\n---\n{en}"  # English too, for a phone set to another language
    if link:
        text = f"{text}\n\n{BUTTON}: {link}"
    msg.set_content(text)
    if link:
        paras = [local] if lang == "en" else [local, en]
        rtl = ' dir="rtl"' if lang == "ur" else ""
        body_html = "".join(
            f'<p style="margin:0 0 16px;font-size:16px;line-height:1.5"{rtl if i == 0 else ""}>'
            f'{escape(p).replace(chr(10), "<br>")}</p>' for i, p in enumerate(paras))
        msg.add_alternative(f"""<!doctype html><html><body style="margin:0;background:#f4f1ea;padding:24px 12px;
font-family:Segoe UI,Roboto,Helvetica,Arial,sans-serif;color:#1d1b16">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0"><tr><td align="center">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;
border-radius:16px;padding:28px">
<tr><td style="font-size:20px;font-weight:700;padding-bottom:16px">SushrutAI</td></tr>
<tr><td style="font-size:36px;font-weight:700;letter-spacing:8px;font-family:Consolas,Menlo,monospace;
padding:8px 0 20px">{escape(code)}</td></tr>
<tr><td>{body_html}</td></tr>
<tr><td style="padding:8px 0 4px"><a href="{escape(link, quote=True)}" style="display:inline-block;background:#1f5f4a;
color:#ffffff;text-decoration:none;font-weight:600;font-size:16px;padding:14px 22px;border-radius:12px">{escape(BUTTON)}</a>
</td></tr>
</table></td></tr></table></body></html>""", subtype="html")
    return msg
