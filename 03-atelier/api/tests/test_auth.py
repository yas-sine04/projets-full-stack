import httpx
import pytest

from app.auth import COOKIE, RateLimiter
from app.errors import AppError

from .conftest import ORIGIN, PASSWORD


async def test_register_login_logout(people, cluster):
    person = await people()
    assert (await person.call("GET", "/auth/me"))["email"] == person.email
    async with httpx.AsyncClient(base_url=cluster.urls[1]) as other:
        response = await other.post("/api/auth/login", json={"email": person.email.upper(), "password": PASSWORD})
        cookie = response.headers["set-cookie"]
        assert "HttpOnly" in cookie and "SameSite=lax" in cookie
        token = other.cookies[COOKIE]
        assert (await other.post("/api/auth/logout")).status_code == 204
        # Le jeton est révoqué côté serveur, pas seulement effacé du navigateur.
        assert (await other.get("/api/auth/me", headers={"cookie": f"{COOKIE}={token}"})).status_code == 401


async def test_login_does_not_reveal_accounts(people):
    person = await people()
    wrong = await person.call("POST", "/auth/login", {"email": person.email, "password": "faux"}, 401)
    unknown = await person.call("POST", "/auth/login", {"email": "inconnu@demo.test", "password": "faux"}, 401)
    assert wrong == unknown


async def test_invalid_registrations(people):
    person = await people()
    valid = {"email": "x@demo.test", "name": "X", "password": PASSWORD}
    assert (await person.call("POST", "/auth/register", valid | {"password": "court"}, 400))["message"].startswith(
        "Le mot"
    )
    assert (await person.call("POST", "/auth/register", valid | {"email": "x"}, 400))["details"] == ["email"]
    taken = valid | {"email": person.email.upper()}
    assert (await person.call("POST", "/auth/register", taken, 409))["code"] == "EMAIL_TAKEN"


async def test_cross_site_writes_are_refused(people):
    person = await people()
    response = await person.http.post("/api/boards", json={"name": "x"}, headers={"origin": "http://evil.test"})
    assert (response.status_code, response.json()["code"]) == (403, "BAD_ORIGIN")
    assert (await person.http.post("/api/boards", json={"name": "x"}, headers={"origin": ORIGIN})).is_success


def test_rate_limiter():
    limiter = RateLimiter(3)
    for _ in range(3):
        limiter.check("a")
    limiter.check("b")
    with pytest.raises(AppError) as refused:
        limiter.check("a")
    assert refused.value.status == 429
