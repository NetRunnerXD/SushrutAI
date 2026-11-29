"""Specialist, qualification and referral knowledge base for SushrutAI's doctor routing.

Single source of truth for *which* doctor, *which* qualification, *when* a General Physician can see the
patient first, *when* a super-specialist is genuinely needed, multi-system referral order, and what to
carry to the visit.

Qualification names follow current Indian nomenclature (NMC for MD/MS/DM/MCh, NBEMS for DNB/DrNB):
  * Broad-speciality (postgraduate) degrees: MD (medical), MS (surgical), DNB (NBEMS equivalent).
  * Super-speciality degrees: DM (medical), MCh (surgical), DrNB (NBEMS equivalent).
  * Recognised postgraduate diplomas (DO, DLO, DCH, DGO, DVD) are listed only where they still apply.
A super-speciality degree is NOT "better" than MD/MS in general — it is the right fit only when the
problem needs that depth. This module never names a real doctor or claims anyone is certified.
"""
from __future__ import annotations

import re
from dataclasses import dataclass

QUALIFICATION_GLOSSARY: dict[str, str] = {
    "MBBS": "Basic medical degree (Bachelor of Medicine & Bachelor of Surgery). A registered MBBS doctor can examine you, treat common illnesses and refer you to the right specialist.",
    "MD": "Doctor of Medicine — a 3-year postgraduate degree in a medical speciality (e.g. MD General Medicine, MD Paediatrics, MD Psychiatry).",
    "MS": "Master of Surgery — a 3-year postgraduate degree in a surgical speciality (e.g. MS Orthopaedics, MS ENT, MS Ophthalmology).",
    "DNB": "Diplomate of National Board — the NBEMS postgraduate specialist qualification, recognised as equivalent to MD/MS in the same speciality.",
    "DM": "Doctorate of Medicine — a super-speciality degree taken after MD (e.g. DM Cardiology, DM Neurology).",
    "MCh": "Magister Chirurgiae — a surgical super-speciality degree taken after MS (e.g. MCh Urology, MCh Neurosurgery).",
    "DrNB": "Doctorate of National Board — the NBEMS super-speciality qualification, recognised as equivalent to DM/MCh in the same speciality.",
}

CREDENTIAL_VERIFY_NOTE = (
    "Check any individual doctor's registration on the NMC Indian Medical Register or your State Medical Council; "
    "SushrutAI does not verify or recommend named doctors."
)


@dataclass(frozen=True)
class Specialist:
    key: str                       # matches routing SPECIALTY_CATALOG names
    doctor_title: str              # what the patient asks for at the hospital
    department: str
    specialist_qualification: str  # broad-speciality level (MD / MS / DNB / diploma)
    super_qualification: str | None = None  # DM / MCh / DrNB when a super-speciality exists
    pathway: str = ""              # how the qualification is earned, in one line
    conditions: tuple[str, ...] = ()
    gp_first_ok: bool = True       # can a General Physician (MBBS / MD Medicine) reasonably assess first?
    gp_first_note: str = ""
    super_when: str = ""           # what makes the super-specialist necessary
    carry: tuple[str, ...] = ()
    emergency_signs: tuple[str, ...] = ()

    @property
    def tier_needed_label(self) -> str:
        return self.super_qualification or self.specialist_qualification


_GP = Specialist(
    key="General Medicine",
    doctor_title="General Physician",
    department="General Medicine (OPD)",
    specialist_qualification="MBBS (primary care) or MD / DNB General Medicine (physician)",
    pathway="MBBS, optionally followed by MD or DNB General Medicine",
    conditions=("short-lived fever", "mild infections", "undifferentiated or multi-system complaints", "routine check-ups"),
    gp_first_note="A physician is the right first doctor for new, mild or unclear symptoms, and refers onward if needed.",
    carry=("List of current medicines", "Any recent blood or urine reports"),
    emergency_signs=("Chest pain or pressure", "Severe breathlessness", "Confusion, fainting or a seizure", "Sudden weakness of one side of the body"),
)

SPECIALISTS: dict[str, Specialist] = {s.key: s for s in (
    _GP,
    Specialist(
        key="Internal Medicine",
        doctor_title="Consultant Physician (Internal Medicine)",
        department="General / Internal Medicine",
        specialist_qualification="MD / DNB General Medicine",
        pathway="MBBS → MD or DNB General Medicine",
        conditions=("multiple chronic diseases together", "unexplained weight loss or prolonged fatigue", "fever without a clear source"),
        gp_first_note="An MD physician is the right first specialist when several organ systems may be involved.",
        carry=("All previous prescriptions and discharge summaries", "Blood sugar / BP records"),
        emergency_signs=("Confusion or drowsiness", "Very high fever with stiff neck", "Breathlessness at rest"),
    ),
    Specialist(
        key="Emergency Medicine",
        doctor_title="Emergency Department (Casualty)",
        department="Emergency Medicine",
        specialist_qualification="MD / DNB Emergency Medicine (casualty is staffed by MBBS doctors under them)",
        pathway="MBBS → MD or DNB Emergency Medicine",
        gp_first_ok=False,
        gp_first_note="Do not wait for an outpatient appointment — go to the nearest emergency department.",
        carry=("Current medicines (or the strips)", "Any recent ECG or reports, if easy to grab — do not delay for them"),
        emergency_signs=("Call 108 / 112 now if symptoms are severe or worsening",),
    ),
    Specialist(
        key="Pulmonology",
        doctor_title="Pulmonologist (Chest Physician)",
        department="Respiratory Medicine / Pulmonary Medicine",
        specialist_qualification="MD / DNB Respiratory Medicine (also titled Pulmonary Medicine or TB & Respiratory Diseases)",
        super_qualification="DM Pulmonary, Critical Care and Sleep Medicine",
        pathway="MBBS → MD or DNB Respiratory Medicine",
        conditions=("asthma", "COPD", "cough lasting over 2–3 weeks", "recurrent chest infections", "unexplained breathlessness", "TB follow-up", "interstitial lung disease"),
        gp_first_note="A General Physician can start the evaluation for a new cough; see a Pulmonologist directly for wheezing, cough beyond 3 weeks, blood in sputum, or known asthma/COPD.",
        super_when="Interstitial lung disease, severe or ventilator-level respiratory failure, or complex sleep-disordered breathing.",
        carry=("Previous chest X-rays or CT films/CDs", "Inhaler names and how you use them", "Smoking/occupational exposure history", "Any sputum or TB test reports"),
        emergency_signs=("Breathlessness at rest or unable to speak full sentences", "Blue lips or fingertips", "Coughing up more than a spoonful of blood", "Chest pain with breathlessness"),
    ),
    Specialist(
        key="Cardiology",
        doctor_title="Cardiologist",
        department="Cardiology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial cardiac evaluation",
        super_qualification="DM Cardiology or DrNB Cardiology",
        pathway="MBBS → MD/DNB General Medicine → DM or DrNB Cardiology",
        conditions=("palpitations or rhythm problems", "suspected heart disease or angina", "heart failure", "hypertension with complications", "fainting on exertion"),
        gp_first_ok=True,
        gp_first_note="A physician can do the first ECG and risk assessment for mild, intermittent palpitations; chest pain on exertion, fainting, or known heart disease should go to a Cardiologist.",
        super_when="Suspected coronary disease, heart failure, significant arrhythmia, valve disease, or any need for angiography, stenting or a pacemaker.",
        carry=("Old ECGs and Echo reports", "BP readings at home", "Sugar and lipid reports", "All heart / BP / blood-thinner medicines"),
        emergency_signs=("Chest pain or pressure lasting more than 5 minutes, especially with sweating", "Fainting or near-fainting", "Breathlessness lying flat or at rest", "Very fast or irregular heartbeat with dizziness"),
    ),
    Specialist(
        key="Neurology",
        doctor_title="Neurologist",
        department="Neurology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial assessment",
        super_qualification="DM Neurology or DrNB Neurology",
        pathway="MBBS → MD/DNB General Medicine → DM or DrNB Neurology",
        conditions=("migraine and recurrent headache", "seizures", "numbness or tingling (neuropathy)", "tremor and movement disorders", "memory problems", "vertigo of nervous-system origin"),
        gp_first_note="Occasional tension-type headache can be handled by a physician; recurrent migraine, seizures, numbness/weakness or tremor should be seen by a Neurologist.",
        super_when="Seizures, stroke follow-up, progressive weakness or numbness, movement disorders, or headaches with neurological signs.",
        carry=("Headache or seizure diary (date, time, duration, triggers)", "Any CT/MRI films and reports", "A video of the episode if a family member recorded one", "Current medicines"),
        emergency_signs=("Sudden weakness, numbness or drooping of face, arm or leg — especially one side", "Slurred speech or confusion", "Worst-ever sudden headache", "A seizure lasting more than 5 minutes"),
    ),
    Specialist(
        key="Neurosurgery",
        doctor_title="Neurosurgeon",
        department="Neurosurgery",
        specialist_qualification="MS General Surgery (before super-speciality training)",
        super_qualification="MCh Neurosurgery or DrNB Neurosurgery",
        pathway="MBBS → MS General Surgery → MCh/DrNB Neurosurgery (or a 6-year direct MCh/DrNB after MBBS)",
        conditions=("brain or spinal tumours", "spinal cord compression", "serious head injury", "aneurysm"),
        gp_first_ok=False,
        gp_first_note="Usually reached via a Neurologist, emergency department or imaging that shows a surgical problem.",
        super_when="Always — neurosurgical problems are managed only by MCh/DrNB Neurosurgeons.",
        carry=("All CT/MRI films and reports", "Neurologist's notes"),
        emergency_signs=("Head injury with vomiting, drowsiness or a seizure", "New loss of bladder/bowel control with back pain", "Rapidly worsening leg weakness"),
    ),
    Specialist(
        key="Nephrology",
        doctor_title="Nephrologist",
        department="Nephrology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial kidney evaluation",
        super_qualification="DM Nephrology or DrNB Nephrology",
        pathway="MBBS → MD/DNB General Medicine → DM or DrNB Nephrology",
        conditions=("chronic kidney disease", "rising creatinine", "protein in urine", "electrolyte disorders", "dialysis care"),
        gp_first_note="A physician can order first kidney tests; abnormal creatinine/eGFR, protein in urine, or kidney disease with diabetes/BP needs a Nephrologist.",
        super_when="Confirmed or suspected CKD, nephrotic syndrome, rapidly rising creatinine, or dialysis decisions.",
        carry=("All creatinine/eGFR and urine reports in date order", "BP and sugar records", "Ultrasound KUB report", "Medicine list including painkillers"),
        emergency_signs=("Passing very little or no urine", "Breathlessness with body swelling", "Confusion or extreme weakness", "Very high BP with headache or vision change"),
    ),
    Specialist(
        key="Urology",
        doctor_title="Urologist",
        department="Urology",
        specialist_qualification="MS / DNB General Surgery",
        super_qualification="MCh Urology or DrNB Urology (earlier titled DNB Genito-Urinary Surgery)",
        pathway="MBBS → MS/DNB General Surgery → MCh or DrNB Urology",
        conditions=("kidney / ureteric stones", "prostate enlargement", "blood in urine", "urinary obstruction or retention", "testicular pain"),
        gp_first_ok=False,
        gp_first_note="Stones, prostate problems, blood in urine and urinary obstruction are best assessed directly by a Urologist.",
        super_when="Urology is itself a surgical super-speciality — choose MCh/DrNB Urology.",
        carry=("Ultrasound KUB / CT KUB reports", "Urine routine and culture reports", "PSA report if done", "Stone analysis if any stone was passed"),
        emergency_signs=("Unable to pass urine with a painful, full bladder", "Severe flank pain with fever or vomiting", "Sudden severe testicular pain", "Heavy blood in urine with clots"),
    ),
    Specialist(
        key="Gastroenterology",
        doctor_title="Gastroenterologist",
        department="Gastroenterology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial GI evaluation",
        super_qualification="DM Gastroenterology or DrNB Gastroenterology",
        pathway="MBBS → MD/DNB General Medicine → DM or DrNB Gastroenterology",
        conditions=("chronic acidity or reflux not settling", "inflammatory bowel disease", "long-standing diarrhoea or constipation", "difficulty swallowing", "GI bleeding", "pancreatitis"),
        gp_first_note="Short-lived acidity, mild loose motions or a single episode of vomiting can be handled by a physician; persistent, recurrent or alarm GI symptoms need a Gastroenterologist.",
        super_when="Alarm features (bleeding, weight loss, difficulty swallowing), suspected IBD, pancreatitis, or when endoscopy is needed.",
        carry=("Previous endoscopy / ultrasound reports", "LFT, CBC and stool reports", "Food–symptom diary", "Medicine list including painkillers and antacids"),
        emergency_signs=("Vomiting blood or black, tarry stools", "Severe abdominal pain with a hard, rigid belly", "Unable to keep any fluids down for a day", "Yellow eyes with confusion or drowsiness"),
    ),
    Specialist(
        key="Hepatology",
        doctor_title="Hepatologist / Gastroenterologist (Liver)",
        department="Hepatology / Gastroenterology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial liver evaluation",
        super_qualification="DM Hepatology, or DM / DrNB Gastroenterology with hepatology practice",
        pathway="MBBS → MD/DNB General Medicine → DM Hepatology or DM/DrNB Gastroenterology",
        conditions=("jaundice", "hepatitis B / C", "fatty liver with abnormal enzymes", "cirrhosis", "fluid in the abdomen (ascites)"),
        gp_first_note="A physician can start jaundice and liver-enzyme tests; cirrhosis, chronic hepatitis or ascites needs a liver specialist.",
        super_when="Chronic hepatitis, cirrhosis, ascites, portal hypertension, or liver-transplant evaluation.",
        carry=("All LFT reports in date order", "Hepatitis B/C test reports", "Ultrasound / FibroScan reports", "Alcohol and medicine history"),
        emergency_signs=("Vomiting blood or black stools", "Confusion or excessive sleepiness with jaundice", "Rapidly increasing belly swelling with breathlessness"),
    ),
    Specialist(
        key="Endocrinology",
        doctor_title="Endocrinologist",
        department="Endocrinology",
        specialist_qualification="MD / DNB General Medicine (physician) — manages most uncomplicated diabetes and thyroid problems",
        super_qualification="DM Endocrinology or DrNB Endocrinology",
        pathway="MBBS → MD/DNB General Medicine → DM or DrNB Endocrinology",
        conditions=("diabetes that stays uncontrolled", "thyroid disorders", "PCOS / hormonal imbalance", "adrenal or pituitary problems", "recurrent low sugar"),
        gp_first_note="Newly found or well-controlled type 2 diabetes and simple hypothyroidism are routinely managed by a physician; uncontrolled diabetes, recurrent hypos, or pituitary/adrenal problems need an Endocrinologist.",
        super_when="HbA1c staying high despite treatment, insulin pump or complex insulin plans, pituitary/adrenal disease, or thyroid nodules/overactivity.",
        carry=("Sugar log (fasting and after meals)", "HbA1c, thyroid and kidney reports", "Insulin/tablet names with doses and timing"),
        emergency_signs=("Sugar below 70 mg/dL with confusion or sweating", "Sugar above 300 mg/dL with vomiting, fast breathing or drowsiness", "Very fast heartbeat with high fever in a thyroid patient"),
    ),
    Specialist(
        key="Orthopaedics",
        doctor_title="Orthopaedic Surgeon",
        department="Orthopaedics",
        specialist_qualification="MS Orthopaedics / DNB Orthopaedics (D Ortho diploma in older practice)",
        pathway="MBBS → MS or DNB Orthopaedics (sub-speciality fellowships such as spine, joint replacement or sports)",
        conditions=("fractures and injuries", "joint pain and arthritis", "back and neck problems", "sprains and ligament injuries"),
        gp_first_note="A physician can handle mild muscle aches; injuries, suspected fractures, joint swelling or persistent back pain should see an Orthopaedic Surgeon.",
        carry=("X-ray films/reports", "Details of the injury (how, when)", "Pain medicines already taken"),
        emergency_signs=("Obvious deformity or bone poking through skin", "Cold, pale or numb limb after injury", "Back pain with new leg weakness or loss of bladder control"),
    ),
    Specialist(
        key="Rheumatology",
        doctor_title="Rheumatologist",
        department="Clinical Immunology & Rheumatology",
        specialist_qualification="MD / DNB General Medicine (physician) for initial assessment",
        super_qualification="DM Clinical Immunology & Rheumatology or DrNB Rheumatology",
        pathway="MBBS → MD/DNB General Medicine (or Paediatrics) → DM/DrNB Rheumatology",
        conditions=("rheumatoid arthritis", "lupus (SLE)", "inflammatory back pain", "gout", "vasculitis"),
        gp_first_note="Many joints swelling with long morning stiffness should go to a Rheumatologist; a single painful joint after injury belongs with Orthopaedics.",
        super_when="Suspected autoimmune disease (RA, lupus, vasculitis, spondyloarthritis) needing immune-modulating treatment.",
        carry=("Joint pain pattern and morning-stiffness duration", "ESR/CRP, RA factor, anti-CCP, ANA reports", "Photos of any rash or swollen joints"),
        emergency_signs=("High fever with a hot, very swollen joint", "New breathlessness or chest pain in a lupus patient"),
    ),
    Specialist(
        key="Dermatology",
        doctor_title="Dermatologist",
        department="Dermatology, Venereology & Leprosy",
        specialist_qualification="MD Dermatology, Venereology & Leprosy (DVL) / DNB DVL / DVD diploma",
        pathway="MBBS → MD/DNB DVL (or the older DVD diploma)",
        conditions=("persistent rashes", "eczema", "psoriasis", "acne", "fungal infections", "hair and nail disorders", "pigment changes"),
        gp_first_note="Skin problems are best assessed directly by a Dermatologist; a physician can treat a simple short-lived rash.",
        carry=("Photos showing how the rash changed", "Names of creams/soaps used", "Any new medicine started before the rash"),
        emergency_signs=("Rash with skin peeling or blisters in the mouth/eyes", "Swelling of lips, tongue or throat", "Rapidly spreading red, hot, painful skin with fever"),
    ),
    Specialist(
        key="ENT",
        doctor_title="ENT Specialist (Otorhinolaryngologist)",
        department="ENT (Otorhinolaryngology)",
        specialist_qualification="MS ENT / DNB ENT (DLO diploma in older practice)",
        pathway="MBBS → MS or DNB Otorhinolaryngology",
        conditions=("ear infection or discharge", "hearing loss or ringing", "sinus problems", "tonsils, throat and voice problems", "nose bleeds"),
        gp_first_note="Ear, nose and throat problems lasting more than a few days, hearing loss or voice change should see an ENT Specialist directly.",
        carry=("Hearing test (audiometry) reports", "Sinus X-ray/CT reports", "Duration of voice change"),
        emergency_signs=("Sudden hearing loss in one ear (see within 24–48 h)", "Difficulty breathing or noisy breathing", "Nose bleed not stopping after 20 minutes of pressure", "Unable to swallow saliva"),
    ),
    Specialist(
        key="Ophthalmology",
        doctor_title="Ophthalmologist (Eye Specialist)",
        department="Ophthalmology",
        specialist_qualification="MS Ophthalmology / DNB Ophthalmology / DO diploma",
        pathway="MBBS → MS/DNB Ophthalmology (retina, glaucoma or cornea fellowships for sub-speciality care)",
        conditions=("vision problems", "red or painful eye", "cataract", "glaucoma", "diabetic eye check", "floaters / retinal problems"),
        gp_first_ok=False,
        gp_first_note="Eye problems need an eye examination by an Ophthalmologist; an optometrist only checks glasses power.",
        carry=("Current glasses/prescription", "Sugar and BP records if diabetic or hypertensive", "Eye drops in use"),
        emergency_signs=("Sudden loss or curtain-like dimming of vision", "Severe eye pain with redness, headache and vomiting", "Chemical or injury to the eye"),
    ),
    Specialist(
        key="Obstetrics",
        doctor_title="Obstetrician",
        department="Obstetrics & Gynaecology",
        specialist_qualification="MS / MD Obstetrics & Gynaecology / DNB OBG (DGO diploma in older practice)",
        pathway="MBBS → MS/MD or DNB Obstetrics & Gynaecology",
        conditions=("pregnancy care", "bleeding or pain in pregnancy", "high BP or sugar in pregnancy", "reduced baby movements"),
        gp_first_ok=False,
        gp_first_note="Any pregnancy-related concern should go directly to an Obstetrician.",
        carry=("Antenatal card and all scan reports", "Blood group, Hb, sugar and thyroid reports", "Medicines and supplements"),
        emergency_signs=("Bleeding or leaking fluid from the vagina", "Severe headache, blurred vision or swelling of face in pregnancy", "Reduced or no baby movements", "Severe abdominal pain or fits"),
    ),
    Specialist(
        key="Gynaecology",
        doctor_title="Gynaecologist",
        department="Obstetrics & Gynaecology",
        specialist_qualification="MS / MD Obstetrics & Gynaecology / DNB OBG",
        pathway="MBBS → MS/MD or DNB Obstetrics & Gynaecology",
        conditions=("menstrual problems", "heavy or irregular periods", "pelvic pain", "vaginal discharge", "menopause", "fertility concerns"),
        gp_first_ok=False,
        gp_first_note="Menstrual and reproductive-health problems are best assessed directly by a Gynaecologist.",
        carry=("Period dates for the last 3 cycles", "Pelvic ultrasound and Hb/thyroid reports", "Contraceptive or hormone medicines"),
        emergency_signs=("Very heavy bleeding soaking a pad every hour", "Severe one-sided lower abdominal pain with a missed period (possible ectopic pregnancy)", "Fainting with abdominal pain"),
    ),
    Specialist(
        key="Paediatrics",
        doctor_title="Paediatrician",
        department="Paediatrics",
        specialist_qualification="MD Paediatrics / DNB Paediatrics (DCH diploma in older practice)",
        super_qualification="DM / DrNB in a paediatric super-speciality (e.g. Neonatology, Paediatric Cardiology) only when needed",
        pathway="MBBS → MD/DNB Paediatrics",
        conditions=("childhood illnesses", "fever in children", "growth and development concerns", "vaccination", "newborn care"),
        gp_first_ok=False,
        gp_first_note="Children are best assessed by a Paediatrician, especially infants and toddlers.",
        super_when="Complex conditions such as congenital heart disease, neonatal intensive care, or childhood cancers.",
        carry=("Vaccination card", "Growth/weight chart", "Medicines given with doses"),
        emergency_signs=("Fast or difficult breathing, or chest indrawing", "Not feeding, very sleepy or hard to wake", "Fits", "Fewer wet nappies / no urine for 8 hours"),
    ),
    Specialist(
        key="Psychiatry",
        doctor_title="Psychiatrist",
        department="Psychiatry",
        specialist_qualification="MD Psychiatry / DNB Psychiatry",
        pathway="MBBS → MD/DNB Psychiatry",
        conditions=("depression", "severe or persistent anxiety and panic", "sleep problems with low mood", "psychosis", "addiction", "OCD"),
        gp_first_note="A Psychiatrist is the right doctor for mental-health conditions; a clinical psychologist provides therapy but cannot prescribe.",
        carry=("Sleep and mood diary", "Past psychiatric prescriptions", "A trusted family member, if you wish"),
        emergency_signs=("Thoughts of harming yourself or others — call Tele-MANAS 14416 or 112 now", "Hearing voices telling you to do harmful things", "Not eating or drinking for days"),
    ),
    Specialist(
        key="Oncology",
        doctor_title="Oncologist",
        department="Oncology",
        specialist_qualification="MD / DNB Radiation Oncology (radiotherapy)",
        super_qualification="DM / DrNB Medical Oncology (chemotherapy & targeted therapy) or MCh / DrNB Surgical Oncology (cancer surgery)",
        pathway="Medical: MD Medicine → DM/DrNB Medical Oncology · Surgical: MS Surgery → MCh/DrNB Surgical Oncology · Radiation: MBBS → MD/DNB Radiation Oncology",
        conditions=("suspected or confirmed cancer", "unexplained lump", "abnormal biopsy"),
        gp_first_ok=True,
        gp_first_note="A suspicious lump or symptom is first evaluated by a physician or surgeon; once cancer is confirmed, the oncology team decides on surgery, chemotherapy or radiation.",
        super_when="Confirmed or strongly suspected cancer — which oncologist depends on the cancer type and planned treatment.",
        carry=("Biopsy / histopathology reports", "All scan reports and films", "Treatment summaries"),
        emergency_signs=("Fever above 100.4°F during chemotherapy", "Uncontrolled bleeding", "Sudden weakness of legs with back pain"),
    ),
    Specialist(
        key="Haematology",
        doctor_title="Haematologist",
        department="Clinical Haematology",
        specialist_qualification="MD / DNB General Medicine (physician) — evaluates simple iron-deficiency anaemia",
        super_qualification="DM Clinical Haematology or DrNB Clinical Haematology",
        pathway="MBBS → MD/DNB General Medicine (or Pathology) → DM/DrNB Clinical Haematology",
        conditions=("anaemia not explained or not improving", "low platelets", "bleeding or clotting disorders", "thalassaemia / sickle cell", "blood cancers"),
        gp_first_note="Simple iron-deficiency anaemia is managed by a physician; unexplained or severe anaemia, low platelets, or clotting problems need a Haematologist.",
        super_when="Low counts in more than one cell line, abnormal cells on the blood film, clotting disorders, thalassaemia/sickle cell, or suspected leukaemia/lymphoma.",
        carry=("All CBC reports in date order", "Peripheral smear, iron studies, B12/folate reports", "Family history of blood disorders"),
        emergency_signs=("Bleeding that will not stop", "Many new purple spots on the skin", "Fever with very low counts", "Severe breathlessness with extreme paleness"),
    ),
    Specialist(
        key="Infectious Disease",
        doctor_title="Physician / Infectious Disease Specialist",
        department="General Medicine / Infectious Diseases",
        specialist_qualification="MD / DNB General Medicine",
        super_qualification="DM Infectious Diseases",
        pathway="MBBS → MD/DNB General Medicine → DM Infectious Diseases",
        conditions=("dengue", "malaria", "typhoid", "tuberculosis", "HIV", "fever lasting more than a week"),
        gp_first_note="Most fevers and common infections (dengue, malaria, typhoid) are managed by an MD physician.",
        super_when="Drug-resistant TB, HIV with complications, fever of unknown origin despite tests, or infections in transplant/cancer patients.",
        carry=("Fever chart with readings", "CBC, dengue/malaria/typhoid test reports", "Travel and exposure history"),
        emergency_signs=("Bleeding gums or spots with fever", "Fever with confusion or a stiff neck", "Persistent vomiting or no urine for 8 hours"),
    ),
    Specialist(
        key="General Surgery",
        doctor_title="General Surgeon",
        department="General Surgery",
        specialist_qualification="MS General Surgery / DNB General Surgery",
        pathway="MBBS → MS or DNB General Surgery",
        conditions=("hernia", "appendicitis", "gallstones", "abscess", "lumps and bumps", "piles and fistula", "diabetic foot wounds"),
        gp_first_ok=False,
        gp_first_note="Surgical problems such as hernia, gallstones or abscesses should be assessed directly by a General Surgeon.",
        carry=("Ultrasound reports", "Sugar reports if diabetic", "Blood thinner details"),
        emergency_signs=("Severe abdominal pain with vomiting and fever", "A hernia that becomes painful, hard and cannot be pushed back", "Spreading redness and fever around a wound"),
    ),
    Specialist(
        key="Physical Medicine and Rehabilitation",
        doctor_title="PMR Specialist (Physiatrist)",
        department="Physical Medicine & Rehabilitation",
        specialist_qualification="MD / DNB Physical Medicine & Rehabilitation",
        pathway="MBBS → MD/DNB PMR",
        conditions=("recovery after stroke or fracture", "chronic mobility problems", "spasticity", "chronic back pain rehabilitation"),
        carry=("Discharge summaries", "Physiotherapy notes", "Mobility aids you use"),
        emergency_signs=("New weakness or speech change", "Calf pain and swelling after long bed rest"),
    ),
    Specialist(
        key="Dentistry",
        doctor_title="Dental Surgeon",
        department="Dentistry",
        specialist_qualification="BDS (general dentist) / MDS (dental speciality, e.g. Oral & Maxillofacial Surgery)",
        pathway="BDS → MDS in a dental speciality",
        conditions=("toothache", "gum swelling or bleeding", "wisdom-tooth pain", "jaw pain"),
        gp_first_ok=False,
        gp_first_note="Tooth and gum problems go directly to a dentist.",
        carry=("Dental X-rays if any", "Medicines including blood thinners"),
        emergency_signs=("Facial swelling spreading to the eye or neck", "Difficulty opening the mouth or swallowing with fever"),
    ),
)}


_NUMBER_WORDS = {
    "a": 1, "an": 1, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8,
    "nine": 9, "ten": 10, "eleven": 11, "twelve": 12, "fifteen": 15, "twenty": 20, "thirty": 30,
    "couple of": 2, "a couple of": 2, "few": 3, "a few": 3, "several": 3,
    "এক": 1, "দুই": 2, "তিন": 3, "চার": 4, "পাঁচ": 5, "ছয়": 6, "সাত": 7, "দশ": 10,
    "एक": 1, "दो": 2, "तीन": 3, "चार": 4, "पांच": 5, "पाँच": 5, "छह": 6, "सात": 7, "दस": 10,
}
_NUM_WORD_RE = re.compile(
    r"(?<![\w])(" + "|".join(sorted((re.escape(k) for k in _NUMBER_WORDS), key=len, reverse=True)) + r")\s+"
    r"(?=(?:day|days|week|weeks|month|months|year|years|দিন|সপ্তাহ|মাস|বছর|दिन|हफ़्ते|हफ्ते|सप्ताह|महीने|महीना|साल)\b)",
    re.IGNORECASE,
)


def number_words_to_digits(text: str) -> str:
    """'one month' -> '1 month', 'a couple of weeks' -> '2 weeks' (only when followed by a time unit)."""
    return _NUM_WORD_RE.sub(lambda m: f"{_NUMBER_WORDS[m.group(1).lower()]} ", text or "")


# Best-guess specialist for vague complaints that match no organ profile (targeted care instead of a GP visit).
# Ordered: the first matching cue wins.
VAGUE_COMPLAINT_SPECIALTY: tuple[tuple[tuple[str, ...], str], ...] = (
    (("fever", "জ্বর", "बुखार", "chills"), "Infectious Disease"),
    (("dizz", "giddy", "spinning", "faint", "মাথা ঘোর", "মাথা ঘুর", "चक्कर"), "Neurology"),
    (("headache", "head heaviness", "মাথাব্যথা", "সিরদর্দ", "सिरदर्द"), "Neurology"),
    (("tired", "fatigue", "weak", "exhaust", "no energy", "দুর্বল", "ক্লান্ত", "कमजोरी", "थकान"), "Endocrinology"),
    (("weight loss", "weight gain", "thirst", "ওজন", "वजन"), "Endocrinology"),
    (("pale", "anaemi", "anemi", "bruis"), "Haematology"),
    (("cough", "cold", "breath", "কাশি", "খাঁস", "खांसी", "सांस"), "Pulmonology"),
    (("throat", "ear", "nose", "sinus", "গলা", "कान", "गला"), "ENT"),
    (("stomach", "belly", "acidity", "gas", "nausea", "vomit", "loose motion", "পেট", "বমি", "पेट", "उल्टी"), "Gastroenterology"),
    (("urine", "urinat", "প্রস্রাব", "पेशाब"), "Urology"),
    (("pain", "ache", "ব্যথা", "दर्द"), "Orthopaedics"),
    (("itch", "rash", "skin", "চুলকানি", "खुजली"), "Dermatology"),
    (("sleep", "stress", "worry", "sad", "ঘুম", "নিদ্রা", "नींद", "तनाव"), "Psychiatry"),
)


def vague_complaint_specialty(signal: str) -> str | None:
    low = (signal or "").lower()
    for cues, spec in VAGUE_COMPLAINT_SPECIALTY:
        if any(c in low for c in cues):
            return spec
    return None


def specialist_for(key: str | None) -> Specialist:
    return SPECIALISTS.get(key or "", _GP)


def glossary_for(*quals: str) -> dict[str, str]:
    """Only the qualification abbreviations that actually appear in the recommendation text."""
    text = " ".join(q for q in quals if q)
    out: dict[str, str] = {}
    for abbr, desc in QUALIFICATION_GLOSSARY.items():
        # DNB must not match inside DrNB, MD must not match inside MDS
        if re.search(rf"(?<![A-Za-z]){re.escape(abbr)}(?![A-Za-z])", text):
            out[abbr] = desc
    return out


# --------------------------------------------------------------------- multi-system referral patterns
@dataclass(frozen=True)
class SecondaryReferral:
    specialty: str
    when: str  # findings that justify this second referral


@dataclass(frozen=True)
class MultiSystemPattern:
    key: str
    cue_groups: tuple[tuple[str, ...], ...]   # every group must have at least one cue present
    primary: str
    why_first: str
    secondary: tuple[SecondaryReferral, ...] = ()
    considerations: tuple[str, ...] = ()      # body systems to rule out


MULTI_SYSTEM_PATTERNS: tuple[MultiSystemPattern, ...] = (
    MultiSystemPattern(
        key="breathless_oedema_fatigue",
        cue_groups=(
            ("breathless", "shortness of breath", "breathing difficulty", "শ্বাসকষ্ট", "सांस फूल"),
            ("leg swelling", "swollen legs", "swollen ankles", "ankle swelling", "feet swelling", "pedal oedema", "pedal edema", "পা ফোলা", "पैरों में सूजन"),
        ),
        primary="Cardiology",
        why_first="Breathlessness with leg swelling most often needs heart-failure to be ruled out first, which needs an ECG and Echo.",
        secondary=(
            SecondaryReferral("Nephrology", "Creatinine/eGFR is abnormal, or urine shows protein, or there is facial/eyelid puffiness."),
            SecondaryReferral("Pulmonology", "Echo is normal but breathlessness persists, or there is wheeze, chronic cough or a long smoking history."),
            SecondaryReferral("Haematology", "Haemoglobin is low without an obvious cause such as heavy periods or GI bleeding."),
        ),
        considerations=("Heart failure or valve disease", "Kidney disease with fluid retention", "Chronic lung disease", "Anaemia", "Thyroid disorder", "Low protein (liver disease or malnutrition)"),
    ),
    MultiSystemPattern(
        key="diabetes_tingling",
        cue_groups=(("diabetes", "sugar", "ডায়াবেটিস", "शुगर"), ("tingling", "numbness", "burning feet", "ঝিঁঝিঁ", "झुनझुनी")),
        primary="Endocrinology",
        why_first="Tingling in a person with diabetes is most often linked to sugar control, so sugar control is reviewed first.",
        secondary=(
            SecondaryReferral("Neurology", "Weakness, one-sided symptoms, rapid progression, or nerve tests showing an unusual pattern."),
            SecondaryReferral("Haematology", "Vitamin B12 is low or anaemia is present (common with long-term metformin)."),
        ),
        considerations=("Diabetic neuropathy", "Vitamin B12 deficiency", "Thyroid disorder", "Nerve compression in the spine"),
    ),
    MultiSystemPattern(
        key="jaundice_abdominal",
        cue_groups=(("jaundice", "yellow eyes", "জন্ডিস", "पीलिया"), ("abdominal pain", "right upper", "belly swelling", "abdominal swelling", "পেট ব্যথা", "पेट दर्द")),
        primary="Gastroenterology",
        why_first="Jaundice with abdominal pain can come from the liver, gall bladder or pancreas, all handled by a Gastroenterologist.",
        secondary=(
            SecondaryReferral("General Surgery", "Ultrasound shows gallstones blocking the bile duct or an acute surgical abdomen."),
            SecondaryReferral("Hepatology", "Liver tests suggest chronic hepatitis or cirrhosis."),
        ),
        considerations=("Viral hepatitis", "Gallstones blocking the bile duct", "Alcohol- or medicine-related liver injury", "Pancreatic disease"),
    ),
    MultiSystemPattern(
        key="palpitation_weight_tremor",
        cue_groups=(("palpitation", "fast heartbeat", "বুক ধড়ফড়", "धड़कन"), ("weight loss", "tremor", "heat intolerance", "sweating")),
        primary="Endocrinology",
        why_first="Palpitations with weight loss, tremor or sweating commonly point to an overactive thyroid, which is checked first.",
        secondary=(
            SecondaryReferral("Cardiology", "ECG shows an arrhythmia, or palpitations continue after thyroid levels are normal."),
            SecondaryReferral("Psychiatry", "Thyroid and heart tests are normal and episodes match panic attacks."),
        ),
        considerations=("Overactive thyroid", "Heart rhythm disorder", "Anaemia", "Anxiety / panic disorder"),
    ),
)


def match_multi_system(signal: str) -> MultiSystemPattern | None:
    low = (signal or "").lower()
    for p in MULTI_SYSTEM_PATTERNS:
        if all(any(c in low for c in grp) for grp in p.cue_groups):
            return p
    return None
