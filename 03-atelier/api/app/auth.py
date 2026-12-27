"""Comptes, sessions et limitation des tentatives."""

import asyncio
import hashlib
import secrets
import time
from collections import Counter
from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from typing import Annotated

from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError
from fastapi import APIRouter, Depends, Request, Response
from sqlalchemy import delete, func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from .errors import AppError
from .models import Session, User
from .schemas import Login, Registration, UserOut

COOKIE = "atelier_session"
SESSION_LIFE = timedelta(days=7)

hasher = PasswordHasher()
# Vérifiée quand le compte n'existe pas, pour que la durée de réponse ne le révèle pas.
DECOY_HASH = hasher.hash(secrets.token_hex())


class RateLimiter:
    """Compteur par adresse et par minute, propre à chaque instance."""

    def __init__(self, limit: int) -> None:
        self.limit, self.window, self.counts = limit, 0, Counter[str]()

    def check(self, key: str) -> None:
        window = int(time.monotonic() // 60)
        if window != self.window:
            self.window, self.counts = window, Counter()
        self.counts[key] += 1
        if self.counts[key] > self.limit:
            raise AppError(429, "RATE_LIMITED", "Trop de tentatives. Réessayez dans une minute.")


async def get_db(request: Request) -> AsyncIterator[AsyncSession]:
    async with request.app.state.sessions() as db:
        yield db


Db = Annotated[AsyncSession, Depends(get_db)]


def _digest(token: str) -> bytes:
    return hashlib.sha256(token.encode()).digest()


def _verify(stored: str, password: str) -> bool:
    try:
        return hasher.verify(stored, password)
    except (VerificationError, InvalidHashError):
        return False


async def user_from_token(db: AsyncSession, token: str | None) -> User | None:
    if not token:
        return None
    query = select(User).join(Session, Session.user_id == User.id)
    return await db.scalar(query.where(Session.token_hash == _digest(token), Session.expires_at > func.now()))


async def current_user(request: Request, db: Db) -> User:
    user = await user_from_token(db, request.cookies.get(COOKIE))
    if user is None:
        raise AppError(401, "UNAUTHENTICATED", "Connectez-vous pour continuer.")
    return user


CurrentUser = Annotated[User, Depends(current_user)]


def limit_attempts(request: Request) -> None:
    request.app.state.limiter.check(request.client.host if request.client else "")


router = APIRouter(prefix="/api/auth", tags=["comptes"])


async def _open_session(request: Request, response: Response, db: AsyncSession, user: User) -> UserOut:
    token = secrets.token_urlsafe(32)
    out = UserOut.model_validate(user)
    await db.execute(delete(Session).where(Session.expires_at < func.now()))
    db.add(Session(token_hash=_digest(token), user_id=user.id, expires_at=datetime.now(UTC) + SESSION_LIFE))
    await db.commit()
    response.set_cookie(
        COOKIE,
        token,
        max_age=int(SESSION_LIFE.total_seconds()),
        httponly=True,
        samesite="lax",
        secure=request.app.state.settings.secure_cookies,
    )
    return out


@router.post("/register", status_code=201, dependencies=[Depends(limit_attempts)])
async def register(body: Registration, request: Request, response: Response, db: Db) -> UserOut:
    # Argon2 est volontairement lent : hors de la boucle d'événements pour ne pas figer les autres requêtes.
    password_hash = await asyncio.to_thread(hasher.hash, body.password)
    user = User(email=body.email, name=body.name, password_hash=password_hash)
    db.add(user)
    try:
        await db.flush()
    except IntegrityError as error:
        raise AppError(409, "EMAIL_TAKEN", "Un compte existe déjà avec cette adresse.") from error
    return await _open_session(request, response, db, user)


@router.post("/login", dependencies=[Depends(limit_attempts)])
async def login(body: Login, request: Request, response: Response, db: Db) -> UserOut:
    user = await db.scalar(select(User).where(func.lower(User.email) == body.email.lower()))
    valid = await asyncio.to_thread(_verify, user.password_hash if user else DECOY_HASH, body.password)
    if user is None or not valid:
        raise AppError(401, "BAD_CREDENTIALS", "Adresse ou mot de passe incorrect.")
    return await _open_session(request, response, db, user)


@router.post("/logout", status_code=204)
async def logout(request: Request, response: Response, db: Db) -> None:
    if token := request.cookies.get(COOKIE):
        await db.execute(delete(Session).where(Session.token_hash == _digest(token)))
        await db.commit()
    response.delete_cookie(COOKIE)


@router.get("/me")
async def me(user: CurrentUser) -> UserOut:
    return UserOut.model_validate(user)
