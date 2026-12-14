"""自适应面试内部协议；账号身份由 Java 内部令牌保护的业务桥接传入。"""
import asyncio
import json
import re
from contextlib import asynccontextmanager
from hashlib import sha256
from weakref import WeakValueDictionary

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from langgraph.types import Command
from pydantic import BaseModel, Field
from psycopg import AsyncConnection

from app.common.error_logging import log
from app.core.database import connection_info, database_configured
from app.core.generation import generation_timeout
from app.core.model_client import TimedCall, chat_model
from app.core.guardrails import redact_pii, redact_value
from app.modules.assistants.memory import memory_enabled, namespace, open_memory_cleanup_store
from app.modules.assistants.checkpoints import delete_thread
from app.modules.interview.interviewer_graph import adaptive_config

router = APIRouter(prefix="/internal/v1/ai/interviewer")
_LOCKS = WeakValueDictionary()


class CreateInterview(TimedCall):
    sessionId: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    accountId: int = Field(gt=0)
    resumeText: str = Field(default="", max_length=30000)
    jobDescription: str = Field(default="", max_length=30000)


class TurnRequest(TimedCall):
    sessionId: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    accountId: int = Field(gt=0)
    answer: str = Field(default="", max_length=50000)
    expectedTurn: int = Field(ge=0)
    turnId: str = Field(pattern=r"^[A-Za-z0-9_-]{8,64}$")
    finish: bool = False


class DetailRequest(BaseModel):
    sessionId: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    accountId: int = Field(gt=0)


def _graph(request):
    graph = getattr(request.app.state, "interviewer_graph", None)
    if graph is None:
        raise HTTPException(503, "动态面试暂不可用，请选择标准固定题")
    return graph


def _lock(session_id):
    key = f"adaptive-interview-{session_id}"
    lock = _LOCKS.get(key)
    if lock is None:
        lock = asyncio.Lock()
        _LOCKS[key] = lock
    return lock


@asynccontextmanager
async def _session_lock(session_id):
    """Serialize one interview across local tasks and all workers sharing PostgreSQL."""
    async with _lock(session_id):
        if not database_configured():
            yield
            return
        lock_key = int.from_bytes(sha256(session_id.encode()).digest()[:8], "big", signed=True)
        async with await AsyncConnection.connect(connection_info(), autocommit=True) as connection:
            await connection.execute("SET statement_timeout = '240s'")
            await connection.execute("SET lock_timeout = '240s'")
            await connection.execute("SELECT pg_advisory_lock(%s)", (lock_key,))
            try:
                yield
            finally:
                await connection.execute("SELECT pg_advisory_unlock(%s)", (lock_key,))


async def _check_session_active(session_id, account_id):
    if not database_configured():
        return
    async with await AsyncConnection.connect(connection_info(), autocommit=True) as connection:
        cursor = await connection.execute(
            "SELECT 1 FROM interview_sessions WHERE session_id = %s AND account_id = %s "
            "AND mode = 'ADAPTIVE' AND adaptive_turn_status <> 'DELETING'", (session_id, account_id))
        if await cursor.fetchone() is None:
            raise HTTPException(404, "动态面试状态不存在")


def _event(name, value):
    return f"event: {name}\ndata: {json.dumps(redact_value(value), ensure_ascii=False, separators=(',', ':'))}\n\n"


class _StreamRedactor:
    """保留可能跨 token chunk 的尾部，完整识别后再发出。"""
    _TOKEN_CHARS = frozenset("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._%+-@_")
    _MAX_TOKEN_LENGTH = 1024
    _TOKEN_PATTERN = re.compile(r"[A-Za-z0-9._%+@_-]+")
    _WECHAT_PATTERN = re.compile(r"(?i)(?:微信(?:号)?|wechat)\s*[:：]?\s*([a-z][-_a-z0-9]{5,19})")

    def __init__(self):
        self._pending = ""
        self._discard_until_boundary = False
        self._context_tail = ""

    def feed(self, text: str) -> str:
        value = self._pending + text
        self._pending = ""
        if self._discard_until_boundary:
            boundary = next((i for i, char in enumerate(value) if char not in self._TOKEN_CHARS), None)
            if boundary is None:
                return ""
            value = value[boundary + 1:]
            self._discard_until_boundary = False

        split = len(value)
        while split > 0 and value[split - 1] in self._TOKEN_CHARS:
            split -= 1
        safe, self._pending = value[:split], value[split:]
        if len(self._pending) > self._MAX_TOKEN_LENGTH:
            self._pending = ""
            self._discard_until_boundary = True
            return self._redact_complete(safe) + "[REDACTED]"
        return self._redact_complete(safe)

    def finish(self) -> str:
        pending, self._pending = self._pending, ""
        self._discard_until_boundary = False
        return self._redact_complete(pending)

    def _redact_complete(self, text: str) -> str:
        # 前缀可以先流出，保留有限上下文识别下一批 token 中的微信号。
        context = self._context_tail
        combined = context + text
        self._context_tail = re.sub(r"\s+", " ", combined)[-64:]
        replacements = [(match.start(1) - len(context), match.end(1) - len(context))
                        for match in self._WECHAT_PATTERN.finditer(combined)
                        if match.start(1) >= len(context)]
        for start, end in reversed(replacements):
            text = text[:start] + "[WECHAT_1]" + text[end:]
        result, cursor = [], 0
        for match in self._TOKEN_PATTERN.finditer(text):
            result.append(text[cursor:match.start()])
            token = match.group()
            suffix = token[len(token.rstrip(".")):]
            body = token[:-len(suffix)] if suffix and "@" in token else token
            result.append(redact_pii(body).text + suffix)
            cursor = match.end()
        result.append(text[cursor:])
        return "".join(result)


def _check_account(values, account_id):
    if values and values.get("account_id") != account_id:
        raise HTTPException(404, "动态面试状态不存在")


def snapshot_detail(session_id, snapshot):
    values = snapshot.values
    return {"sessionId": session_id, "mode": "ADAPTIVE", "status": values.get("status", "WAITING"),
            "topics": values.get("topics", []), "topicIndex": values.get("topic_index", 0),
            "question": values.get("question", ""), "focus": values.get("focus", ""),
            "questionKind": values.get("question_kind", "main"), "feedback": values.get("feedback"),
            "history": values.get("history", []), "report": values.get("report"),
            "turn": values.get("adaptive_turn", 0), "lastTurnId": values.get("last_turn_id", ""),
            "pending": bool(snapshot.next), "waitingForAnswer": _waiting(snapshot)}


def _waiting(snapshot):
    return any(task.interrupts for task in snapshot.tasks)


def _remember_report(request, session_id, account_id, report):
    """将已生成报告的薄弱点幂等写入本人记忆，失败不阻塞面试结果。"""
    if not memory_enabled() or not report:
        return
    store = getattr(request.app.state, "memory_store", None)
    tasks = getattr(request.app.state, "memory_tasks", None)
    if store is None or tasks is None or len(tasks) >= 32:
        return
    clean = redact_value(report)
    topics = clean.get("weakTopics", [])
    advice = "；".join(str(item) for item in clean.get("reviewAdvice", []))[:1200]
    async def write():
        try:
            async with asyncio.timeout(10):
                async with _session_lock(session_id):
                    await _check_session_active(session_id, account_id)
                    owner = namespace("candidate", account_id)
                    for topic in topics[:10]:
                        text = str(topic).strip()[:500]
                        if not text:
                            continue
                        key = f"adaptive-{session_id}-{sha256(text.encode()).hexdigest()[:16]}"
                        if await store.aget(owner, key) is None:
                            await store.aput(owner, key, {"text": f"模拟面试暴露的薄弱考点：{text}。复习建议：{advice}",
                                                         "source": "adaptive_interview", "session_id": session_id})
        except Exception as error:
            log.warning("Optional interview memory write unavailable (%s)", type(error).__name__)
    task = asyncio.create_task(write(), name=f"interview-memory-write-{session_id}")
    tasks.add(task)
    task.add_done_callback(tasks.discard)


async def _run(request, payload, creating=False):
    graph = _graph(request)
    config = adaptive_config(payload.sessionId)
    redactor = _StreamRedactor()
    try:
        # 从等待会话锁开始计算同一请求预算，避免排队额外消耗完整超时时间。
        async with generation_timeout(payload):
            # 生命周期锁位于生成器内部：浏览器断流时 async with 同样释放。
            async with _session_lock(payload.sessionId):
                await _check_session_active(payload.sessionId, payload.accountId)
                snapshot = await graph.aget_state(config)
                _check_account(snapshot.values, payload.accountId)
                values = snapshot.values
                was_completed = values.get("status") == "COMPLETED"
                argument = None
                if creating and not values:
                    argument = {"session_id": payload.sessionId, "account_id": payload.accountId,
                                "resume_text": redact_value(payload.resumeText), "job_description": redact_value(payload.jobDescription),
                                "adaptive_turn": 0, "last_turn_id": ""}
                elif not values:
                    raise HTTPException(404, "动态面试状态不存在")
                elif not creating:
                    turn = values.get("adaptive_turn", 0)
                    last_id = values.get("last_turn_id", "")
                    pending_id = values.get("pending_turn_id", "")
                    if payload.turnId == last_id:
                        # 相同请求已评估：若在下一题/报告处失败，继续剩余节点，不重复 resume。
                        argument = None
                    elif payload.expectedTurn != turn:
                        raise HTTPException(409, "回答轮次已变化，请刷新页面")
                    elif not _waiting(snapshot):
                        if payload.turnId != pending_id:
                            raise HTTPException(409, "上一轮尚未完成，请重试原回答")
                    else:
                        if not payload.finish and not payload.answer.strip():
                            raise HTTPException(422, "回答不能为空")
                        argument = Command(resume={"answer": redact_value(payload.answer), "turnId": payload.turnId,
                                                   "finish": payload.finish})
                if not values or not _waiting(snapshot) and snapshot.next or argument is not None:
                    model = await chat_model(request, payload)  # strong 默认主模型；不要求额外配置。
                    config["configurable"]["model"] = model
                    async for mode, update in graph.astream(argument, config, stream_mode=["updates", "custom"]):
                        if mode == "custom":
                            chunk = update.get("text", "") if isinstance(update, dict) else ""
                            safe = redactor.feed(chunk) if isinstance(chunk, str) else ""
                            if safe:
                                yield _event("chunk", {**update, "text": safe})
                            continue
                        for node, state in update.items():
                            if node == "evaluate_turn":
                                yield _event("feedback", state["feedback"])
                            elif node in ("give_hint", "deep_followup", "ask_question"):
                                yield _event("question", {"sessionId": payload.sessionId,
                                    "question": state["question"], "topic": state.get("focus", ""),
                                    "kind": state.get("question_kind", "main"),
                                    "turn": state.get("adaptive_turn", 0)})
                tail = redactor.finish()
                if tail:
                    yield _event("chunk", {"type": "chunk", "text": tail})
                snapshot = await graph.aget_state(config)
                # 只有图全部挂起或终结才发 done；Java 在此处原子保存 turn、state 与 report。
                if not was_completed and snapshot.values.get("status") == "COMPLETED":
                    _remember_report(request, payload.sessionId, payload.accountId, snapshot.values.get("report"))
                yield _event("done", redact_value(snapshot_detail(payload.sessionId, snapshot)))
    except HTTPException as error:
        yield _event("error", {"message": error.detail if isinstance(error.detail, str) else "动态面试处理失败",
                               "status": error.status_code})
    except Exception:
        log.exception("Adaptive interview stream failed")
        yield _event("error", {"message": "动态面试处理失败，请重试原回答"})


async def _delete_report_memories(store, session_id, account_id):
    if store is None:
        return
    if store is None:
        return
    owner = namespace("candidate", account_id)
    items = await store.asearch(owner, filter={"session_id": session_id}, limit=100)
    for item in items:
        value = item.value if isinstance(item.value, dict) else {}
        if value.get("source") == "adaptive_interview" and value.get("session_id") == session_id:
            await store.adelete(owner, item.key)


@router.post("/create")
async def create(payload: CreateInterview, request: Request):
    _graph(request)
    return StreamingResponse(_run(request, payload, creating=True), media_type="text/event-stream")


@router.post("/turn")
async def submit(payload: TurnRequest, request: Request):
    _graph(request)
    return StreamingResponse(_run(request, payload), media_type="text/event-stream")


@router.post("/detail")
async def detail(payload: DetailRequest, request: Request):
    graph = _graph(request)
    async with _session_lock(payload.sessionId):
        await _check_session_active(payload.sessionId, payload.accountId)
        snapshot = await graph.aget_state(adaptive_config(payload.sessionId))
        if not snapshot.values:
            raise HTTPException(404, "动态面试状态不存在")
        _check_account(snapshot.values, payload.accountId)
        return redact_value(snapshot_detail(payload.sessionId, snapshot))


@router.delete("/delete", status_code=204, response_class=Response)
async def delete(payload: DetailRequest, request: Request):
    graph = _graph(request)
    checkpointer = getattr(request.app.state, "checkpointer", None)
    if checkpointer is None:
        raise HTTPException(503, "动态面试暂不可用")
    async with _session_lock(payload.sessionId):
        snapshot = await graph.aget_state(adaptive_config(payload.sessionId))
        if snapshot.values:
            _check_account(snapshot.values, payload.accountId)
        store = getattr(request.app.state, "memory_store", None)
        if store is not None:
            await _delete_report_memories(store, payload.sessionId, payload.accountId)
        else:
            async with open_memory_cleanup_store() as cleanup_store:
                await _delete_report_memories(cleanup_store, payload.sessionId, payload.accountId)
        await delete_thread(checkpointer, adaptive_config(payload.sessionId)["configurable"]["thread_id"])
    return Response(status_code=204)

