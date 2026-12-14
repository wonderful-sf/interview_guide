"""Token-bounded conversational context and opt-in per-account semantic memory."""

from contextlib import asynccontextmanager
import json
import os
import logging
import re
from contextlib import AsyncExitStack
from typing import Any, AsyncIterator

import tiktoken
from langchain_core.messages import BaseMessage, HumanMessage, SystemMessage
from langchain_openai import OpenAIEmbeddings
from langgraph.store.postgres.aio import AsyncPostgresStore
from langgraph.store.postgres.base import PoolConfig
from psycopg import AsyncConnection
from psycopg.rows import dict_row

from app.core.database import connection_info, database_configured

logger = logging.getLogger(__name__)

_ENCODING = tiktoken.get_encoding("cl100k_base")
_HARD_CONSTRAINTS = ("目标城市", "薪资底线", "期望薪资", "排除", "不考虑", "必须", "不能")


def count_tokens(messages: list[BaseMessage] | list[dict[str, Any]], model: str = "gpt-4o-mini") -> int:
    del model  # cl100k is a stable compatible estimate for configured OpenAI-style providers.
    total = 0
    for message in messages:
        if isinstance(message, BaseMessage):
            content = message.content
            role = message.type
            extra = {field: getattr(message, field) for field in
                     ("tool_calls", "additional_kwargs", "tool_call_id") if getattr(message, field, None)}
        else:
            content = message.get("content", "")
            role = str(message.get("role", "user"))
            extra = {key: value for key, value in message.items() if key not in {"content", "role"}}
        total += (len(_ENCODING.encode(str(content))) + len(_ENCODING.encode(role)) + 4
                  + (len(_ENCODING.encode(json.dumps(extra, ensure_ascii=False, default=str))) if extra else 0))
    return total


async def compress_history(messages: list[BaseMessage], *, token_budget: int = 6000, summary: str = "",
                          summarizer=None) -> tuple[list[BaseMessage], str]:
    """Summarize old turns and guarantee summary plus retained messages fit the budget."""
    if token_budget < 128:
        raise ValueError("token_budget must be at least 128")
    from app.core.guardrails import redact_value
    messages, summary = redact_value(messages), redact_value(summary)
    if count_tokens(messages) + len(_ENCODING.encode(summary)) <= token_budget:
        return messages, summary
    if summarizer is None:
        raise ValueError("A summarizer is required when conversational history exceeds its token budget")

    retained_budget = int(token_budget * 0.70)
    retained = list(messages)
    while len(retained) > 1 and count_tokens(retained) > retained_budget:
        retained.pop(0)
    # Never leave a tool result without the assistant tool-call message preceding it.
    while retained and retained[0].type == "tool":
        retained.pop(0)
    # A single exceptionally long latest message must also be bounded.
    if count_tokens(retained) > retained_budget and retained:
        last = retained[-1]
        content = str(last.content)
        allowance = max(16, retained_budget - count_tokens([last.model_copy(update={"content": ""})]))
        retained[-1] = last.model_copy(update={"content": _ENCODING.decode(_ENCODING.encode(content)[-allowance:])})
        if count_tokens(retained) > retained_budget:
            retained = []

    old = messages[:len(messages) - len(retained)]
    if retained and retained[-1].content != messages[-1].content:
        old = messages  # Summarize the omitted prefix of an oversized latest message too.
    source = (summary + "\n" if summary else "") + "\n".join(f"{m.type}: {m.content}" for m in old)
    result = await summarizer(redact_value(source))
    condensed = result.content if isinstance(result, BaseMessage) else str(result)
    all_context = summary + "\n" + "\n".join(str(m.content) for m in messages)
    lines = re.split(r"[。；;\n]", all_context)
    constraints = list(dict.fromkeys(line.strip() for line in lines if any(key in line for key in _HARD_CONSTRAINTS)))
    constraint_text = "\n".join(constraints)
    summary_budget = max(16, token_budget - count_tokens(retained) - 24)
    constrained = "硬约束：\n" + constraint_text if constraint_text else ""
    if len(_ENCODING.encode(constrained)) > token_budget - 24:
        raise ValueError("Hard constraints exceed token budget; increase the budget rather than dropping constraints")
    while retained and count_tokens(retained) + len(_ENCODING.encode(constrained)) + 24 > token_budget:
        retained.pop(0)
    summary_budget = max(16, token_budget - count_tokens(retained) - 24)
    remaining = max(0, summary_budget - len(_ENCODING.encode(constrained)))
    condensed = _ENCODING.decode(_ENCODING.encode(redact_value(condensed))[:remaining])
    updated = (condensed + ("\n" + constrained if constrained else "")).strip()
    updated = redact_value(updated)
    # Keep the newest complete context when possible; trim further if summary metadata costs exceed estimate.
    while retained and count_tokens(retained) + len(_ENCODING.encode(updated)) > token_budget:
        retained.pop(0)
    if count_tokens(retained) + len(_ENCODING.encode(updated)) > token_budget:
        updated = _ENCODING.decode(_ENCODING.encode(updated)[:max(0, token_budget - count_tokens(retained))])
    return retained, updated


def memory_enabled() -> bool:
    return os.getenv("AI_LONG_TERM_MEMORY_ENABLED", "false").strip().lower() == "true"


@asynccontextmanager
async def open_memory_store() -> AsyncIterator[AsyncPostgresStore | None]:
    """Open the LangGraph-managed store tables only when memory is explicitly enabled."""
    if not memory_enabled() or not database_configured():
        yield None
        return
    from app.modules.providers import repository
    from asyncio import to_thread
    async with AsyncExitStack() as stack:
        store = None
        try:
            connection = await to_thread(repository.default_embedding)
            embeddings = OpenAIEmbeddings(base_url=str(connection.base_url).rstrip("/"), model=connection.model,
                api_key=connection.api_key, dimensions=1024, check_embedding_ctx_length=False, max_retries=0)
            # Verify Flyway provisioned LangGraph's pinned schema; never run framework DDL here.
            async with await AsyncConnection.connect(connection_info(), autocommit=True,
                                                     row_factory=dict_row) as connection_check:
                store_version = await (await connection_check.execute(
                    "SELECT max(v) AS v FROM store_migrations")).fetchone()
                vector_version = await (await connection_check.execute(
                    "SELECT max(v) AS v FROM vector_migrations")).fetchone()
                if (not store_version or store_version["v"] != 3
                        or not vector_version or vector_version["v"] != 2):
                    raise RuntimeError("Flyway-managed semantic memory schema is not current")
            store = await stack.enter_async_context(AsyncPostgresStore.from_conn_string(connection_info(), index={
                "dims": 1024, "embed": embeddings, "fields": ["text"]
            }, pool_config=PoolConfig(min_size=1, max_size=3)))
        except Exception as error:
            # Keep optional-store setup failure isolated from errors raised by the caller's lifespan.
            logger.warning("Optional semantic memory unavailable (%s)", type(error).__name__)
        yield store


def namespace(role: str, account_id: int | str) -> tuple[str, str]:
    normalized = role.strip().lower()
    if normalized not in {"candidate", "hr"} or int(account_id) <= 0:
        raise ValueError("Invalid memory namespace")
    return normalized, str(int(account_id))


async def extract_and_store(store: AsyncPostgresStore | None, role: str, account_id: int | str,
                            conversation: str, extractor, *, enabled: bool = True) -> list[str]:
    if not enabled or store is None or not memory_enabled():
        return []
    from app.core.guardrails import redact_value
    extracted = await extractor(redact_value(conversation))
    memories = extracted if isinstance(extracted, list) else [extracted]
    keys = []
    for item in memories:
        value = redact_value(item if isinstance(item, dict) else {"text": str(item)})
        if not str(value.get("text", "")).strip():
            continue
        import uuid
        key = str(uuid.uuid4())
        await store.aput(namespace(role, account_id), key, value)
        keys.append(key)
    return keys


async def recall(store: AsyncPostgresStore | None, role: str, account_id: int | str, query: str, *, top_k: int = 5,
                 enabled: bool = True):
    if not enabled or store is None or not memory_enabled():
        return []
    if not 1 <= top_k <= 20:
        raise ValueError("top_k must be between 1 and 20")
    from app.core.guardrails import redact_value
    return await store.asearch(namespace(role, account_id), query=redact_value(query), limit=top_k)


async def list_memories(store: AsyncPostgresStore | None, role: str, account_id: int | str, *, limit: int = 100,
                       enabled: bool = True):
    if not enabled or store is None or not memory_enabled():
        return []
    return await store.asearch(namespace(role, account_id), limit=max(1, min(limit, 200)))


async def delete_memory(store: AsyncPostgresStore | None, role: str, account_id: int | str, key: str, *,
                        enabled: bool = True) -> bool:
    if not enabled or store is None or not memory_enabled():
        return False
    own = namespace(role, account_id)
    if await store.aget(own, key) is None:
        return False
    await store.adelete(own, key)
    return True


def memories_as_message(items) -> SystemMessage | None:
    if not items:
        return None
    return SystemMessage(content="仅供个性化参考的已确认记忆：\n" + "\n".join(
        f"- {item.value.get('text', json.dumps(item.value, ensure_ascii=False))}" for item in items))
