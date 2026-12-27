"""Schéma relationnel. Les règles qui peuvent l'être sont garanties par des contraintes."""

from datetime import date, datetime
from typing import Any

from sqlalchemy import (
    BigInteger,
    CheckConstraint,
    DateTime,
    ForeignKey,
    ForeignKeyConstraint,
    Identity,
    Index,
    LargeBinary,
    Text,
    UniqueConstraint,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    type_annotation_map = {int: BigInteger, str: Text, datetime: DateTime(timezone=True)}  # noqa: RUF012


class User(Base):
    __tablename__ = "users"
    __table_args__ = (Index("users_email_unique", text("lower(email)"), unique=True),)

    id: Mapped[int] = mapped_column(Identity(always=True), primary_key=True)
    email: Mapped[str]
    name: Mapped[str]
    password_hash: Mapped[str]


class Session(Base):
    __tablename__ = "sessions"

    token_hash: Mapped[bytes] = mapped_column(LargeBinary, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    expires_at: Mapped[datetime] = mapped_column(index=True)


class Board(Base):
    __tablename__ = "boards"

    id: Mapped[int] = mapped_column(Identity(always=True), primary_key=True)
    name: Mapped[str]
    # Numéro du dernier événement. Toute écriture verrouille cette ligne : les événements d'un
    # tableau sont donc numérotés sans trou, dans l'ordre exact de leur validation.
    seq: Mapped[int] = mapped_column(server_default="0")


class Member(Base):
    __tablename__ = "members"
    __table_args__ = (CheckConstraint("role IN ('owner', 'editor', 'viewer')", name="members_role"),)

    board_id: Mapped[int] = mapped_column(ForeignKey("boards.id", ondelete="CASCADE"), primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), primary_key=True, index=True)
    role: Mapped[str]


class BoardColumn(Base):
    __tablename__ = "board_columns"
    __table_args__ = (
        UniqueConstraint("board_id", "id", name="columns_board_id"),
        # Vérifiée au COMMIT : les décalages intermédiaires d'un déplacement sont permis.
        UniqueConstraint("board_id", "position", name="columns_position", deferrable=True, initially="DEFERRED"),
    )

    id: Mapped[int] = mapped_column(Identity(always=True), primary_key=True)
    board_id: Mapped[int] = mapped_column(ForeignKey("boards.id", ondelete="CASCADE"))
    name: Mapped[str]
    position: Mapped[int]


class Card(Base):
    __tablename__ = "cards"
    __table_args__ = (
        # Une carte reste dans une colonne de son tableau, et n'est confiée qu'à un membre de ce tableau.
        ForeignKeyConstraint(
            ["board_id", "column_id"], ["board_columns.board_id", "board_columns.id"], name="cards_column"
        ),
        ForeignKeyConstraint(
            ["board_id", "assignee_id"],
            ["members.board_id", "members.user_id"],
            name="cards_assignee",
            ondelete="SET NULL (assignee_id)",
        ),
        UniqueConstraint("column_id", "position", name="cards_position", deferrable=True, initially="DEFERRED"),
        Index("cards_board", "board_id"),
    )

    id: Mapped[int] = mapped_column(Identity(always=True), primary_key=True)
    board_id: Mapped[int] = mapped_column(ForeignKey("boards.id", ondelete="CASCADE"))
    column_id: Mapped[int]
    position: Mapped[int]
    title: Mapped[str]
    description: Mapped[str] = mapped_column(server_default="")
    assignee_id: Mapped[int | None]
    due_on: Mapped[date | None]
    # Incrémentée à chaque modification du contenu, pour détecter les éditions concurrentes.
    version: Mapped[int] = mapped_column(server_default="1")


class Event(Base):
    __tablename__ = "events"

    board_id: Mapped[int] = mapped_column(ForeignKey("boards.id", ondelete="CASCADE"), primary_key=True)
    seq: Mapped[int] = mapped_column(primary_key=True)
    actor_id: Mapped[int] = mapped_column(ForeignKey("users.id"))
    type: Mapped[str]
    data: Mapped[dict[str, Any]] = mapped_column(JSONB)
    at: Mapped[datetime] = mapped_column(server_default=func.now())
