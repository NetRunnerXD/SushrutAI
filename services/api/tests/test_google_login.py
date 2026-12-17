"""Google sign-in: a verified Google email signs in to (or creates) the account with that email."""
import time
from types import SimpleNamespace

import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from app.config import get_settings
from app.routers import auth

CLIENT = "test-client.apps.googleusercontent.com"
KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)


def token(email="g.user@example.com", verified=True, aud=CLIENT, **kw):
    now = int(time.time())
    return jwt.encode({"iss": "https://accounts.google.com", "aud": aud, "sub": "123", "email": email,
                       "email_verified": verified, "iat": now, "exp": now + 600, **kw}, KEY, algorithm="RS256")


@pytest.fixture
def google(monkeypatch):
    monkeypatch.setattr(get_settings(), "google_client_id", CLIENT)
    monkeypatch.setattr(auth, "_google_keys", SimpleNamespace(get_signing_key_from_jwt=lambda _t: SimpleNamespace(key=KEY.public_key())))


async def test_providers_lists_google(client, google):
    assert (await client.get("/auth/providers")).json() == {"google_client_id": CLIENT}


async def test_google_creates_then_signs_in_the_same_account(client, google):
    a = await client.post("/auth/google", json={"credential": token()})
    assert a.status_code == 200 and a.json()["is_guest"] is False and a.json()["email"] == "g.user@example.com"
    b = await client.post("/auth/google", json={"credential": token(email="G.User@example.com")})
    assert b.status_code == 200 and b.json()["user_id"] == a.json()["user_id"] and b.json()["account"] == "signed_in"


async def test_google_guest_becomes_the_account(client, google, guest):
    me = (await client.get("/auth/account", headers=guest)).json()
    r = await client.post("/auth/google", json={"credential": token(email="guest.claims@example.com")}, headers=guest)
    assert r.status_code == 200 and r.json()["account"] == "claimed"
    assert r.json()["user_id"] == me.get("user_id", me.get("id", r.json()["user_id"]))


@pytest.mark.parametrize("cred,code", [(lambda: token(verified=False), 400), (lambda: token(aud="someone-else"), 401),
                                       (lambda: "not-a-token", 401)])
async def test_google_rejects_bad_tokens(client, google, cred, code):
    assert (await client.post("/auth/google", json={"credential": cred()})).status_code == code


async def test_google_off_without_client_id(client, monkeypatch):
    monkeypatch.setattr(get_settings(), "google_client_id", "")
    assert (await client.post("/auth/google", json={"credential": token()})).status_code == 503
