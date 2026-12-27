import asyncio

from alembic import context
from sqlalchemy import Connection, text
from sqlalchemy.ext.asyncio import create_async_engine
from sqlalchemy.pool import NullPool

from app.config import Settings
from app.models import Base


def run(connection: Connection) -> None:
    context.configure(connection=connection, target_metadata=Base.metadata)
    with context.begin_transaction():
        # Deux instances qui démarrent ensemble migrent l'une après l'autre.
        connection.execute(text("SELECT pg_advisory_xact_lock(727003)"))
        context.run_migrations()


async def main() -> None:
    engine = create_async_engine(Settings.from_env().sqlalchemy_url, poolclass=NullPool)
    async with engine.connect() as connection:
        await connection.run_sync(run)
        await connection.commit()
    await engine.dispose()


asyncio.run(main())
