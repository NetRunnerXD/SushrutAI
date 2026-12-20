"""Deleting a paper from the Health tab: a prescription goes with its reading, its medicines stay."""
import json

from tests.conftest import current_user_for


async def _paper(cu, kind: str) -> str:
    from app.config import get_settings
    from app.db import SessionLocal
    from app.models import Document

    async with SessionLocal() as db:
        d = Document(user_id=cu.id, kind=kind, object_key="", sha256="x" * 64, mime="image/png")
        d.object_key = f"{cu.id}/{d.id or kind}.bin"
        path = get_settings().storage_dir / d.object_key
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(cu.cipher.enc_bytes(b"img"))
        db.add(d)
        await db.commit()
        return d.id


async def test_deleting_a_prescription_keeps_its_medicines(client, guest):
    from app.db import SessionLocal
    from app.models import Prescription

    cu = await current_user_for(guest)
    doc = await _paper(cu, "prescription")
    async with SessionLocal() as db:
        rx = Prescription(user_id=cu.id, document_id=doc, pipeline_version="t",
                          parsed_enc=cu.cipher.enc(json.dumps({"medications": [{"name": "Dolo", "strength": "650 mg"}]})))
        db.add(rx)
        await db.commit()
        rx_id = rx.id
    assert (await client.post(f"/prescriptions/{rx_id}/confirm", headers=guest)).status_code == 200
    assert (await client.delete(f"/reports/{doc}", headers=guest)).status_code == 204
    assert (await client.get("/me/health/papers", headers=guest)).json() == []
    assert (await client.get(f"/prescriptions/{rx_id}", headers=guest)).status_code == 404
    assert [m["name"] for m in (await client.get("/me/medications", headers=guest)).json()] == ["Dolo 650 mg"]


async def test_scan_is_deleted_and_nobody_else_can_delete_it(client, guest):
    cu = await current_user_for(guest)
    doc = await _paper(cu, "xray")
    other = (await client.post("/auth/guest")).json()["access_token"]
    assert (await client.delete(f"/reports/{doc}", headers={"Authorization": f"Bearer {other}"})).status_code == 404
    assert (await client.delete(f"/reports/{doc}", headers=guest)).status_code == 204
    assert (await client.get("/me/health/papers", headers=guest)).json() == []


async def test_prescription_without_a_photo_can_be_deleted(client, guest):
    from app.db import SessionLocal
    from app.models import Prescription

    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        db.add(Prescription(user_id=cu.id, pipeline_version="t", parsed_enc=cu.cipher.enc(json.dumps({"medications": []}))))
        await db.commit()
    pid = (await client.get("/me/health/papers", headers=guest)).json()[0]["id"]
    assert pid.startswith("rx-")
    assert (await client.delete(f"/reports/{pid}", headers=guest)).status_code == 204
    assert (await client.delete(f"/reports/{pid}", headers=guest)).status_code == 404
