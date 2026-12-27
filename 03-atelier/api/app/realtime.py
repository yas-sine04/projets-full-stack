"""Diffusion des événements aux navigateurs, quelle que soit l'instance qui les a produits.

PostgreSQL fait office de bus : chaque instance écoute NOTIFY, puis lit dans la table events
ce que ses abonnés n'ont pas encore reçu. Une notification perdue ou en double est sans
conséquence, car seul le dernier numéro transmis à chaque abonné compte.
"""

import asyncio
import contextlib
import logging
from collections import defaultdict

import asyncpg
from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from .auth import COOKIE, user_from_token
from .models import Board, Event, Member
from .schemas import EventOut

CHANNEL = "atelier_board"
BATCH = 500
REVALIDATE_SECONDS = 60

# Codes de fermeture compris par l'interface.
GONE = 4404  # tableau supprimé, ou accès retiré
SIGNED_OUT = 4401
TOO_SLOW = 4408

log = logging.getLogger("atelier.realtime")


class Subscriber:
    def __init__(self, user_id: int, last_seq: int) -> None:
        self.user_id, self.last_seq = user_id, last_seq
        self.queue: asyncio.Queue[str | int] = asyncio.Queue()  # un texte à envoyer, ou un code de fermeture
        self.closed = False

    def close(self, code: int) -> None:
        if not self.closed:
            self.closed = True
            self.queue.put_nowait(code)

    def offer(self, event: EventOut, payload: str) -> None:
        if self.closed or event.seq <= self.last_seq:
            return
        if self.queue.qsize() > 2 * BATCH:
            self.close(TOO_SLOW)  # il se reconnectera et reprendra à son dernier numéro reçu
            return
        self.queue.put_nowait(payload)
        self.last_seq = event.seq
        if event.type == "member.removed" and event.data["userId"] == self.user_id:
            self.close(GONE)


class Hub:
    def __init__(self, dsn: str, sessions: async_sessionmaker[AsyncSession]) -> None:
        self.dsn, self.sessions = dsn, sessions
        self.boards: defaultdict[int, set[Subscriber]] = defaultdict(set)
        self.locks: defaultdict[int, asyncio.Lock] = defaultdict(asyncio.Lock)
        self.tasks: set[asyncio.Task[None]] = set()
        self.listening = asyncio.Event()

    def _spawn_pump(self, board_id: int) -> None:
        if board_id in self.boards:
            task = asyncio.create_task(self._safe_pump(board_id))
            self.tasks.add(task)
            task.add_done_callback(self.tasks.discard)

    async def _safe_pump(self, board_id: int) -> None:
        try:
            await self.pump(board_id)
        except Exception:
            log.exception("diffusion du tableau %s", board_id)
            # Se reconnecter vaut mieux que rester ouvert avec un événement manquant.
            for subscriber in self.boards.get(board_id, ()):
                subscriber.close(TOO_SLOW)

    async def pump(self, board_id: int) -> None:
        """Transmet à chaque abonné du tableau les événements qui lui manquent, dans l'ordre."""
        async with self.locks[board_id]:
            while waiting := [s for s in self.boards.get(board_id, ()) if not s.closed]:
                since = min(s.last_seq for s in waiting)
                async with self.sessions() as db:
                    exists = await db.scalar(select(Board.id).where(Board.id == board_id))
                    query = select(Event).where(Event.board_id == board_id, Event.seq > since)
                    events = [
                        EventOut.model_validate(e) for e in await db.scalars(query.order_by(Event.seq).limit(BATCH))
                    ]
                if exists is None:
                    for subscriber in waiting:
                        subscriber.close(GONE)
                    return
                for event in events:
                    payload = event.model_dump_json(by_alias=True)
                    for subscriber in waiting:
                        subscriber.offer(event, payload)
                if len(events) < BATCH:
                    return

    async def listen(self) -> None:
        """Écoute PostgreSQL en permanence ; se reconnecte et rattrape le retard après une coupure."""
        while True:
            try:
                connection = await asyncpg.connect(self.dsn, timeout=10)
                try:
                    lost = asyncio.Event()
                    connection.add_termination_listener(lambda _, lost=lost: lost.set())
                    await connection.add_listener(
                        CHANNEL, lambda _c, _pid, _ch, payload: self._spawn_pump(int(payload))
                    )
                    self.listening.set()
                    for board_id in list(self.boards):
                        self._spawn_pump(board_id)
                    await lost.wait()
                finally:
                    self.listening.clear()
                    connection.terminate()
            except (OSError, asyncpg.PostgresError, asyncpg.InterfaceError):
                pass
            log.warning("écoute PostgreSQL interrompue, nouvelle tentative")
            await asyncio.sleep(1)

    @contextlib.asynccontextmanager
    async def subscribed(self, board_id: int, subscriber: Subscriber):  # type: ignore[no-untyped-def]
        self.boards[board_id].add(subscriber)
        try:
            await self.pump(board_id)  # rattrape ce qui a été manqué depuis last_seq
            yield
        finally:
            self.boards[board_id].discard(subscriber)
            if not self.boards[board_id]:
                del self.boards[board_id]
                if not self.locks[board_id].locked():
                    del self.locks[board_id]


router = APIRouter()


@router.websocket("/api/boards/{board_id}/live")
async def live(websocket: WebSocket, board_id: int, since: int) -> None:
    state = websocket.app.state
    # Les WebSockets échappent à la politique de même origine : ce contrôle évite qu'un autre site
    # utilise le cookie de session de la personne connectée.
    if websocket.headers.get("origin") != state.settings.app_origin:
        await websocket.close(1008)
        return
    token = websocket.cookies.get(COOKIE)

    async def access() -> tuple[int, int | None]:
        """Renvoie l'identifiant de la personne, et un code de fermeture si l'accès est refusé."""
        async with state.sessions() as db:
            user = await user_from_token(db, token)
            if user is None:
                return 0, SIGNED_OUT
            return user.id, None if await db.get(Member, (board_id, user.id)) else GONE

    user_id, refused = await access()
    await websocket.accept()
    if refused:
        await websocket.close(refused)
        return

    subscriber = Subscriber(user_id, since)

    async def receive() -> None:
        # Le client n'envoie rien ; lire permet seulement de détecter son départ.
        while True:
            await websocket.receive_text()

    async def send() -> None:
        while True:
            item = await subscriber.queue.get()
            if isinstance(item, int):
                await websocket.close(item)
                return
            await websocket.send_text(item)

    async def revalidate() -> None:
        while True:
            await asyncio.sleep(REVALIDATE_SECONDS)
            _, code = await access()
            if code:
                subscriber.close(code)
                return

    async with state.hub.subscribed(board_id, subscriber):
        tasks = [asyncio.create_task(job()) for job in (receive, send)]
        checker = asyncio.create_task(revalidate())
        try:
            done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in done:
                with contextlib.suppress(WebSocketDisconnect, RuntimeError):
                    task.result()
        finally:
            for task in (*tasks, checker):
                task.cancel()
            await asyncio.gather(*tasks, checker, return_exceptions=True)
