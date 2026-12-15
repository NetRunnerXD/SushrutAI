"""Phase 4: Patient-dependent Clinical Investigation Recommendation Engine.

Selects investigations tailored to the patient's symptoms, duration, severity, medical history,
age, pregnancy/radiation/renal safety factors, and differential hypotheses (NEVER a universal
test package or casual advanced/invasive testing). Checks existing LabResults in the patient's
chart, distinguishes initial evaluation vs. tests considered later, and never advises delaying
emergency care for routine tests.
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass

from rapidfuzz import fuzz
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.context import MemoryContext
from app.models import ClinicalInvestigation, LabResult
from app.safety.clinical_safety import SafetyAssessment
from app.security.auth import CurrentUser


@dataclass(frozen=True)
class InvestigationTemplate:
    name: str
    group: str  # A. Blood | B. Urine & Stool | C. Imaging | D. Cardiac | E. Neurological | F. Respiratory | G. Specialist
    aliases: tuple[str, ...]
    purpose_category: str  # screening | diagnostic | monitoring
    why_relevant: str
    what_it_evaluates: str
    trigger_cues: tuple[str, ...]
    min_duration_days: float = 0.0
    urgent_cues: tuple[str, ...] = ()
    later_only: bool = False
    invasive: bool = False
    radiation: bool = False
    contrast_risk: bool = False
    limitations: str = "A single test result must be interpreted alongside physical examination by your treating doctor."
    interpreted_by: str = "Your treating doctor (General Physician or the specialist you consult)"
    requires_all: tuple[str, ...] = ()  # extra cues that must ALSO be present (stops over-ordering, e.g. CT chest)


_CATALOGUE: tuple[InvestigationTemplate, ...] = (
    # A. Blood Investigations
    InvestigationTemplate(
        name="Complete Blood Count (CBC) & Haemoglobin",
        group="Blood Investigations",
        aliases=("cbc", "haemoglobin", "hemoglobin", "hb", "platelets", "wbc"),
        purpose_category="diagnostic",
        why_relevant="Checks for anaemia, infection markers, or low platelets in prolonged fever or weakness.",
        what_it_evaluates="Red blood cells (haemoglobin), white blood cell response, and platelet count.",
        trigger_cues=("weakness", "dizziness", "fever", "head heaviness", "malaise", "pale", "fatigue", "bleeding", "দুর্বল", "জ্বর", "बुखार"),
        min_duration_days=2.0,
        urgent_cues=("bleeding", "petechiae", "fainting"),
    ),
    # Fever in India: the common treatable causes are checked early
    InvestigationTemplate(
        name="Dengue NS1 Antigen / IgM",
        group="Blood Investigations",
        aliases=("dengue", "ns1"),
        purpose_category="diagnostic",
        why_relevant="Dengue is common in India; NS1 is positive in the first 5 days of fever, IgM after that.",
        what_it_evaluates="Dengue virus antigen or antibodies; read with the platelet count.",
        trigger_cues=("fever", "জ্বর", "बुखार", "dengue", "body ache", "pain behind the eyes", "rash"),
        urgent_cues=("bleeding gums", "petechiae", "severe abdominal pain", "persistent vomiting"),
        interpreted_by="General Physician",
        limitations="A negative NS1 after day 5 does not rule out dengue; the doctor may repeat the platelet count.",
    ),
    InvestigationTemplate(
        name="Malaria Rapid Antigen Test / Peripheral Smear",
        group="Blood Investigations",
        aliases=("malaria", "smear", "mp"),
        purpose_category="diagnostic",
        why_relevant="Fever with chills, or fever in a malaria area, needs a malaria test; treatment is quick once found.",
        what_it_evaluates="Malaria parasites (P. falciparum and P. vivax) in the blood.",
        trigger_cues=("fever", "জ্বর", "बुखार", "chills", "malaria", "shivering"),
        interpreted_by="General Physician",
    ),
    InvestigationTemplate(
        name="Typhoid Test (Blood Culture / Typhidot)",
        group="Blood Investigations",
        aliases=("typhoid", "widal", "typhidot", "blood culture"),
        purpose_category="diagnostic",
        why_relevant="Fever lasting 3 days or more, especially with stomach upset, can be typhoid.",
        what_it_evaluates="Salmonella typhi infection; blood culture in the first week is the most reliable.",
        trigger_cues=("fever", "জ্বর", "बुखार", "typhoid"),
        min_duration_days=3.0,
        interpreted_by="General Physician",
        limitations="The Widal test alone is often falsely positive in India; blood culture is more reliable early on.",
    ),
    InvestigationTemplate(
        name="Throat Swab Culture",
        group="Specialist Investigations",
        aliases=("throat swab", "strep"),
        purpose_category="diagnostic",
        why_relevant="If the throat is red with pus on the tonsils, a swab shows whether it is a bacterial (strep) infection.",
        what_it_evaluates="Bacteria causing tonsillitis or pharyngitis.",
        trigger_cues=("sore throat", "difficulty swallowing", "tonsil", "pharyngitis", "throat pain", "গলা ব্যথা", "गले"),
        later_only=True,
        interpreted_by="General Physician or ENT Specialist",
    ),
    InvestigationTemplate(
        name="Blood Glucose (Fasting & Post-prandial)",
        group="Blood Investigations",
        aliases=("glucose", "blood sugar", "rbs", "fbs", "ppbs", "sugar"),
        purpose_category="screening",
        why_relevant="Evaluates low or high blood sugar as a contributor to dizziness, weakness, sweating, excessive thirst or urination, or fatigue.",
        what_it_evaluates="Blood glucose on an empty stomach and 2 hours after a meal, to detect or monitor diabetes and low sugar.",
        trigger_cues=("dizziness", "weakness", "diabetes", "metformin", "glimepiride", "insulin", "tremor", "sweating", "head heaviness", "thirst", "frequent urination", "tingling", "chest pain"),
        interpreted_by="General Physician; Endocrinologist if diabetes is hard to control",
    ),
    InvestigationTemplate(
        name="Pulse Oximetry (SpO2)",
        group="Respiratory Investigations",
        aliases=("spo2", "oximeter", "oxygen saturation", "pulse ox"),
        purpose_category="diagnostic",
        why_relevant="A quick, painless finger-clip reading that shows whether breathlessness is lowering the oxygen in your blood.",
        what_it_evaluates="Percentage of oxygen in the blood and pulse rate.",
        trigger_cues=("shortness of breath", "breathless", "breathing difficulty", "wheezing", "covid", "শ্বাসকষ্ট", "सांस"),
        urgent_cues=("severe breathlessness", "blue lips", "cannot breathe", "breathless at rest"),
        interpreted_by="Any doctor; below 94% needs prompt medical review, below 90% is an emergency",
        limitations="Cold fingers, nail polish and poor circulation can give falsely low readings.",
    ),
    InvestigationTemplate(
        name="HbA1c",
        group="Blood Investigations",
        aliases=("hba1c", "a1c", "glycated"),
        purpose_category="monitoring",
        why_relevant="Measures 3-month average blood sugar control for existing diabetes or persistent metabolic risk.",
        what_it_evaluates="Long-term glycaemic control over the past 8–12 weeks.",
        trigger_cues=("diabetes", "metformin", "glimepiride", "insulin", "high sugar", "সুগার"),
    ),
    InvestigationTemplate(
        name="Lipid Profile",
        group="Blood Investigations",
        aliases=("lipid", "cholesterol", "triglyceride", "ldl", "hdl"),
        purpose_category="screening",
        why_relevant="Evaluates cardiovascular metabolic risk alongside hypertension, diabetes, or chest risk assessment.",
        what_it_evaluates="Total cholesterol, LDL, HDL, and triglycerides.",
        trigger_cues=("cholesterol", "lipid", "angina", "chest pain", "chest discomfort", "exertion", "climbing stairs"),
        later_only=True,
    ),
    InvestigationTemplate(
        name="Thyroid Function Tests (TSH / Free T4)",
        group="Blood Investigations",
        aliases=("tsh", "thyroid", "t3", "t4"),
        purpose_category="screening",
        why_relevant="Assesses thyroid imbalance when unexplained chronic fatigue, palpitations, or weight changes persist.",
        what_it_evaluates="Thyroid hormone regulation (hypothyroidism or hyperthyroidism).",
        trigger_cues=("thyroid", "palpitation", "fatigue", "weight gain", "weight loss", "थायराइड"),
        min_duration_days=14.0,
    ),
    InvestigationTemplate(
        name="Liver Function Tests (LFT)",
        group="Blood Investigations",
        aliases=("lft", "sgpt", "sgot", "alt", "ast", "bilirubin", "liver"),
        purpose_category="diagnostic",
        why_relevant="Helpful if there is yellowing of eyes (jaundice), upper abdominal pain, persistent nausea, or dark urine.",
        what_it_evaluates="Liver enzymes (ALT/AST), bilirubin, and liver protein synthesis.",
        trigger_cues=("jaundice", "yellow", "right upper abdomen", "nausea", "hepatitis", "alcohol", "dark urine", "জন্ডিস", "पीलिया"),
    ),
    InvestigationTemplate(
        name="Kidney Function Tests (Serum Creatinine, eGFR & Blood Urea)",
        group="Blood Investigations",
        aliases=("creatinine", "bun", "kft", "rft", "kidney", "egfr", "urea"),
        purpose_category="monitoring",
        why_relevant="Checks kidney filtration when there is swelling, reduced or foamy urine, long-standing diabetes or high BP, or before starting kidney-sensitive medicines.",
        what_it_evaluates="Serum creatinine, blood urea, and eGFR (an estimate of how well the kidneys filter).",
        trigger_cues=("kidney", "swollen ankles", "leg swelling", "reduced urine", "foamy urine", "creatinine", "facial puffiness", "ckd", "dehydration", "vomiting"),
        interpreted_by="General Physician; Nephrologist if eGFR is low or creatinine is rising",
    ),
    InvestigationTemplate(
        name="Urine Albumin-to-Creatinine Ratio (UACR)",
        group="Urine & Stool Investigations",
        aliases=("uacr", "acr", "microalbumin", "albumin creatinine"),
        purpose_category="screening",
        why_relevant="Detects early protein leakage from the kidneys — the first sign of kidney damage from diabetes or high BP.",
        what_it_evaluates="Amount of albumin (protein) in urine relative to creatinine.",
        trigger_cues=("foamy urine", "ckd", "kidney", "facial puffiness", "protein in urine"),
        requires_all=("kidney", "foamy", "puff", "swelling", "diabetes", "hypertension", "ckd"),
        interpreted_by="General Physician; Nephrologist if raised on repeat testing",
    ),
    InvestigationTemplate(
        name="Serum Amylase / Lipase",
        group="Blood Investigations",
        aliases=("amylase", "lipase"),
        purpose_category="diagnostic",
        why_relevant="Checks for inflammation of the pancreas when upper abdominal pain is severe, goes through to the back, or follows heavy alcohol intake or gallstones.",
        what_it_evaluates="Pancreatic enzyme levels in the blood.",
        trigger_cues=("pancreatitis", "pain radiating to back", "severe upper abdominal pain", "gallstone", "alcohol"),
        requires_all=("abdominal", "abdomen", "belly", "epigastric", "pancrea"),
        urgent_cues=("severe upper abdominal pain", "pain radiating to back"),
        interpreted_by="Emergency doctor or Gastroenterologist",
    ),
    InvestigationTemplate(
        name="Hormonal Tests (as directed: LH/FSH, Prolactin, Testosterone, Cortisol)",
        group="Blood Investigations",
        aliases=("lh", "fsh", "prolactin", "testosterone", "cortisol", "amh"),
        purpose_category="diagnostic",
        why_relevant="Selected by the specialist when irregular periods, PCOS features, infertility, or suspected adrenal/pituitary problems need hormonal confirmation.",
        what_it_evaluates="Specific reproductive, pituitary or adrenal hormone levels — only the ones your doctor selects.",
        trigger_cues=("pcos", "irregular periods", "missed period", "infertility", "excess facial hair", "pituitary", "adrenal", "galactorrhoea"),
        later_only=True,
        interpreted_by="Endocrinologist or Gynaecologist",
        limitations="Many hormones vary with the menstrual cycle and time of day; your doctor will say when to test.",
    ),
    InvestigationTemplate(
        name="Serum Electrolytes (Sodium, Potassium)",
        group="Blood Investigations",
        aliases=("electrolytes", "sodium", "potassium", "na+", "k+"),
        purpose_category="diagnostic",
        why_relevant="Checks salt imbalances from vomiting, diarrhea, poor oral intake, heat exposure, or diuretic/BP medicines.",
        what_it_evaluates="Sodium and potassium balance affecting hydration, nerves, and heart rhythm.",
        trigger_cues=("vomiting", "diarrhea", "poor oral intake", "dehydration", "bp", "amlodipine", "telmisartan", "furosemide", "severe weakness"),
    ),
    InvestigationTemplate(
        name="ESR / CRP (Inflammatory Markers)",
        group="Blood Investigations",
        aliases=("esr", "crp", "c-reactive"),
        purpose_category="diagnostic",
        why_relevant="Helps gauge systemic inflammation or infection when prolonged fever or multi-joint swelling is present.",
        what_it_evaluates="Non-specific markers of active inflammation or infection.",
        trigger_cues=("prolonged fever", "joint swelling", "morning stiffness", "rheumatoid", "vasculitis", "autoimmune"),
        min_duration_days=5.0,
        later_only=True,
    ),
    InvestigationTemplate(
        name="Iron Studies / Ferritin & Vitamin B12",
        group="Blood Investigations",
        aliases=("ferritin", "iron", "tibc", "b12", "vitamin b12", "cobalamin"),
        purpose_category="diagnostic",
        why_relevant="Identifies iron or B12 depletion when persistent weakness, pallor, or nerve tingling is present.",
        what_it_evaluates="Iron stores (ferritin) and Vitamin B12 levels.",
        trigger_cues=("anaemia", "anemia", "low haemoglobin", "heavy periods", "tingling", "numbness", "metformin", "persistent fatigue"),
        min_duration_days=5.0,
    ),
    # B. Urine and Stool Investigations
    InvestigationTemplate(
        name="Urine Routine Examination (Urinalysis)",
        group="Urine & Stool Investigations",
        aliases=("urine", "urinalysis", "pus cells"),
        purpose_category="diagnostic",
        why_relevant="Evaluates urinary tract infection, protein loss, or dehydration when burning urination, flank pain, or fever occurs.",
        what_it_evaluates="Pus cells, red cells, sugar, protein, and signs of urinary infection.",
        trigger_cues=("burning urination", "dysuria", "urinary", "flank pain", "foamy urine"),
    ),
    InvestigationTemplate(
        name="Urine Culture & Sensitivity",
        group="Urine & Stool Investigations",
        aliases=("urine culture",),
        purpose_category="diagnostic",
        why_relevant="Identifies the exact bacteria and targeted treatment when urinary infection is recurrent or accompanied by fever.",
        what_it_evaluates="Bacterial growth and antibiotic sensitivity in urine.",
        trigger_cues=("recurrent urinary", "burning urination", "pyelonephritis", "flank pain"),
        min_duration_days=2.0,
        later_only=True,
    ),
    InvestigationTemplate(
        name="H. pylori Test (Stool Antigen or Urea Breath Test)",
        group="Urine & Stool Investigations",
        aliases=("h. pylori", "h pylori", "helicobacter", "urea breath"),
        purpose_category="diagnostic",
        why_relevant="For indigestion or upper-abdominal burning lasting a few weeks without alarm signs, testing for H. pylori (a common stomach infection) is recommended before or instead of endoscopy.",
        what_it_evaluates="Presence of Helicobacter pylori infection in the stomach.",
        trigger_cues=("acidity", "dyspepsia", "indigestion", "heartburn", "upper abdomen", "epigastric", "gastritis", "ulcer", "অম্বল", "एसिडिटी"),
        min_duration_days=14.0,
        interpreted_by="General Physician or Gastroenterologist",
        limitations="Stop acid-suppressing tablets (PPIs) for 2 weeks before testing if your doctor agrees, or the result can be falsely negative.",
    ),
    InvestigationTemplate(
        name="Stool Routine Examination / Culture",
        group="Urine & Stool Investigations",
        aliases=("stool", "stool routine", "stool culture"),
        purpose_category="diagnostic",
        why_relevant="Evaluates persistent diarrhea, blood/mucus in stool, or suspected enteric/parasitic infection.",
        what_it_evaluates="Microscopic blood, pus cells, parasites, or bacterial pathogens in stool.",
        trigger_cues=("blood in stool", "persistent diarrhea", "dysentery", "mucus in stool"),
        min_duration_days=3.0,
    ),
    # C. Imaging
    InvestigationTemplate(
        name="X-ray (Targeted Site)",
        group="Imaging",
        aliases=("x-ray", "xray", "radiograph"),
        purpose_category="diagnostic",
        why_relevant="Checks for bone fracture, joint alignment, or focal bony injury after trauma or persistent joint pain.",
        what_it_evaluates="Bone integrity and joint space.",
        trigger_cues=("fracture", "fall", "dislocation", "cannot walk", "bone pain", "joint swelling"),
        radiation=True,
    ),
    InvestigationTemplate(
        name="Ultrasound (Abdomen / Pelvis / Targeted)",
        group="Imaging",
        aliases=("ultrasound", "usg", "sonography"),
        purpose_category="diagnostic",
        why_relevant="Radiation-free imaging to evaluate persistent abdominal/flank pain, gallstones, liver/kidney structure, or pelvic symptoms.",
        what_it_evaluates="Solid abdominal organs (liver, gallbladder, kidneys) and pelvic structures without radiation.",
        trigger_cues=("right upper abdomen", "jaundice", "flank pain", "kidney stone", "pelvic pain", "pregnant", "gallstone"),
        min_duration_days=2.0,
    ),
    InvestigationTemplate(
        name="Ultrasound KUB (Kidneys, Ureters, Bladder)",
        group="Imaging",
        aliases=("usg kub", "kub", "renal ultrasound"),
        purpose_category="diagnostic",
        why_relevant="Radiation-free scan to look for kidney stones, blockage, kidney size changes, or an enlarged prostate.",
        what_it_evaluates="Kidney size and structure, stones, hydronephrosis, bladder and prostate.",
        trigger_cues=("kidney stone", "flank pain", "blood in urine", "difficulty urinating", "prostate", "rising creatinine", "ckd", "urine retention"),
        interpreted_by="Radiologist reports; Urologist or Nephrologist acts on it",
    ),
    InvestigationTemplate(
        name="Doppler Ultrasound",
        group="Imaging",
        aliases=("doppler", "venous doppler"),
        purpose_category="diagnostic",
        why_relevant="Evaluates blood flow when unilateral leg swelling, calf pain, or suspected vascular compromise occurs.",
        what_it_evaluates="Venous or arterial blood flow and clots (e.g., DVT).",
        trigger_cues=("unilateral leg swelling", "calf pain", "dvt", "varicose", "claudication"),
        urgent_cues=("unilateral leg swelling", "calf pain"),
    ),
    InvestigationTemplate(
        name="CT Scan (Clinician-Directed)",
        group="Imaging",
        aliases=("ct scan", "ct ", "computed tomography"),
        purpose_category="diagnostic",
        why_relevant="Considered by a clinician only when detailed cross-sectional imaging is needed (e.g., suspected stone, trauma, or complex abdomen).",
        what_it_evaluates="Detailed cross-sectional organ or bone anatomy.",
        trigger_cues=("renal calculus", "head injury", "appendicitis", "severe trauma"),
        later_only=True,
        radiation=True,
        contrast_risk=True,
        limitations="Involves ionizing radiation and sometimes contrast dye; ordered strictly after clinical examination.",
    ),
    InvestigationTemplate(
        name="MRI (Clinician-Directed)",
        group="Imaging",
        aliases=("mri", "magnetic resonance"),
        purpose_category="diagnostic",
        why_relevant="Radiation-free high-detail imaging considered later by a specialist for persistent spine, nerve, or soft-tissue pathology.",
        what_it_evaluates="Soft tissues, spinal cord, nerve roots, and joints without radiation.",
        trigger_cues=("spinal cord compression", "leg numbness", "disc prolapse", "persistent joint locking"),
        min_duration_days=7.0,
        later_only=True,
    ),
    # D. Cardiac Investigations
    InvestigationTemplate(
        name="12-lead ECG",
        group="Cardiac Investigations",
        aliases=("ecg", "ekg", "electrocardiogram"),
        purpose_category="diagnostic",
        why_relevant="Evaluates heart rhythm and ischemia urgently when chest symptoms, palpitations, fainting, or severe unexplained dizziness occur.",
        what_it_evaluates="Electrical rhythm, conduction intervals, and signs of cardiac strain or ischemia.",
        trigger_cues=("chest pain", "chest discomfort", "chest tightness", "palpitation", "fainting", "shortness of breath", "breathless", "leg swelling", "swollen ankles", "blackout", "orthostatic", "বুক ধড়ফড়"),
        urgent_cues=("chest pain", "fainting", "shortness of breath", "palpitation"),
        limitations="A single resting ECG only captures rhythm at that moment; intermittent arrhythmias may need longer monitoring.",
    ),
    InvestigationTemplate(
        name="Cardiac Biomarkers (Troponin)",
        group="Cardiac Investigations",
        aliases=("troponin", "cardiac biomarkers", "ck-mb"),
        purpose_category="diagnostic",
        why_relevant="Emergency hospital test when acute chest pain or suspected heart muscle injury is evaluated.",
        what_it_evaluates="Heart muscle injury markers in acute coronary syndrome.",
        trigger_cues=("chest pain", "angina", "sweating", "crushing chest"),
        urgent_cues=("chest pain", "angina", "sweating", "crushing chest"),
        limitations="Performed immediately in an emergency/hospital setting — never wait for an outpatient lab if chest pain is active.",
    ),
    InvestigationTemplate(
        name="Echocardiography (2D Echo)",
        group="Cardiac Investigations",
        aliases=("echo", "echocardiogram", "2d echo"),
        purpose_category="diagnostic",
        why_relevant="Ordered by a physician when structural heart disease, valve issues, or exertional breathlessness/syncope is suspected.",
        what_it_evaluates="Heart pumping function (ejection fraction), chambers, and heart valves.",
        trigger_cues=("heart failure", "exertional breathlessness", "swollen ankles", "leg swelling", "ankle swelling", "cardiac syncope", "valve", "murmur"),
        later_only=True,
    ),
    InvestigationTemplate(
        name="NT-proBNP",
        group="Cardiac Investigations",
        aliases=("bnp", "nt-probnp", "probnp"),
        purpose_category="diagnostic",
        why_relevant="A blood test that helps rule heart failure in or out when breathlessness comes with leg or ankle swelling.",
        what_it_evaluates="A hormone released by a strained heart; a normal value makes heart failure unlikely.",
        trigger_cues=("swollen ankles", "leg swelling", "ankle swelling", "pedal oedema", "heart failure", "breathless lying flat"),
        requires_all=("breath", "শ্বাস", "सांस"),
        interpreted_by="Physician or Cardiologist",
        limitations="Can be raised by kidney disease and age; interpreted together with Echo.",
    ),
    InvestigationTemplate(
        name="Treadmill / Exercise Stress Test (TMT)",
        group="Cardiac Investigations",
        aliases=("tmt", "stress test", "treadmill"),
        purpose_category="diagnostic",
        why_relevant="Considered by a cardiologist when chest discomfort comes on with exertion and settles with rest, after a normal resting ECG and once a heart attack is ruled out.",
        what_it_evaluates="How the heart's blood supply copes with exercise.",
        trigger_cues=("chest pain on exertion", "chest discomfort when walking", "angina", "climbing stairs", "exertion"),
        requires_all=("chest",),
        later_only=True,
        interpreted_by="Cardiologist",
        limitations="Never done during ongoing or worsening chest pain — that needs emergency care first.",
    ),
    InvestigationTemplate(
        name="Holter Monitoring",
        group="Cardiac Investigations",
        aliases=("holter", "ambulatory ecg"),
        purpose_category="monitoring",
        why_relevant="Tracks intermittent heart rhythm changes if episodic palpitations or recurrent near-fainting persist despite normal resting ECG.",
        what_it_evaluates="Continuous 24–48h heart rhythm recording during daily activities.",
        trigger_cues=("intermittent palpitation", "recurrent fainting", "episodic blackout", "arrhythmia"),
        min_duration_days=3.0,
        later_only=True,
    ),
    # E. Neurological Investigations
    InvestigationTemplate(
        name="Clinical Neurological Examination",
        group="Neurological Investigations",
        aliases=("neuro exam", "neurological examination"),
        purpose_category="diagnostic",
        why_relevant="A hands-on bedside check of strength, sensation, reflexes, balance and eye movements — it decides whether any brain scan or nerve test is needed at all.",
        what_it_evaluates="Nerve, muscle, coordination and brain function without any machine.",
        trigger_cues=("numbness", "tingling", "one-sided weakness", "weakness on one side", "seizure", "tremor", "migraine", "recurrent headache", "vertigo", "memory loss", "slurred speech"),
        interpreted_by="Neurologist (or the examining physician)",
        limitations="Requires an in-person visit; cannot be done over chat or phone.",
    ),
    InvestigationTemplate(
        name="CT Brain / MRI Brain (Clinician-Directed)",
        group="Neurological Investigations",
        aliases=("ct brain", "mri brain", "brain scan"),
        purpose_category="diagnostic",
        why_relevant="Urgent or specialist neuroimaging when focal weakness, slurred speech, seizures, or severe sudden headache occur.",
        what_it_evaluates="Stroke, bleeding, structural lesions, or intracranial pressure.",
        trigger_cues=("stroke", "slurred speech", "sudden weakness", "head injury", "seizure", "paralysis"),
        urgent_cues=("stroke", "slurred speech", "sudden weakness", "paralysis"),
        later_only=True,
        radiation=True,
    ),
    InvestigationTemplate(
        name="EEG (Electroencephalogram)",
        group="Neurological Investigations",
        aliases=("eeg", "electroencephalogram"),
        purpose_category="diagnostic",
        why_relevant="Evaluates brain electrical activity when seizures or unexplained episodes of loss of awareness are being worked up by a neurologist.",
        what_it_evaluates="Seizure-related electrical discharges in the brain.",
        trigger_cues=("seizure", "convulsion", "epilepsy"),
        later_only=True,
    ),
    InvestigationTemplate(
        name="Nerve Conduction Studies (NCS) / EMG",
        group="Neurological Investigations",
        aliases=("ncs", "nerve conduction", "emg"),
        purpose_category="diagnostic",
        why_relevant="Considered by a neurologist when persistent tingling, numbness, or progressive muscle weakness suggests peripheral neuropathy.",
        what_it_evaluates="Peripheral nerve signal speed and muscle electrical response.",
        trigger_cues=("peripheral neuropathy", "progressive numbness", "muscle wasting", "diabetic neuropathy"),
        min_duration_days=14.0,
        later_only=True,
    ),
    # F. Respiratory Investigations
    InvestigationTemplate(
        name="Chest X-ray",
        group="Respiratory Investigations",
        aliases=("chest x-ray", "cxr", "chest xray"),
        purpose_category="diagnostic",
        why_relevant="Evaluates lungs and airways when persistent cough, fever with breathlessness, or suspected pneumonia/TB is present.",
        what_it_evaluates="Lung fields for infection, fluid, or chronic airway changes.",
        trigger_cues=("persistent cough", "cough", "shortness of breath", "tb", "tuberculosis", "pneumonia", "coughing blood"),
        min_duration_days=3.0,
        urgent_cues=("coughing blood", "severe breathlessness"),
        radiation=True,
    ),
    InvestigationTemplate(
        name="Sputum Examination (TB NAAT / AFB; culture if infection persists)",
        group="Respiratory Investigations",
        aliases=("sputum", "afb", "cbnaat", "truenat", "naat", "genexpert"),
        purpose_category="diagnostic",
        why_relevant="Under India's National TB Elimination Programme, a cough lasting 2 weeks or more (or with blood, fever, night sweats or weight loss) should have sputum tested for TB — free at government centres.",
        what_it_evaluates="TB bacteria (and drug resistance with NAAT), or other bacteria causing a chest infection.",
        trigger_cues=("cough", "coughing blood", "blood in sputum", "night sweats", "tb", "tuberculosis", "phlegm"),
        min_duration_days=14.0,
        urgent_cues=("coughing blood", "blood in sputum"),
        interpreted_by="Pulmonologist or General Physician (NTEP DOTS centre)",
    ),
    InvestigationTemplate(
        name="HRCT / CT Chest (Clinician-Directed)",
        group="Respiratory Investigations",
        aliases=("hrct", "ct chest", "ct thorax"),
        purpose_category="diagnostic",
        why_relevant="Considered only after a chest X-ray and specialist review — for example to look for interstitial lung disease, bronchiectasis, or an unexplained X-ray shadow.",
        what_it_evaluates="Detailed lung structure that an X-ray cannot show.",
        trigger_cues=("interstitial lung", "pulmonary fibrosis", "bronchiectasis", "abnormal x-ray", "lung nodule", "coughing blood"),
        min_duration_days=14.0,
        later_only=True,
        radiation=True,
        interpreted_by="Radiologist reports; Pulmonologist decides",
        limitations="Higher radiation than an X-ray; not a first test for a routine cough.",
    ),
    InvestigationTemplate(
        name="Spirometry / Pulmonary Function Test (PFT)",
        group="Respiratory Investigations",
        aliases=("spirometry", "pft", "pulmonary function"),
        purpose_category="diagnostic",
        why_relevant="Measures airflow obstruction when recurring wheezing, asthma, or chronic breathlessness is evaluated.",
        what_it_evaluates="Lung volumes and reversible airway narrowing.",
        trigger_cues=("asthma", "copd", "wheezing", "chronic cough"),
        min_duration_days=7.0,
        later_only=True,
    ),
    # G. Other Specialist Investigations (strictly clinician-gated)
    InvestigationTemplate(
        name="Upper GI Endoscopy / Colonoscopy (Specialist-Directed)",
        group="Specialist Investigations",
        aliases=("endoscopy", "colonoscopy", "ogd"),
        purpose_category="diagnostic",
        why_relevant="Invasive specialist procedure considered only for alarm GI features (persistent difficulty swallowing, GI bleeding, or chronic unexplained symptoms).",
        what_it_evaluates="Direct visualization of upper GI or colonic mucosa.",
        trigger_cues=("dysphagia", "black stool", "gi bleed", "ibd", "crohn", "ulcerative colitis"),
        min_duration_days=7.0,
        later_only=True,
        invasive=True,
        limitations="Invasive procedure requiring gastroenterologist evaluation and consent; never a first-line routine check.",
    ),
    InvestigationTemplate(
        name="Biopsy / Histopathology (Specialist-Directed)",
        group="Specialist Investigations",
        aliases=("biopsy", "histopathology", "fnac"),
        purpose_category="diagnostic",
        why_relevant="Considered only when a specialist needs tissue confirmation for a persistent unexplained lump, non-healing ulcer, or suspected malignancy.",
        what_it_evaluates="Cellular tissue architecture under microscopy.",
        trigger_cues=("persistent lump", "biopsy", "malignancy", "carcinoma", "lymphoma"),
        min_duration_days=14.0,
        later_only=True,
        invasive=True,
        limitations="Invasive sampling performed only after imaging/clinical evaluation by a specialist.",
    ),
)


_INTERPRETER: dict[str, str] = {
    "Complete Blood Count (CBC) & Haemoglobin": "General Physician; Haematologist if counts are markedly abnormal",
    "HbA1c": "General Physician; Endocrinologist if it stays high",
    "Lipid Profile": "General Physician or Cardiologist",
    "Thyroid Function Tests (TSH / Free T4)": "General Physician; Endocrinologist for complex thyroid disease",
    "Liver Function Tests (LFT)": "General Physician; Gastroenterologist / Hepatologist if abnormal",
    "Serum Electrolytes (Sodium, Potassium)": "General Physician (urgent review if very abnormal)",
    "ESR / CRP (Inflammatory Markers)": "General Physician or Rheumatologist",
    "Iron Studies / Ferritin & Vitamin B12": "General Physician; Haematologist if anaemia is unexplained",
    "Urine Routine Examination (Urinalysis)": "General Physician",
    "Urine Culture & Sensitivity": "General Physician or Urologist",
    "Stool Routine Examination / Culture": "General Physician or Gastroenterologist",
    "X-ray (Targeted Site)": "Radiologist reports; Orthopaedic Surgeon acts on it",
    "Ultrasound (Abdomen / Pelvis / Targeted)": "Radiologist reports; the referring specialist acts on it",
    "Doppler Ultrasound": "Radiologist reports; Physician or Vascular Surgeon acts on it",
    "CT Scan (Clinician-Directed)": "Radiologist reports; the referring specialist decides",
    "MRI (Clinician-Directed)": "Radiologist reports; the referring specialist decides",
    "12-lead ECG": "Physician or Cardiologist",
    "Cardiac Biomarkers (Troponin)": "Emergency doctor or Cardiologist",
    "Echocardiography (2D Echo)": "Cardiologist",
    "Holter Monitoring": "Cardiologist",
    "CT Brain / MRI Brain (Clinician-Directed)": "Radiologist reports; Neurologist decides",
    "EEG (Electroencephalogram)": "Neurologist",
    "Nerve Conduction Studies (NCS) / EMG": "Neurologist",
    "Chest X-ray": "Radiologist reports; Physician or Pulmonologist acts on it",
    "Spirometry / Pulmonary Function Test (PFT)": "Pulmonologist",
    "Upper GI Endoscopy / Colonoscopy (Specialist-Directed)": "Gastroenterologist",
    "Biopsy / Histopathology (Specialist-Directed)": "Pathologist reports; the treating specialist decides",
}

_DOMAIN = {
    "Blood Investigations": "blood", "Urine & Stool Investigations": "urine_stool", "Imaging": "imaging",
    "Cardiac Investigations": "cardiac", "Neurological Investigations": "neuro",
    "Respiratory Investigations": "respiratory", "Specialist Investigations": "specialist",
}

_DUR_RE = re.compile(
    r"(\d+(?:\.\d+)?)\s*(day|days|week|weeks|month|months|year|years|দিন|সপ্তাহ|মাস|दिन|हफ़्ते|हफ्ते|महीने)", re.I)


def _days_in(text: str) -> float:
    from app.clinical.specialist_kb import number_words_to_digits

    best = 0.0
    for m in _DUR_RE.finditer(number_words_to_digits(text or "")):
        val, u = float(m.group(1)), m.group(2).lower()
        mult = 365 if u.startswith("year") else 30 if u in ("month", "months", "মাস", "महीने") else 7 if u in ("week", "weeks", "সপ্তাহ", "हफ़्ते", "हफ्ते") else 1
        best = max(best, val * mult)
    return best


def _priority(tpl: InvestigationTemplate, is_urgent: bool) -> str:
    """Routine (reasonable first test) · Conditional (only if findings justify it) · Urgent (same day / emergency)."""
    if is_urgent:
        return "Urgent"
    if tpl.later_only or tpl.invasive or tpl.contrast_risk:
        return "Conditional"
    return "Routine"


def select_investigations(
    signal: str,
    *,
    duration_days: float = 0.0,
    emergency: bool = False,
    pregnant: bool = False,
    renal_risk: bool = False,
    contrast_allergy: bool = False,
    max_items: int = 5,
) -> list[tuple[int, InvestigationTemplate, list[str], dict]]:
    """Pure, deterministic test selection shared by every entry point.

    A test is offered only when the patient's own words / history hit its trigger cues, its minimum duration
    is met, and any extra `requires_all` context is present. Conditional tests (CT, MRI, endoscopy, biopsy …)
    are capped so they never outnumber routine first-line tests, and nothing non-urgent is offered in an emergency.
    """
    low = (signal or "").lower()
    if not low.strip():
        return []
    picked: list[tuple[int, InvestigationTemplate, list[str], dict]] = []
    for tpl in _CATALOGUE:
        if tpl.min_duration_days > 0 and duration_days < tpl.min_duration_days:
            urgent_hit = any(u in low for u in tpl.urgent_cues)
            if not urgent_hit:
                continue
        matched = [cue for cue in tpl.trigger_cues if cue in low]
        if not matched:
            continue
        if tpl.requires_all and not any(r in low for r in tpl.requires_all):
            continue
        is_urgent = any(u in low for u in tpl.urgent_cues) or (emergency and bool(tpl.urgent_cues) and any(c in low for c in tpl.trigger_cues))
        # Never advise routine or later tests in an emergency — they must not delay care
        if emergency and not is_urgent:
            continue
        priority = _priority(tpl, is_urgent)
        notes: list[str] = []
        if pregnant and tpl.radiation:
            notes.append("Pregnancy caution: avoid ionizing radiation unless essential; ask about ultrasound or MRI instead.")
        if tpl.contrast_risk and (renal_risk or contrast_allergy):
            notes.append("Kidney/allergy caution: tell your doctor about kidney disease or a contrast/iodine allergy before any contrast scan.")
        if tpl.invasive:
            notes.append("Invasive test: considered only after a specialist examination and your consent.")
        score = len(matched) * 2 + (6 if is_urgent else 0) - (3 if priority == "Conditional" else 0)
        picked.append((score, tpl, matched, {"priority": priority, "is_urgent": is_urgent, "safety_note": " ".join(notes) or None}))

    picked.sort(key=lambda x: x[0], reverse=True)
    first_line = [p for p in picked if p[3]["priority"] != "Conditional"]
    conditional = [p for p in picked if p[3]["priority"] == "Conditional"]
    # Keep one slot for the most relevant conditional test (e.g. Echo for suspected heart failure) so the specialist's
    # next step is visible, but never let conditional tests outnumber first-line ones.
    n_cond = min(len(conditional), max(1, len(first_line)) if first_line else 1, max(0, max_items - min(len(first_line), max_items - 1)))
    if not first_line:
        n_cond = min(len(conditional), 1)
    out = first_line[: max_items - n_cond] + conditional[:n_cond]
    return sorted(out, key=lambda x: (x[3]["priority"] == "Conditional", -x[0]))


def _as_dict(tpl: InvestigationTemplate, matched: list[str], meta: dict) -> dict:
    priority = meta["priority"]
    lim = f"{tpl.limitations} {meta['safety_note']}".strip() if meta.get("safety_note") else tpl.limitations
    return {
        "investigation_name": tpl.name,
        "investigation_group": tpl.group,
        "domain_category": _DOMAIN.get(tpl.group, "other"),
        "category": tpl.purpose_category,
        "what_it_evaluates": tpl.what_it_evaluates,     # purpose: what the test examines
        "why_relevant": tpl.why_relevant,               # reason: why it may be needed for this patient
        "priority": priority,                           # Routine | Conditional | Urgent
        "priority_context": {"Urgent": "urgent_evaluation", "Conditional": "considered_later"}.get(priority, "initial_evaluation"),
        "stage": "initial_consideration" if priority != "Conditional" else "specialist_later",
        "urgency": "urgent" if priority == "Urgent" else "routine",
        "interpreted_by": tpl.interpreted_by if tpl.interpreted_by != InvestigationTemplate.__dataclass_fields__["interpreted_by"].default
        else _INTERPRETER.get(tpl.name, tpl.interpreted_by),
        "supporting_findings": matched,
        "clinician_decision_required": True,
        "safety_considerations": meta.get("safety_note"),
        "limitations": lim,
    }


def recommend_for_turn(
    signal_text: str,
    *,
    duration_days: float = 0.0,
    urgent: bool = False,
    emergency: bool = False,
    pregnant: bool = False,
    max_items: int = 4,
) -> list[dict]:
    """Synchronous, DB-free investigation suggestions for the CDSS / 12-layer pipeline, voice and direct mode."""
    days = duration_days or _days_in(signal_text)
    low = (signal_text or "").lower()
    renal = any(w in low for w in ("kidney", "ckd", "renal", "creatinine"))
    return [
        _as_dict(tpl, matched, meta)
        for _, tpl, matched, meta in select_investigations(
            signal_text, duration_days=days, emergency=emergency, pregnant=pregnant, renal_risk=renal, max_items=max_items)
    ]


class InvestigationRecommendationEngine:
    """Patient-dependent, safety-filtered investigation considerations, cross-checked against existing lab results."""

    async def recommend(
        self,
        db: AsyncSession,
        cu: CurrentUser,
        *,
        encounter_id: str,
        mem: MemoryContext,
        safety: SafetyAssessment,
        user_text: str = "",
        differentials: list[dict] | None = None,
        max_items: int = 5,
    ) -> list[dict]:
        syms = mem.short_term.get("active_symptoms", [])
        max_days = _days_in(" ".join(str(s.get("duration") or "") for s in syms)) or _days_in(user_text)

        demo = mem.long_term.get("demographics", {})
        pregnant = bool(demo.get("pregnant")) or str(demo.get("pregnancy_status") or "") in ("pregnant", "possibly_pregnant") or any(
            w in (user_text or "").lower() for w in ("pregnant", "pregnancy", "trimester", "গর্ভবতী", "गर्भवती"))
        meds_text = " ".join(m.get("name", "") for m in mem.long_term.get("medications", []) if m.get("name"))
        conds_text = " ".join(c.get("name", "") for c in mem.long_term.get("conditions", []) if c.get("name"))
        allergies_text = " ".join(a.get("name", "") for a in mem.long_term.get("allergies", []) if a.get("name"))

        signal = " ".join([
            user_text or "",
            " ".join(s.get("name", "") for s in syms),
            " ".join(t for s in syms for t in (s.get("triggers") or [])),
            " ".join(s.get("functional_impact") or "" for s in syms),
            meds_text,
            conds_text,
            " ".join(safety.positive_findings),
            " ".join(d.get("explanation", "") for d in (differentials or [])),
            demo.get("diet") or "",
        ]).lower()

        if not signal.strip():
            return []

        picked = select_investigations(
            signal,
            duration_days=max_days,
            emergency=bool(safety.escalate_now),
            pregnant=pregnant,
            renal_risk=any(w in (conds_text + " " + user_text).lower() for w in ("kidney", "ckd", "renal", "creatinine")),
            contrast_allergy=any(w in allergies_text.lower() for w in ("contrast", "iodine", "dye")),
            max_items=max_items,
        )

        existing_labs = list(await db.scalars(
            select(LabResult).where(LabResult.user_id == cu.id).order_by(LabResult.observed_at.desc()).limit(30)
        ))
        old = list(await db.scalars(
            select(ClinicalInvestigation).where(ClinicalInvestigation.user_id == cu.id, ClinicalInvestigation.encounter_id == encounter_id)
        ))
        for row in old:
            await db.delete(row)

        out: list[dict] = []
        for _, tpl, matched, meta in picked:
            item = _as_dict(tpl, matched, meta)
            matched_lab = None
            for lr in existing_labs:
                tname = lr.test_name.lower()
                if any(al in tname for al in tpl.aliases) or fuzz.partial_ratio(tpl.name.lower(), tname) >= 82:
                    matched_lab = lr
                    break
            db.add(ClinicalInvestigation(
                user_id=cu.id,
                encounter_id=encounter_id,
                name=tpl.name,
                purpose_category=tpl.purpose_category,
                urgency=item["urgency"],
                clinician_decision_required=True,
                rationale_enc=cu.cipher.enc(tpl.why_relevant),
                supporting_findings_enc=cu.cipher.enc(json.dumps(matched, ensure_ascii=False)),
                limitations_enc=cu.cipher.enc(item["limitations"]),
                already_in_records=matched_lab is not None,
                matched_lab_id=matched_lab.id if matched_lab else None,
            ))
            item["already_in_records"] = matched_lab is not None
            item["existing_record_summary"] = (
                f"{matched_lab.test_name}: {matched_lab.value or matched_lab.value_text} {matched_lab.unit or ''} ({matched_lab.observed_at.strftime('%Y-%m-%d')})"
                if matched_lab else None
            )
            out.append(item)

        await db.commit()
        return out
