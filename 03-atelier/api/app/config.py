"""Configuration lue dans l'environnement."""

import os
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    # Adresse au format postgresql://…, sans pilote.
    database_url: str
    # Origine publique, utilisée pour refuser les requêtes et WebSockets d'autres sites.
    app_origin: str = "http://localhost:8000"
    web_dir: Path | None = None
    auth_attempts_per_minute: int = 10

    @property
    def sqlalchemy_url(self) -> str:
        return "postgresql+asyncpg://" + self.database_url.split("://", 1)[1]

    @property
    def secure_cookies(self) -> bool:
        return self.app_origin.startswith("https:")

    @classmethod
    def from_env(cls) -> "Settings":
        url = os.environ.get("DATABASE_URL", "")
        if urlsplit(url).scheme not in ("postgresql", "postgres"):
            raise SystemExit("DATABASE_URL doit être une adresse postgresql://…")
        web_dir = os.environ.get("WEB_DIR")
        return cls(
            database_url=url,
            app_origin=os.environ.get("APP_ORIGIN", cls.app_origin).rstrip("/"),
            web_dir=Path(web_dir) if web_dir else None,
            auth_attempts_per_minute=int(os.environ.get("AUTH_ATTEMPTS_PER_MINUTE", cls.auth_attempts_per_minute)),
        )
