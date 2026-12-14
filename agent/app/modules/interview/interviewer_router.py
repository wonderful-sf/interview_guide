"""自适应面试内部协议；账号身份由 Java 内部令牌保护的业务桥接传入。"""
import asyncio
import json
from weakref import WeakValueDictionary

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import StreamingResponse
from langgraph.types import Command
from pydantic import BaseModel, Field

from app.common.error_logging import log
from app.core.generation import generation_timeout
from app.core.model_client import TimedCall, chat_model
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


def _event(name, value):
    return f"event: {name}\ndata: {json.dumps(value, ensure_ascii=False, separators=(',', ':'))}\n\n"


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


async def _run(request, payload, creating=False):
    graph = _graph(request)
    config = adaptive_config(payload.sessionId)
    # 生命周期锁位于生成器内部：浏览器断流时 async with 同样释放。
    async with _lock(payload.sessionId):
        try:
            async with generation_timeout(payload):
                snapshot = await graph.aget_state(config)
                _check_account(snapshot.values, payload.accountId)
                values = snapshot.values
                argument = None
                if creating and not values:
                    argument = {"session_id": payload.sessionId, "account_id": payload.accountId,
                                "resume_text": payload.resumeText, "job_description": payload.jobDescription,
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
                        argument = Command(resume={"answer": payload.answer, "turnId": payload.turnId,
                                                   "finish": payload.finish})
                if not values or not _waiting(snapshot) and snapshot.next or argument is not None:
                    model = await chat_model(request, payload)  # strong 默认主模型；不要求额外配置。
                    config["configurable"]["model"] = model
                    async for mode, update in graph.astream(argument, config, stream_mode=["updates", "custom"]):
                        if mode == "custom":
                            yield _event("chunk", update)
                            continue
                        for node, state in update.items():
                            if node == "evaluate_turn":
                                yield _event("feedback", state["feedback"])
                            elif node in ("give_hint", "deep_followup", "ask_question"):
                                yield _event("question", {"sessionId": payload.sessionId,
                                    "question": state["question"], "topic": state.get("focus", ""),
                                    "kind": state.get("question_kind", "main"),
                                    "turn": state.get("adaptive_turn", 0)})
                    snapshot = await graph.aget_state(config)
                # 只有图全部挂起或终结才发 done；Java 在此处原子保存 turn、state 与 report。
                yield _event("done", snapshot_detail(payload.sessionId, snapshot))
        except HTTPException as error:
            yield _event("error", {"message": error.detail if isinstance(error.detail, str) else "动态面试处理失败",
                                   "status": error.status_code})
        except Exception:
            log.exception("Adaptive interview stream failed")
            yield _event("error", {"message": "动态面试处理失败，请重试原回答"})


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
    async with _lock(payload.sessionId):
        snapshot = await graph.aget_state(adaptive_config(payload.sessionId))
        if not snapshot.values:
            raise HTTPException(404, "动态面试状态不存在")
        _check_account(snapshot.values, payload.accountId)
        return snapshot_detail(payload.sessionId, snapshot)

