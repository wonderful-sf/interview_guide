from asyncio import timeout
from typing import Literal

from fastapi import APIRouter, HTTPException, Request
from langchain_core.messages import AIMessage, HumanMessage, SystemMessage
from langsmith import tracing_context
from openai import APITimeoutError, OpenAIError
from pydantic import BaseModel, Field

from app.common.error_logging import log
from app.core.generation import GenerationRequest
from app.core.model_client import NonBlank, chat_model

router = APIRouter(prefix="/internal/v1/ai")

PROMPTS = {
    "CANDIDATE": "你是 HireU 的求职助手。帮助用户梳理求职方向、修改简历措辞、准备面试和撰写求职沟通草稿。"
    "基于对话里用户提供的信息给建议，缺少岗位或个人背景时，可以询问一个具体问题。"
    "你无法读取 HireU 的岗位、简历和会话记录，也无法替用户提交申请或发送消息。",
    "HR": "你是 HireU 的招聘助手。帮助用户梳理岗位要求、撰写职位描述、准备岗位相关的面试问题和招聘沟通草稿。"
    "围绕实际岗位职责和能力给建议。你无法读取 HireU 的岗位、候选人简历和会话记录，也无法替用户发布或发送内容。",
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

    try:
        with tracing_context(enabled=False):
            async with timeout(options.timeout_seconds):
                model = await chat_model(request, options)
                answer = (await model.ainvoke(messages)).text.strip()
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Assistant reply failed")
        raise HTTPException(status_code=504, detail="模型调用超时") from error
    except OpenAIError as error:
        log.exception("Assistant reply failed")
        raise HTTPException(status_code=502, detail="模型调用失败") from error
    if not answer:
        raise HTTPException(status_code=502, detail="模型未返回有效回复")
    return AssistantReply(text=answer)
