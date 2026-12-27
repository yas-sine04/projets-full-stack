import asyncio
import json
import random

import asyncpg
import pytest
from websockets.exceptions import ConnectionClosed, InvalidStatus

from app.realtime import GONE, SIGNED_OUT


async def receive(socket, count):
    async with asyncio.timeout(10):
        return [json.loads(await socket.recv()) for _ in range(count)]


async def close_code(socket):
    async with asyncio.timeout(10):
        with pytest.raises(ConnectionClosed) as closed:
            while True:
                await socket.recv()
    return closed.value.rcvd.code


def replay(board, events):
    """Applique les événements à un instantané comme doit le faire un client."""
    columns = {c["id"]: [k["id"] for k in board["cards"] if k["columnId"] == c["id"]] for c in board["columns"]}
    for event in events:
        data = event["data"]
        match event["type"]:
            case "card.created":
                columns[data["card"]["columnId"]].append(data["card"]["id"])
            case "card.moved" | "card.deleted":
                for ids in columns.values():
                    if data["cardId"] in ids:
                        ids.remove(data["cardId"])
                if event["type"] == "card.moved":
                    columns[data["columnId"]].insert(data["index"], data["cardId"])
    return columns


async def test_events_cross_instances(people):
    owner, other = await people(0), await people(1)
    board = await owner.board()
    await owner.invite(board, other)
    async with other.live(board["id"], since=1) as socket:
        created = await owner.card(board, "Bonjour")
        [event] = await receive(socket, 1)
    assert (event["seq"], event["type"], event["actorId"], event["data"]["card"]) == (
        2,
        "card.created",
        owner.id,
        created,
    )


async def test_reconnection_catches_up(people):
    owner = await people()
    board = await owner.board()
    for i in range(5):
        await owner.card(board, str(i))
    async with owner.live(board["id"], since=2) as socket:
        assert [e["seq"] for e in await receive(socket, 3)] == [3, 4, 5]


async def test_concurrent_writers_converge(people):
    """120 opérations simultanées sur deux instances : ordre strict, aucun trou, même état pour tous."""
    owner, other = await people(0), await people(1)
    board = await owner.board()
    await owner.invite(board, other)
    ids = [(await owner.card(board, str(i)))["id"] for i in range(8)]
    snapshot = await owner.call("GET", f"/boards/{board['id']}")
    rng = random.Random(7)
    base = f"/api/boards/{board['id']}/cards"

    async def act(person):
        for _ in range(30):
            column = rng.choice(board["columns"])["id"]
            if rng.random() < 0.8:
                body = {"columnId": column, "index": rng.randrange(9)}
                response = await person.http.post(f"{base}/{rng.choice(ids)}/move", json=body)
            else:
                response = await person.http.post(base, json={"columnId": column, "title": "Nouvelle"})
            assert response.is_success, response.text

    async with owner.live(board["id"], snapshot["seq"]) as a, other.live(board["id"], snapshot["seq"]) as b:
        await asyncio.gather(act(owner), act(owner), act(other), act(other))
        received_a, received_b = await receive(a, 120), await receive(b, 120)

    assert received_a == received_b
    assert [e["seq"] for e in received_a] == list(range(snapshot["seq"] + 1, snapshot["seq"] + 121))
    final = await other.call("GET", f"/boards/{board['id']}")
    assert final["seq"] == received_a[-1]["seq"]
    assert replay(snapshot, received_a) == replay(final, [])


async def test_snapshot_and_seq_are_consistent_under_load(people):
    owner = await people()
    board = await owner.board()
    writer = asyncio.create_task(asyncio.wait_for(_create_many(owner, board, 40), 20))
    while not writer.done():
        snapshot = await owner.call("GET", f"/boards/{board['id']}")
        assert len(snapshot["cards"]) == snapshot["seq"]
    await writer


async def _create_many(person, board, count):
    for i in range(count):
        await person.card(board, str(i))


async def test_access_is_checked_on_connection(people):
    owner, stranger = await people(), await people()
    board = await owner.board()
    async with stranger.live(board["id"], 0) as socket:
        assert await close_code(socket) == GONE
    with pytest.raises(InvalidStatus):
        await owner.live(board["id"], 0, origin="http://evil.test")
    owner.http.cookies.clear()
    async with owner.live(board["id"], 0) as socket:
        assert await close_code(socket) == SIGNED_OUT


async def test_removed_member_is_disconnected(people):
    owner, member = await people(0), await people(1)
    board = await owner.board()
    await owner.invite(board, member)
    async with member.live(board["id"], 1) as removed, owner.live(board["id"], 1) as stays:
        await owner.call("DELETE", f"/boards/{board['id']}/members/{member.id}")
        assert await close_code(removed) == GONE
        assert (await receive(stays, 1))[0]["type"] == "member.removed"
        await owner.card(board, "Confidentiel")
        assert (await receive(stays, 1))[0]["type"] == "card.created"


async def test_deleted_board_closes_connections(people):
    owner = await people(1)
    board = await owner.board()
    async with owner.live(board["id"], 0) as socket:
        await owner.call("DELETE", f"/boards/{board['id']}")
        assert await close_code(socket) == GONE


async def test_listener_recovers_from_a_database_disconnection(people, cluster):
    owner = await people()
    board = await owner.board()
    async with owner.live(board["id"], 0) as socket:
        db = await asyncpg.connect(cluster.database_url)
        try:
            killed = await db.fetchval(
                "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity "
                "WHERE datname = current_database() AND query LIKE 'LISTEN%'"
            )
        finally:
            await db.close()
        assert killed == 2
        await owner.card(board, "Pendant la coupure")
        assert (await receive(socket, 1))[0]["seq"] == 1
