import asyncio

import asyncpg
import pytest


async def titles(person, board, column=0):
    fresh = await person.call("GET", f"/boards/{board['id']}")
    return [c["title"] for c in fresh["cards"] if c["columnId"] == board["columns"][column]["id"]]


async def test_new_board_is_ready_to_use(people):
    owner = await people()
    board = await owner.board()
    assert [c["name"] for c in board["columns"]] == ["À faire", "En cours", "Terminé"]
    assert [(m["userId"], m["role"]) for m in board["members"]] == [(owner.id, "owner")]
    assert board["seq"] == 0
    assert (await owner.call("GET", "/boards"))[0] == {"id": board["id"], "name": "Projet", "role": "owner", "cards": 0}


@pytest.mark.parametrize(
    ("card", "column", "index", "expected"),
    [
        ("A", 0, 2, ["B", "C", "A", "D"]),
        ("D", 0, 0, ["D", "A", "B", "C"]),
        ("B", 0, 1, ["A", "B", "C", "D"]),
        ("A", 0, 99, ["B", "C", "D", "A"]),
    ],
)
async def test_reorder_within_a_column(people, card, column, index, expected):
    owner = await people()
    board = await owner.board()
    cards = {t: await owner.card(board, t) for t in "ABCD"}
    body = {"columnId": board["columns"][column]["id"], "index": index}
    event = await owner.call("POST", f"/boards/{board['id']}/cards/{cards[card]['id']}/move", body)
    assert await titles(owner, board) == expected
    assert event["data"]["index"] == expected.index(card)


async def test_move_and_delete_keep_positions_dense(people):
    owner = await people()
    board = await owner.board()
    a, b, _c = [await owner.card(board, t) for t in "ABC"]
    x = await owner.card(board, "X", 1)
    path = f"/boards/{board['id']}/cards"
    await owner.call("POST", f"{path}/{b['id']}/move", {"columnId": board["columns"][1]["id"], "index": 0})
    assert (await titles(owner, board), await titles(owner, board, 1)) == (["A", "C"], ["B", "X"])
    await owner.call("DELETE", f"{path}/{a['id']}")
    await owner.card(board, "D")
    await owner.call("DELETE", f"{path}/{x['id']}")
    assert (await titles(owner, board), await titles(owner, board, 1)) == (["C", "D"], ["B"])


async def test_concurrent_edits_are_not_lost(people):
    owner, other = await people(0), await people(1)
    board = await owner.board()
    await owner.invite(board, other)
    card = await owner.card(board)
    path = f"/boards/{board['id']}/cards/{card['id']}"
    results = await asyncio.gather(
        owner.http.patch(f"/api{path}", json={"version": 1, "title": "Version A"}),
        other.http.patch(f"/api{path}", json={"version": 1, "title": "Version B"}),
    )
    assert sorted(r.status_code for r in results) == [200, 409]
    winner = next(r for r in results if r.status_code == 200).json()["data"]["card"]
    conflict = next(r for r in results if r.status_code == 409).json()
    assert conflict["code"] == "VERSION_CONFLICT"
    assert conflict["details"] == winner


async def test_card_fields(people):
    owner, stranger = await people(), await people()
    board = await owner.board()
    card = await owner.card(board)
    path = f"/boards/{board['id']}/cards/{card['id']}"
    body = {"version": 1, "description": "Détails", "assigneeId": owner.id, "dueOn": "2027-02-28"}
    updated = (await owner.call("PATCH", path, body))["data"]["card"]
    assert updated == card | {"version": 2, "description": "Détails", "assigneeId": owner.id, "dueOn": "2027-02-28"}
    # Un champ absent est conservé, un champ nul est effacé.
    cleared = (await owner.call("PATCH", path, {"version": 2, "dueOn": None}))["data"]["card"]
    assert (cleared["dueOn"], cleared["assigneeId"]) == (None, owner.id)
    for invalid in ({"title": None}, {"title": "  "}, {"dueOn": "2027-02-30"}, {"inconnu": 1}):
        await owner.call("PATCH", path, {"version": 3} | invalid, 400)
    refused = await owner.call("PATCH", path, {"version": 3, "assigneeId": stranger.id}, 422)
    assert refused["code"] == "NOT_A_MEMBER"


async def test_columns(people):
    owner = await people()
    board = await owner.board()
    path = f"/boards/{board['id']}/columns"
    first, _, last = [c["id"] for c in board["columns"]]
    created = (await owner.call("POST", path, {"name": "Bloqué"}))["data"]["column"]
    await owner.call("PATCH", f"{path}/{first}", {"name": "Idées"})
    await owner.call("POST", f"{path}/{created['id']}/move", {"index": 0})
    await owner.card(board)
    assert (await owner.call("DELETE", f"{path}/{first}", expect=409))["code"] == "COLUMN_NOT_EMPTY"
    await owner.call("DELETE", f"{path}/{last}")
    fresh = await owner.call("GET", f"/boards/{board['id']}")
    assert [c["name"] for c in fresh["columns"]] == ["Bloqué", "Idées", "En cours"]


async def test_roles(people):
    owner, editor, viewer, stranger = [await people() for _ in range(4)]
    board = await owner.board()
    card = await owner.card(board)
    await owner.invite(board, editor, "editor")
    await owner.invite(board, viewer, "viewer")
    base = f"/boards/{board['id']}"
    column = board["columns"][0]["id"]
    # (méthode, chemin, corps, rôle minimal)
    writes = [
        ("POST", "/columns", {"name": "x"}, "editor"),
        ("PATCH", f"/columns/{column}", {"name": "x"}, "editor"),
        ("POST", f"/columns/{column}/move", {"index": 0}, "editor"),
        ("DELETE", f"/columns/{column}", None, "editor"),
        ("POST", "/cards", {"columnId": column, "title": "x"}, "editor"),
        ("PATCH", f"/cards/{card['id']}", {"version": 1}, "editor"),
        ("POST", f"/cards/{card['id']}/move", {"columnId": column, "index": 0}, "editor"),
        ("DELETE", f"/cards/{card['id']}", None, "editor"),
        ("PATCH", "", {"name": "x"}, "owner"),
        ("DELETE", "", None, "owner"),
        ("POST", "/members", {"email": stranger.email, "role": "viewer"}, "owner"),
        ("PATCH", f"/members/{viewer.id}", {"role": "owner"}, "owner"),
        ("DELETE", f"/members/{viewer.id}", None, "owner"),
    ]
    for method, path, body, needed in writes:
        await stranger.call(method, base + path, body, 404)
        if path != f"/members/{viewer.id}" or method != "DELETE":
            await viewer.call(method, base + path, body, 403)
        if needed == "owner":
            await editor.call(method, base + path, body, 403)
    await stranger.call("GET", base, expect=404)
    await stranger.call("GET", f"{base}/activity", expect=404)
    assert (await viewer.call("GET", base))["seq"] == 3
    await editor.call("PATCH", f"{base}/cards/{card['id']}", {"version": 1, "title": "ok"})


async def test_objects_of_another_board_are_unreachable(people):
    owner = await people()
    mine, other = await owner.board(), await owner.board()
    foreign = await owner.card(other)
    path = f"/boards/{mine['id']}/cards"
    await owner.call("PATCH", f"{path}/{foreign['id']}", {"version": 1, "title": "x"}, 404)
    await owner.call("POST", path, {"columnId": other["columns"][0]["id"], "title": "x"}, 404)
    card = await owner.card(mine)
    await owner.call("POST", f"{path}/{card['id']}/move", {"columnId": other["columns"][0]["id"], "index": 0}, 404)


async def test_members(people):
    owner, member = await people(), await people()
    board = await owner.board()
    path = f"/boards/{board['id']}/members"
    assert (await owner.call("POST", path, {"email": "absent@demo.test", "role": "editor"}, 404))[
        "code"
    ] == "NO_ACCOUNT"
    await owner.invite(board, member)
    again = await owner.call("POST", path, {"email": member.email, "role": "viewer"}, 409)
    assert again["code"] == "ALREADY_MEMBER"
    for method, body in (("PATCH", {"role": "editor"}), ("DELETE", None)):
        assert (await owner.call(method, f"{path}/{owner.id}", body, 409))["code"] == "LAST_OWNER"

    card = await owner.card(board)
    await owner.call("PATCH", f"/boards/{board['id']}/cards/{card['id']}", {"version": 1, "assigneeId": member.id})
    await member.call("DELETE", f"{path}/{member.id}")  # quitte le tableau de lui-même
    assert (await owner.call("GET", f"/boards/{board['id']}"))["cards"][0]["assigneeId"] is None
    await member.call("GET", f"/boards/{board['id']}", expect=404)


async def test_two_owners_cannot_both_leave(people):
    a, b = await people(0), await people(1)
    board = await a.board()
    await a.invite(board, b, "owner")
    path = f"/api/boards/{board['id']}/members"
    results = await asyncio.gather(a.http.delete(f"{path}/{a.id}"), b.http.delete(f"{path}/{b.id}"))
    assert sorted(r.status_code for r in results) == [200, 409]


async def test_activity_is_paginated(people):
    owner = await people()
    board = await owner.board()
    for i in range(52):
        await owner.card(board, f"Carte {i}")
    path = f"/boards/{board['id']}/activity"
    page = await owner.call("GET", path)
    assert [e["seq"] for e in page] == list(range(52, 2, -1))
    assert (page[0]["actor"], page[0]["data"]["card"]["title"]) == (owner.name, "Carte 51")
    assert [e["seq"] for e in await owner.call("GET", f"{path}?before=3")] == [2, 1]


async def test_delete_board(people):
    owner = await people()
    board = await owner.board()
    card = await owner.card(board)
    body = {"version": 1, "assigneeId": owner.id}
    await owner.call("PATCH", f"/boards/{board['id']}/cards/{card['id']}", body)
    await owner.call("DELETE", f"/boards/{board['id']}")
    await owner.call("GET", f"/boards/{board['id']}", expect=404)
    assert await owner.call("GET", "/boards") == []


async def test_database_refuses_inconsistent_data(people, cluster):
    owner, stranger = await people(), await people()
    board = await owner.board()
    a, b = await owner.card(board, "A"), await owner.card(board, "B")
    db = await asyncpg.connect(cluster.database_url)
    try:
        with pytest.raises(asyncpg.UniqueViolationError):
            await db.execute("UPDATE cards SET position = 0 WHERE id = $1", b["id"])
        with pytest.raises(asyncpg.ForeignKeyViolationError):
            await db.execute("UPDATE cards SET assignee_id = $1 WHERE id = $2", stranger.id, a["id"])
    finally:
        await db.close()
