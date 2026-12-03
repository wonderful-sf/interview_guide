from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

from app.core.database import connection_info, database_configured


@asynccontextmanager
async def open_checkpointer(
    override: BaseCheckpointSaver | None = None,
) -> AsyncIterator[BaseCheckpointSaver | None]:
    """使用应用级 PostgreSQL 连接池，测试可直接注入内存 Saver。"""
    if override is not None or not database_configured():
        yield override
        return

    async with AsyncConnectionPool(
        connection_info(),
        kwargs={"autocommit": True, "prepare_threshold": 0, "row_factory": dict_row},
        open=False, min_size=1, max_size=5, timeout=5,
    ) as pool:
        saver = AsyncPostgresSaver(pool)
        await saver.setup()
        yield saver


async def delete_thread(checkpointer: BaseCheckpointSaver, thread_id: str) -> None:
    """清理一个线程的快照、中间写入和引用的数据。"""
    await checkpointer.adelete_thread(thread_id)
