"""Deux instances réelles de l'API, sur une même base jetable : la configuration à éprouver."""

import asyncio
import itertools
import os
import secrets
import socket
import sys
from collections.abc import AsyncIterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit, urlunsplit

import asyncpg
import httpx
import pytest
import uvicorn
from websockets.asyncio.client import ClientConnection, connect

from app.auth import COOKIE
from app.config import Settings
from app.main import create_app

ADMIN_URL = os.environ.get("TEST_DATABASE_URL", "postgresql://postgres:postgres@localhost:5432/postgres")
ORIGIN = "http://app.test"
PASSWORD = "motdepasse-solide"
API = Path(__file__).parents[1]


@dataclass
class Cluster:
    urls: list[str]
    database_url: str


@pytest.fixture(scope="session")
async def cluster() -> AsyncIterator[Cluster]:
    name = f"atelier_test_{secrets.token_hex(6)}"
    database_url = urlunsplit(urlsplit(ADMIN_URL)._replace(path=f"/{name}"))
    admin = await asyncpg.connect(ADMIN_URL)
    await admin.execute(f"CREATE DATABASE {name}")
    env = {**os.environ, "DATABASE_URL": database_url}
    migration = await asyncio.create_subprocess_exec(
        sys.executable, "-m", "alembic", "upgrade", "head", cwd=API, env=env
    )
    assert await migration.wait() == 0

    settings = Settings(database_url=database_url, app_origin=ORIGIN, auth_attempts_per_minute=10_000)
    servers, tasks, urls = [], [], []
    for _ in range(2):
        sock = socket.create_server(("127.0.0.1", 0))
        server = uvicorn.Server(uvicorn.Config(create_app(settings), log_level="warning"))
        tasks.append(asyncio.create_task(server.serve(sockets=[sock])))
        servers.append(server)
        urls.append(f"http://127.0.0.1:{sock.getsockname()[1]}")
    async with httpx.AsyncClient() as http, asyncio.timeout(20):
        for url in urls:
            while (await http.get(f"{url}/api/health")).status_code != 200:  # noqa: ASYNC110
                await asyncio.sleep(0.02)

    yield Cluster(urls, database_url)

    for server in servers:
        server.should_exit = True
    await asyncio.gather(*tasks)
    await admin.execute(f"DROP DATABASE {name}")
    await admin.close()


class Person:
    """Un navigateur connecté : un compte, une session, une instance du serveur."""

    def __init__(self, http: httpx.AsyncClient, user: dict[str, Any]) -> None:
        self.http, self.id, self.email, self.name = http, user["id"], user["email"], user["name"]

    async def call(self, method: str, path: str, body: Any = None, expect: int | None = None) -> Any:
        response = await self.http.request(method, f"/api{path}", json=body)
        if expect is None:
            assert response.is_success, response.text
        else:
            assert response.status_code == expect, response.text
        return response.json() if response.content else None

    async def board(self, name: str = "Projet") -> dict[str, Any]:
        created = await self.call("POST", "/boards", {"name": name})
        return await self.call("GET", f"/boards/{created['id']}")

    async def card(self, board: dict[str, Any], title: str = "Carte", column: int = 0) -> dict[str, Any]:
        body = {"columnId": board["columns"][column]["id"], "title": title}
        return (await self.call("POST", f"/boards/{board['id']}/cards", body))["data"]["card"]

    async def invite(self, board: dict[str, Any], person: "Person", role: str = "editor") -> None:
        await self.call("POST", f"/boards/{board['id']}/members", {"email": person.email, "role": role})

    def live(self, board_id: int, since: int, origin: str = ORIGIN) -> connect:
        url = str(self.http.base_url).replace("http", "ws", 1).rstrip("/")
        cookie = {"Cookie": f"{COOKIE}={self.http.cookies.get(COOKIE)}"}
        return connect(f"{url}/api/boards/{board_id}/live?since={since}", origin=origin, additional_headers=cookie)


@pytest.fixture
async def people(cluster: Cluster) -> AsyncIterator[Any]:
    clients: list[httpx.AsyncClient] = []

    async def register(instance: int = 0) -> Person:
        http = httpx.AsyncClient(base_url=cluster.urls[instance], headers={"origin": ORIGIN}, timeout=20)
        clients.append(http)
        body = {"email": f"{secrets.token_hex(5)}@demo.test", "name": f"Personne {next(counter)}", "password": PASSWORD}
        return Person(http, (await http.post("/api/auth/register", json=body)).raise_for_status().json())

    yield register
    for client in clients:
        await client.aclose()


counter = itertools.count(1)
__all__ = ["ClientConnection", "Cluster", "Person"]
