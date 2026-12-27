"""Tableaux, colonnes, cartes et membres.

Toute écriture suit le même chemin : verrouiller le tableau, vérifier le rôle, modifier,
consigner un événement numéroté, prévenir les instances. La réponse HTTP est l'événement
lui-même : son auteur et les autres clients appliquent donc exactement la même chose.
"""

from typing import Any, NoReturn

from fastapi import APIRouter, Request
from sqlalchemy import delete, func, select, text, update
from sqlalchemy.ext.asyncio import AsyncSession

from .auth import CurrentUser, Db
from .errors import AppError, not_found
from .models import Board, BoardColumn, Card, Event, Member, User
from .realtime import CHANNEL
from .schemas import (
    ActivityItem,
    BoardOut,
    BoardSummary,
    CardIn,
    CardMove,
    CardOut,
    CardPatch,
    ColumnMove,
    ColumnOut,
    EventOut,
    MemberIn,
    MemberOut,
    NameIn,
    Role,
    RoleIn,
    Schema,
)

RANK = {"viewer": 0, "editor": 1, "owner": 2}
MAX_COLUMNS = 30
MAX_CARDS = 1000
ACTIVITY_PAGE = 50

router = APIRouter(prefix="/api/boards", tags=["tableaux"])


async def require_role(db: AsyncSession, board_id: int, user_id: int, needed: Role) -> str:
    role = await db.scalar(select(Member.role).where(Member.board_id == board_id, Member.user_id == user_id))
    if role is None:
        # Même réponse que pour un tableau inexistant : on ne révèle pas son existence.
        raise not_found("Tableau")
    if RANK[role] < RANK[needed]:
        raise AppError(403, "FORBIDDEN", "Votre rôle ne permet pas cette action.")
    return role


async def lock(db: AsyncSession, board_id: int, user_id: int, needed: Role) -> Board:
    # Le rôle est lu après l'obtention du verrou : un retrait concomitant est toujours pris en compte.
    board = await db.scalar(select(Board).where(Board.id == board_id).with_for_update())
    await require_role(db, board_id, user_id, needed)
    if board is None:
        raise not_found("Tableau")
    return board


def dump(value: Schema) -> dict[str, Any]:
    return value.model_dump(mode="json", by_alias=True)


async def record(db: AsyncSession, board: Board, user_id: int, kind: str, data: dict[str, Any]) -> EventOut:
    board.seq += 1
    event = Event(board_id=board.id, seq=board.seq, actor_id=user_id, type=kind, data=data)
    db.add(event)
    await db.flush()
    await db.refresh(event, ["at"])
    out = EventOut.model_validate(event)
    # NOTIFY n'est émis qu'au COMMIT : un auditeur trouve toujours l'événement en base.
    await db.execute(text("SELECT pg_notify(:channel, :id)"), {"channel": CHANNEL, "id": str(board.id)})
    await db.commit()
    return out


async def _column(db: AsyncSession, board_id: int, column_id: int) -> BoardColumn:
    column = await db.scalar(select(BoardColumn).where(BoardColumn.id == column_id, BoardColumn.board_id == board_id))
    if column is None:
        raise not_found("Colonne")
    return column


async def _card(db: AsyncSession, board_id: int, card_id: int) -> Card:
    card = await db.scalar(select(Card).where(Card.id == card_id, Card.board_id == board_id))
    if card is None:
        raise not_found("Carte")
    return card


async def _count(db: AsyncSession, model: type[BoardColumn] | type[Card], *where: Any) -> int:
    return await db.scalar(select(func.count()).select_from(model).where(*where)) or 0


# --- Tableaux


@router.get("")
async def list_boards(user: CurrentUser, db: Db) -> list[BoardSummary]:
    cards = select(func.count()).where(Card.board_id == Board.id).correlate(Board).scalar_subquery()
    query = select(Board.id, Board.name, Member.role, cards.label("cards")).join(Member, Member.board_id == Board.id)
    rows = await db.execute(query.where(Member.user_id == user.id).order_by(func.lower(Board.name), Board.id))
    return [BoardSummary.model_validate(row) for row in rows]


@router.post("", status_code=201)
async def create_board(body: NameIn, user: CurrentUser, db: Db) -> BoardSummary:
    board = Board(name=body.name)
    db.add(board)
    await db.flush()
    db.add(Member(board_id=board.id, user_id=user.id, role="owner"))
    names = ("À faire", "En cours", "Terminé")
    db.add_all(BoardColumn(board_id=board.id, name=name, position=i) for i, name in enumerate(names))
    out = BoardSummary(id=board.id, name=board.name, role="owner", cards=0)
    await db.commit()
    return out


@router.get("/{board_id}")
async def read_board(board_id: int, user: CurrentUser, request: Request) -> BoardOut:
    # Plusieurs requêtes, un seul instantané : sans REPEATABLE READ, seq et cartes pourraient diverger.
    async with request.app.state.sessions() as db:
        await db.connection(execution_options={"isolation_level": "REPEATABLE READ"})
        await require_role(db, board_id, user.id, "viewer")
        board = (await db.scalars(select(Board).where(Board.id == board_id))).one()
        columns = await db.scalars(
            select(BoardColumn).where(BoardColumn.board_id == board_id).order_by(BoardColumn.position)
        )
        cards = await db.scalars(select(Card).where(Card.board_id == board_id).order_by(Card.column_id, Card.position))
        members = await db.execute(
            select(Member.user_id, User.name, User.email, Member.role)
            .join(User, User.id == Member.user_id)
            .where(Member.board_id == board_id)
            .order_by(func.lower(User.name), User.id)
        )
        return BoardOut(
            id=board.id,
            name=board.name,
            seq=board.seq,
            columns=[ColumnOut.model_validate(c) for c in columns],
            cards=[CardOut.model_validate(c) for c in cards],
            members=[MemberOut.model_validate(m) for m in members],
        )


@router.patch("/{board_id}")
async def rename_board(board_id: int, body: NameIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "owner")
    board.name = body.name
    return await record(db, board, user.id, "board.renamed", {"name": body.name})


@router.delete("/{board_id}", status_code=204)
async def delete_board(board_id: int, user: CurrentUser, db: Db) -> None:
    await lock(db, board_id, user.id, "owner")
    # Les cartes d'abord : elles référencent aussi colonnes et membres.
    await db.execute(delete(Card).where(Card.board_id == board_id))
    await db.execute(delete(Board).where(Board.id == board_id))
    await db.execute(text("SELECT pg_notify(:channel, :id)"), {"channel": CHANNEL, "id": str(board_id)})
    await db.commit()


@router.get("/{board_id}/activity")
async def activity(board_id: int, user: CurrentUser, db: Db, before: int | None = None) -> list[ActivityItem]:
    await require_role(db, board_id, user.id, "viewer")
    query = select(Event.seq, User.name.label("actor"), Event.type, Event.data, Event.at)
    query = query.join(User, User.id == Event.actor_id).where(Event.board_id == board_id)
    if before is not None:
        query = query.where(Event.seq < before)
    rows = await db.execute(query.order_by(Event.seq.desc()).limit(ACTIVITY_PAGE))
    return [ActivityItem.model_validate(row) for row in rows]


# --- Colonnes


@router.post("/{board_id}/columns", status_code=201)
async def create_column(board_id: int, body: NameIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    count = await _count(db, BoardColumn, BoardColumn.board_id == board_id)
    if count >= MAX_COLUMNS:
        raise AppError(409, "LIMIT", f"Un tableau contient au plus {MAX_COLUMNS} colonnes.")
    column = BoardColumn(board_id=board_id, name=body.name, position=count)
    db.add(column)
    await db.flush()
    return await record(db, board, user.id, "column.created", {"column": dump(ColumnOut.model_validate(column))})


@router.patch("/{board_id}/columns/{column_id}")
async def rename_column(board_id: int, column_id: int, body: NameIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    column = await _column(db, board_id, column_id)
    column.name = body.name
    return await record(db, board, user.id, "column.renamed", {"column": dump(ColumnOut.model_validate(column))})


@router.post("/{board_id}/columns/{column_id}/move")
async def move_column(board_id: int, column_id: int, body: ColumnMove, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    column = await _column(db, board_id, column_id)
    others = (BoardColumn.board_id == board_id, BoardColumn.id != column_id)
    index = min(body.index, await _count(db, BoardColumn, *others))
    await _shift(db, BoardColumn, column.position, -1, *others)
    await _shift(db, BoardColumn, index - 1, +1, *others)
    column.position = index
    data = {"columnId": column_id, "index": index, "name": column.name}
    return await record(db, board, user.id, "column.moved", data)


@router.delete("/{board_id}/columns/{column_id}")
async def delete_column(board_id: int, column_id: int, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    column = await _column(db, board_id, column_id)
    if await _count(db, Card, Card.column_id == column_id):
        raise AppError(409, "COLUMN_NOT_EMPTY", "Déplacez ou supprimez d'abord les cartes de cette colonne.")
    data, position = {"columnId": column_id, "name": column.name}, column.position
    await db.delete(column)
    await db.flush()
    await _shift(db, BoardColumn, position, -1, BoardColumn.board_id == board_id)
    return await record(db, board, user.id, "column.deleted", data)


async def _shift(db: AsyncSession, model: type[BoardColumn] | type[Card], after: int, by: int, *where: Any) -> None:
    """Décale les éléments dont la position est strictement supérieure à after."""
    statement = update(model).where(model.position > after, *where).values(position=model.position + by)
    await db.execute(statement.execution_options(synchronize_session=False))


# --- Cartes


@router.post("/{board_id}/cards", status_code=201)
async def create_card(board_id: int, body: CardIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    await _column(db, board_id, body.column_id)
    if await _count(db, Card, Card.board_id == board_id) >= MAX_CARDS:
        raise AppError(409, "LIMIT", f"Un tableau contient au plus {MAX_CARDS} cartes.")
    position = await _count(db, Card, Card.column_id == body.column_id)
    card = Card(board_id=board_id, column_id=body.column_id, title=body.title, position=position)
    db.add(card)
    await db.flush()
    await db.refresh(card)
    return await record(db, board, user.id, "card.created", {"card": dump(CardOut.model_validate(card))})


@router.patch("/{board_id}/cards/{card_id}")
async def update_card(board_id: int, card_id: int, body: CardPatch, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    card = await _card(db, board_id, card_id)
    if card.version != body.version:
        raise AppError(
            409,
            "VERSION_CONFLICT",
            "Cette carte a été modifiée entre-temps par quelqu'un d'autre.",
            dump(CardOut.model_validate(card)),
        )
    changes = body.model_dump(exclude_unset=True, exclude={"version"})
    for required in ("title", "description"):
        if required in changes and changes[required] is None:
            _reject(required)
    assignee = changes.get("assignee_id")
    if assignee is not None and await db.get(Member, (board_id, assignee)) is None:
        raise AppError(422, "NOT_A_MEMBER", "Cette personne ne fait pas partie du tableau.")
    for field, value in changes.items():
        setattr(card, field, value)
    card.version += 1
    await db.flush()
    return await record(db, board, user.id, "card.updated", {"card": dump(CardOut.model_validate(card))})


def _reject(field: str) -> NoReturn:
    raise AppError(400, "INVALID_INPUT", f"Le champ « {field} » ne peut pas être vide.")


@router.post("/{board_id}/cards/{card_id}/move")
async def move_card(board_id: int, card_id: int, body: CardMove, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    card = await _card(db, board_id, card_id)
    source = await _column(db, board_id, card.column_id)
    target = await _column(db, board_id, body.column_id)
    index = min(body.index, await _count(db, Card, Card.column_id == target.id, Card.id != card_id))
    await _shift(db, Card, card.position, -1, Card.column_id == source.id, Card.id != card_id)
    await _shift(db, Card, index - 1, +1, Card.column_id == target.id, Card.id != card_id)
    card.column_id, card.position = target.id, index
    data = {
        "cardId": card_id,
        "columnId": target.id,
        "index": index,
        "title": card.title,
        "from": source.name,
        "to": target.name,
    }
    return await record(db, board, user.id, "card.moved", data)


@router.delete("/{board_id}/cards/{card_id}")
async def delete_card(board_id: int, card_id: int, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "editor")
    card = await _card(db, board_id, card_id)
    data, column_id, position = {"cardId": card_id, "title": card.title}, card.column_id, card.position
    await db.delete(card)
    await db.flush()
    await _shift(db, Card, position, -1, Card.column_id == column_id)
    return await record(db, board, user.id, "card.deleted", data)


# --- Membres


@router.post("/{board_id}/members", status_code=201)
async def add_member(board_id: int, body: MemberIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "owner")
    invited = await db.scalar(select(User).where(func.lower(User.email) == body.email.lower()))
    if invited is None:
        raise AppError(404, "NO_ACCOUNT", "Aucun compte n'utilise cette adresse.")
    if await db.get(Member, (board_id, invited.id)):
        raise AppError(409, "ALREADY_MEMBER", "Cette personne fait déjà partie du tableau.")
    db.add(Member(board_id=board_id, user_id=invited.id, role=body.role))
    member = MemberOut(user_id=invited.id, name=invited.name, email=invited.email, role=body.role)
    return await record(db, board, user.id, "member.added", {"member": dump(member)})


async def _member(db: AsyncSession, board_id: int, user_id: int, *, loses_ownership: bool) -> tuple[Member, User]:
    member, account = await db.get(Member, (board_id, user_id)), await db.get(User, user_id)
    if member is None or account is None:
        raise not_found("Membre")
    if member.role == "owner" and loses_ownership:
        owners = select(func.count()).where(Member.board_id == board_id, Member.role == "owner")
        if await db.scalar(owners) == 1:
            raise AppError(409, "LAST_OWNER", "Un tableau doit garder au moins un propriétaire.")
    return member, account


@router.patch("/{board_id}/members/{user_id}")
async def change_role(board_id: int, user_id: int, body: RoleIn, user: CurrentUser, db: Db) -> EventOut:
    board = await lock(db, board_id, user.id, "owner")
    member, account = await _member(db, board_id, user_id, loses_ownership=body.role != "owner")
    member.role = body.role
    out = MemberOut(user_id=user_id, name=account.name, email=account.email, role=body.role)
    return await record(db, board, user.id, "member.updated", {"member": dump(out)})


@router.delete("/{board_id}/members/{user_id}")
async def remove_member(board_id: int, user_id: int, user: CurrentUser, db: Db) -> EventOut:
    # Chacun peut quitter un tableau ; retirer quelqu'un d'autre est réservé aux propriétaires.
    board = await lock(db, board_id, user.id, "viewer" if user_id == user.id else "owner")
    member, account = await _member(db, board_id, user_id, loses_ownership=True)
    await db.delete(member)  # la clé étrangère retire aussi la personne des cartes qui lui sont confiées
    await db.flush()
    return await record(db, board, user.id, "member.removed", {"userId": user_id, "name": account.name})
