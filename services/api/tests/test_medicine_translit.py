"""Medicine names in Indian scripts and common misspellings find the right medicine."""
import pytest

from app.medicine import translit
from app.medicine.checks import BRANDS
from app.medicine.prices import _pack

SALTS = ["paracetamol", "metformin", "amoxicillin", "azithromycin", "telmisartan", "aspirin", "atorvastatin", "pantoprazole",
         "omeprazole", "cetirizine", "ibuprofen", "diclofenac", "amlodipine", "glimepiride", "levothyroxine"]
VOCAB = translit.sounds([*BRANDS, *SALTS])


@pytest.mark.parametrize("typed,name", [
    ("পারাসিটামল", "paracetamol"), ("पैरासिटामोल", "paracetamol"), ("பாராசிட்டமால்", "paracetamol"), ("పారాసిటమాల్", "paracetamol"),
    ("ಪ್ಯಾರಸಿಟಮಾಲ್", "paracetamol"), ("പാരസെറ്റമോൾ", "paracetamol"), ("પેરાસીટામોલ", "paracetamol"), ("ਪੈਰਾਸੀਟਾਮੋਲ", "paracetamol"),
    ("क्रोसिन", "crocin"), ("ডোলো", "dolo"), ("डोलो", "dolo"), ("मेटफॉर्मिन", "metformin"), ("মেটফরমিন", "metformin"),
    ("एस्पिरिन", "aspirin"), ("कॉम्बिफ्लेम", "combiflam"), ("टेल्मा", "telma"), ("एमोक्सिसिलिन", "amoxicillin"), ("অ্যামোক্সিসিলিন", "amoxicillin")])
def test_indian_scripts(typed, name):
    latin = translit.to_latin(typed)
    assert translit.nearest(latin, VOCAB) == name, latin


@pytest.mark.parametrize("typed,name", [("paracitamol", "paracetamol"), ("metphormin", "metformin"), ("amoxycilin", "amoxicillin")])
def test_misspellings(typed, name):
    assert translit.nearest(typed, VOCAB) == name


@pytest.mark.parametrize("typed", ["zzzzzz", "नमस्ते", "hospital"])
def test_other_words_match_nothing(typed):
    assert translit.nearest(translit.to_latin(typed), VOCAB) is None


def test_digits_and_pack_words():
    assert translit.to_latin("ডোলো ৬৫০") == "dolo 650"
    assert (_pack(10, "units", "TAB"), _pack(1, "units", None), _pack(1, "units", "CREAM"), _pack(20, "units", None), _pack(10, "ml", "INJ")) == \
           ("10 tablets", "1 piece", "1 piece", "20 pieces", "10 ml")
