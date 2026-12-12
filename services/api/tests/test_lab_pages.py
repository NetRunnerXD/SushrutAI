"""Lab report PDFs: every page is read, not only the first, and the per-page answers become one list."""
import fitz
import pytest

from app.ocr.pipeline import MAX_PDF_PAGES, load_pages
from app.routers import reports


def _pdf(n: int) -> bytes:
    doc = fitz.open()
    for i in range(n):
        page = doc.new_page(width=300, height=400)
        page.insert_text((40, 60), f"Page {i + 1}")
    data = doc.tobytes()
    doc.close()
    return data


def test_every_pdf_page_becomes_an_image():
    assert len(load_pages(_pdf(3), "application/pdf")) == 3
    assert len(load_pages(_pdf(MAX_PDF_PAGES + 3), "application/pdf")) == MAX_PDF_PAGES
    assert len(load_pages(_pdf(5), "application/pdf", max_pages=2)) == 2


def test_a_photo_is_one_page():
    import io

    from PIL import Image
    buf = io.BytesIO()
    Image.new("RGB", (50, 50), "white").save(buf, format="PNG")
    assert len(load_pages(buf.getvalue(), "image/png")) == 1


def test_pages_merge_in_order_without_repeats():
    merged = reports.merge_lab_pages([
        {"is_lab_report": True, "patient_age_years": 54, "patient_sex": "F",
         "tests": [{"name": "Haemoglobin", "result": "11.2", "unit": "g/dL"},
                   {"name": "WBC", "result": "7800", "unit": "/cumm"}]},
        {"is_lab_report": True, "patient_age_years": None,
         "tests": [{"name": "haemoglobin ", "result": "11.2", "unit": "g/dL"},  # summary table repeats it
                   {"name": "Creatinine", "result": "1.1", "unit": "mg/dL"}]},
        {"is_lab_report": False, "tests": []},  # the doctor's signature page
    ])
    assert [t["name"] for t in merged["tests"]] == ["Haemoglobin", "WBC", "Creatinine"]
    assert [t["page"] for t in merged["tests"]] == [1, 1, 2]
    assert merged["patient_age_years"] == 54 and merged["patient_sex"] == "F"
    assert merged["is_lab_report"] is True


@pytest.mark.asyncio
async def test_gemini_reads_all_pages(monkeypatch):
    from app.llm import gemini_vision as gv

    answers = [
        {"is_lab_report": True, "patient_sex": "M", "tests": [{"name": "Haemoglobin", "result": "13.5", "unit": "g/dL",
                                                             "reference_range": "13-17"}]},
        {"is_lab_report": True, "tests": [{"name": "Serum Creatinine", "result": "2.4", "unit": "mg/dL",
                                           "reference_range": "0.7-1.3"}]},
    ]
    calls = []

    async def fake_read(prompt, b64, schema, **kw):
        calls.append(b64)
        return answers[len(calls) - 1], "gemini-test", 1

    monkeypatch.setattr(gv, "available", lambda: True)
    monkeypatch.setattr(gv, "read_json", fake_read)
    monkeypatch.setattr(reports, "read_document", lambda cu, doc: _pdf(2))

    class Doc:
        mime = "application/pdf"

    results, model, transcript, is_report = await reports.gemini_lab_read(None, Doc())
    assert len(calls) == 2
    assert [r.test_name for r in results] == ["Haemoglobin", "Serum Creatinine"]
    assert results[1].flag == "H"
    assert model == "gemini-test" and is_report
    assert "Serum Creatinine" in transcript
