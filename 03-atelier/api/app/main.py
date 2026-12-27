"""Assemblage de l'application."""

import asyncio
import contextlib
import logging
from collections.abc import AsyncIterator, Awaitable, Callable
from pathlib import Path

from fastapi import FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from sqlalchemy import text
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine
from starlette.exceptions import HTTPException

from . import auth, boards, realtime
from .config import Settings
from .errors import AppError

log = logging.getLogger("atelier")

CSP = (
    "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
    "frame-ancestors 'none'; base-uri 'none'; form-action 'self'"
)
MESSAGES = {"string_too_short": "Un champ est vide ou trop court.", "string_too_long": "Un champ est trop long."}
FIELD_MESSAGES = {
    "password": "Le mot de passe doit contenir entre 10 et 200 caractères.",
    "email": "Adresse e-mail invalide.",
}


def error(status: int, code: str, message: str, details: object = None) -> JSONResponse:
    return JSONResponse({"code": code, "message": message, "details": details}, status)


def create_app(settings: Settings | None = None) -> FastAPI:
    config = settings or Settings.from_env()
    engine = create_async_engine(config.sqlalchemy_url, pool_size=10, max_overflow=10, pool_pre_ping=True)
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    hub = realtime.Hub(config.database_url, sessions)

    @contextlib.asynccontextmanager
    async def lifespan(_: FastAPI) -> AsyncIterator[None]:
        listener = asyncio.create_task(hub.listen())
        yield
        listener.cancel()
        await asyncio.gather(listener, return_exceptions=True)
        await engine.dispose()

    app = FastAPI(
        title="Atelier",
        version="1.0.0",
        lifespan=lifespan,
        docs_url=None,
        redoc_url=None,
        openapi_url="/api/openapi.json",
    )
    app.state.settings, app.state.sessions, app.state.hub = config, sessions, hub
    app.state.limiter = auth.RateLimiter(config.auth_attempts_per_minute)

    @app.middleware("http")
    async def protect(request: Request, call_next: Callable[[Request], Awaitable[Response]]) -> Response:
        origin = request.headers.get("origin")
        if request.method not in ("GET", "HEAD", "OPTIONS") and origin and origin != config.app_origin:
            return error(403, "BAD_ORIGIN", "Origine de la requête refusée.")
        response = await call_next(request)
        response.headers["Content-Security-Policy"] = CSP
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "same-origin"
        return response

    @app.exception_handler(AppError)
    async def on_app_error(_: Request, exc: AppError) -> JSONResponse:
        return error(exc.status, exc.code, exc.message, exc.details)

    @app.exception_handler(RequestValidationError)
    async def on_invalid(_: Request, exc: RequestValidationError) -> JSONResponse:
        first = exc.errors()[0]
        fields = [".".join(str(p) for p in e["loc"][1:]) for e in exc.errors()]
        message = FIELD_MESSAGES.get(fields[0]) or MESSAGES.get(first["type"], "Requête invalide.")
        return error(400, "INVALID_INPUT", message, fields)

    @app.exception_handler(HTTPException)
    async def on_http_error(_: Request, exc: HTTPException) -> JSONResponse:
        if exc.status_code == 404:
            return error(404, "NOT_FOUND", "Ressource introuvable.")
        return error(exc.status_code, "BAD_REQUEST", "Requête invalide.")

    @app.exception_handler(Exception)
    async def on_crash(_: Request, _exc: Exception) -> JSONResponse:
        return error(500, "INTERNAL", "Une erreur inattendue est survenue.")

    @app.get("/api/health")
    async def health() -> dict[str, str]:
        async with sessions() as db:
            await db.execute(text("SELECT 1"))
        if not hub.listening.is_set():
            raise AppError(503, "NOT_READY", "Temps réel indisponible.")
        return {"status": "ok"}

    app.include_router(auth.router)
    app.include_router(boards.router)
    app.include_router(realtime.router)
    if config.web_dir:
        serve_web(app, config.web_dir.resolve())
    return app


def serve_web(app: FastAPI, root: Path) -> None:
    # La liste est figée au démarrage : aucun chemin fourni par un client n'atteint le disque.
    files = {str(p.relative_to(root)): p for p in root.rglob("*") if p.is_file()}

    @app.get("/{path:path}", include_in_schema=False)
    async def web(path: str) -> FileResponse:
        if path.startswith("api/"):
            raise HTTPException(404)
        if path not in files:
            return FileResponse(files["index.html"], headers={"Cache-Control": "no-cache"})
        immutable = path.startswith("assets/")
        headers = {"Cache-Control": "public, max-age=31536000, immutable"} if immutable else {}
        return FileResponse(files[path], headers=headers)
