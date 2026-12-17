async def test_bootstrap_bundles_startup_reads(client, guest):
    r = await client.get("/me/bootstrap", headers=guest)
    assert r.status_code == 200
    b = r.json()
    assert set(b) == {"consents", "settings", "profile", "voice_engines"}
    assert b["settings"] == (await client.get("/me/settings", headers=guest)).json()
    assert b["consents"] == (await client.get("/consents", headers=guest)).json()
    assert b["profile"] == (await client.get("/me/profile", headers=guest)).json()
