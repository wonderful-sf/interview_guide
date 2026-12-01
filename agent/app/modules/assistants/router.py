from pathlib import Path
from typing import Literal

from fastapi import APIRouter, HTTPException, Request
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from pydantic import BaseModel, Field

from app.core.generation import GenerationRequest, complete_text
from app.core.model_client import NonBlank

router = APIRouter(prefix="/internal/v1/ai")

PROMPT_DIR = Path(__file__).with_name("prompts")
PROMPTS = {
    role: (PROMPT_DIR / f"{role.lower()}-system.st").read_text(encoding="utf-8")
    for role in ("CANDIDATE", "HR")
}


class HistoryTurn(BaseModel):
    question: NonBlank = Field(max_length=4000)
    answer: NonBlank


class AssistantInput(BaseModel):
    role: Literal["CANDIDATE", "HR"]
    question: NonBlank = Field(max_length=4000)
    history: list[HistoryTurn] = Field(max_length=5)


class AssistantReply(BaseModel):
    text: str


@router.post("/assistant-reply")
async def reply(options: GenerationRequest[AssistantInput], request: Request) -> AssistantReply:
    context = options.input
    messages = [SystemMessage(content=PROMPTS[context.role])]
    for turn in context.history:
        messages.extend([HumanMessage(content=turn.question), AIMessage(content=turn.answer)])
    messages.append(HumanMessage(content=context.question))

    answer = (await complete_text(request, options, messages)).strip()
    if not answer:
        raise HTTPException(status_code=502, detail="模型未返回有效回复")
    return AssistantReply(text=answer)
