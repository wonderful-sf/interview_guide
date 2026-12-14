from asyncio import to_thread
from contextlib import asynccontextmanager, contextmanager
from os import environ
from typing import AsyncIterator, Iterator

import psycopg
from psycopg.conninfo import make_conninfo
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool, ConnectionPool

_sync_pool: ConnectionPool | None = None
_async_pool: AsyncConnectionPool | None = None


def database_configured() -> bool:
    return any(environ.get(key) for key in (
        "HIREU_AI_DATABASE_URL", "POSTGRES_HOST", "POSTGRES_PORT",
        "POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD",
    ))


def connection_info() -> str:
    conninfo = environ.get("HIREU_AI_DATABASE_URL")
    settings = {} if conninfo else {
        "host": environ.get("POSTGRES_HOST", "127.0.0.1"),
        "port": environ.get("POSTGRES_PORT", "5432"),
        "dbname": environ.get("POSTGRES_DB", "interview_guide"),
        "user": environ.get("POSTGRES_USER", "postgres"),
        "password": environ.get("POSTGRES_PASSWORD", ""),
    }
    return make_conninfo(
        conninfo or "", **settings, connect_timeout=5,
        options="-c statement_timeout=20000 -c lock_timeout=5000",
    )


@asynccontextmanager
async def open_pools() -> AsyncIterator[None]:
    """在应用生命周期内打开同步和异步 PostgreSQL 连接池。"""
    global _sync_pool, _async_pool
    if not database_configured():
        yield
        return
    if _sync_pool is not None or _async_pool is not None:
        raise RuntimeError("PostgreSQL pools are already open")

    sync_pool = ConnectionPool(
        connection_info(), kwargs={"row_factory": dict_row},
        open=False, min_size=1, max_size=5, timeout=5,
    )
    async_pool = AsyncConnectionPool(
        connection_info(), kwargs={"row_factory": dict_row},
        open=False, min_size=1, max_size=5, timeout=5,
    )
    sync_opened = False
    async_opened = False
    try:
        await to_thread(sync_pool.open, wait=True, timeout=5)
        sync_opened = True
        await async_pool.open(wait=True, timeout=5)
        async_opened = True
        _sync_pool, _async_pool = sync_pool, async_pool
        yield
    finally:
        _sync_pool, _async_pool = None, None
        if async_opened:
            await async_pool.close()
        if sync_opened:
            await to_thread(sync_pool.close)


@contextmanager
def connect() -> Iterator[psycopg.Connection]:
    """从生命周期级同步连接池借出连接，兼容现有仓储调用。"""
    if _sync_pool is None:
        raise RuntimeError("PostgreSQL sync pool is not open")
    with _sync_pool.connection() as connection:
        yield connection


@asynccontextmanager
async def async_connection() -> AsyncIterator[psycopg.AsyncConnection]:
    """从生命周期级异步连接池借出连接，供异步读写逐步迁移。"""
    if _async_pool is None:
        raise RuntimeError("PostgreSQL async pool is not open")
    async with _async_pool.connection() as connection:
        yield connection


aconnect = async_connection
