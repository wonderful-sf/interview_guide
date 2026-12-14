"""Internal self-service endpoints for the authenticated Java memory facade."""

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from pydantic import BaseModel

from app.common.security import verify_internal_token
from app.core.guardrails import redact_value
from app.modules.assistants.memory import delete_memory, list_memories, memory_enabled

router = APIRouter(prefix="/internal/v1/ai/memories", dependencies=[Depends(verify_internal_token)])


class MemoryItem(BaseModel):
    key: str
    text: str


class MemoryList(BaseModel):
    items: list[MemoryItem]
    enabled: bool


@router.get("/{role}/{account_id}")
async def get_memories(role: str, account_id: int, request: Request, limit: int = Query(default=100, ge=1, le=200)) -> MemoryList:
    if role not in {"candidate", "hr"} or account_id <= 0:
        raise HTTPException(status_code=400, detail="Invalid memory owner")
    store = getattr(request.app.state, "memory_store", None)
    rows = await list_memories(store, role, account_id, limit=limit)
    return MemoryList(items=[MemoryItem(key=row.key, text=redact_value(str(row.value.get("text", "")))) for row in rows],
                      enabled=store is not None and memory_enabled())


@router.delete("/{role}/{account_id}/{key}", status_code=204)
async def remove_memory(role: str, account_id: int, key: str, request: Request):
    if role not in {"candidate", "hr"} or account_id <= 0:
        raise HTTPException(status_code=400, detail="Invalid memory owner")
    store = getattr(request.app.state, "memory_store", None)
    if store is not None and not await delete_memory(store, role, account_id, key):
        raise HTTPException(status_code=404, detail="Memory not found")
