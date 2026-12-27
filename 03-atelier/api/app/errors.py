from typing import Any


class AppError(Exception):
    """Erreur métier, dont le message est destiné à l'utilisateur."""

    def __init__(self, status: int, code: str, message: str, details: Any = None) -> None:
        super().__init__(message)
        self.status, self.code, self.message, self.details = status, code, message, details


def not_found(what: str) -> AppError:
    return AppError(404, "NOT_FOUND", f"{what} introuvable.")
