"""Formats d'échange de l'API (JSON en camelCase)."""

from datetime import date, datetime
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from pydantic.alias_generators import to_camel

Role = Literal["owner", "editor", "viewer"]
Email = Annotated[str, StringConstraints(strip_whitespace=True, max_length=254, pattern=r"^[^@\s]+@[^@\s]+\.[^@\s]+$")]


def Name(limit: int) -> Any:
    return StringConstraints(strip_whitespace=True, min_length=1, max_length=limit)


class Schema(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, from_attributes=True, extra="forbid")


class Login(Schema):
    email: Email
    password: Annotated[str, Field(min_length=1, max_length=200)]


class Registration(Schema):
    email: Email
    name: Annotated[str, Name(80)]
    password: Annotated[str, Field(min_length=10, max_length=200)]


class UserOut(Schema):
    id: int
    email: str
    name: str


class NameIn(Schema):
    name: Annotated[str, Name(80)]


class ColumnMove(Schema):
    index: Annotated[int, Field(ge=0, le=10_000)]


class CardIn(Schema):
    column_id: int
    title: Annotated[str, Name(200)]


class CardPatch(Schema):
    version: int
    title: Annotated[str, Name(200)] | None = None
    description: Annotated[str, Field(max_length=5000)] | None = None
    assignee_id: int | None = None
    due_on: date | None = None


class CardMove(Schema):
    column_id: int
    index: Annotated[int, Field(ge=0, le=10_000)]


class MemberIn(Schema):
    email: Email
    role: Role


class RoleIn(Schema):
    role: Role


class CardOut(Schema):
    id: int
    column_id: int
    title: str
    description: str
    assignee_id: int | None
    due_on: date | None
    version: int


class ColumnOut(Schema):
    id: int
    name: str


class MemberOut(Schema):
    user_id: int
    name: str
    email: str
    role: Role


class BoardSummary(Schema):
    id: int
    name: str
    role: Role
    cards: int


class BoardOut(Schema):
    """Instantané cohérent : l'état exact du tableau juste après l'événement numéro seq."""

    id: int
    name: str
    seq: int
    columns: list[ColumnOut]
    cards: list[CardOut]
    members: list[MemberOut]


class EventOut(Schema):
    seq: int
    actor_id: int
    type: str
    data: dict[str, Any]
    at: datetime


class ActivityItem(Schema):
    seq: int
    actor: str
    type: str
    data: dict[str, Any]
    at: datetime
