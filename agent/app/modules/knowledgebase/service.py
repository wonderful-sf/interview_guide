import json
from collections.abc import AsyncGenerator, AsyncIterator
from contextlib import aclosing
from pathlib import Path

from fastapi import HTTPException, Request
from langchain_core.messages import AIMessage, BaseMessage, HumanMessage, SystemMessage
from langchain_openai import ChatOpenAI
from starlette.datastructures import State

from app.common.error_logging import request_state
from app.core.generation import GenerationRequest, complete_text, stream_text, structured_result
from app.modules.knowledgebase.schemas import AnswerInput, GeneratedQuestions, QuestionBankInput, RewriteInput, TextResult

PROMPTS = Path(__file__).with_name("prompts")
ANSWER_SYSTEM = (PROMPTS / "knowledgebase-query-system.st").read_text(encoding="utf-8")
ANSWER_USER = (PROMPTS / "knowledgebase-query-user.st").read_text(encoding="utf-8")
REWRITE_SYSTEM = (PROMPTS / "knowledgebase-query-rewrite.st").read_text(encoding="utf-8")
BANK_SYSTEM = (PROMPTS / "knowledgebase-question-generation-system.st").read_text(encoding="utf-8")
BANK_USER = (PROMPTS / "knowledgebase-question-generation-user.st").read_text(encoding="utf-8")


def answer_messages(context: AnswerInput) -> list[BaseMessage]:
    history = [
        HumanMessage(content=message.content) if message.role == "user" else AIMessage(content=message.content)
        for message in context.history
    ]
    question = ANSWER_USER.format(context=context.context, question=context.question)
    return [SystemMessage(content=ANSWER_SYSTEM), *history, HumanMessage(content=question)]


async def answer(request: Request, options: GenerationRequest[AnswerInput]) -> TextResult:
    return TextResult(text=await complete_text(request, options, answer_messages(options.input)))


async def rewrite(request: Request, options: GenerationRequest[RewriteInput]) -> TextResult:
    user = f"用户原始问题：\n{options.input.question}\n\n对话历史：\n{options.input.history}"
    messages = [
        SystemMessage(content=REWRITE_SYSTEM), HumanMessage(content=user),
    ]
    return TextResult(text=await complete_text(request, options, messages))


def stream_event(event: str, text: str = "") -> str:
    return "data: " + json.dumps({"event": event, "text": text}, ensure_ascii=False) + "\n\n"


def answer_chunks(model: ChatOpenAI, options: GenerationRequest[AnswerInput]) -> AsyncGenerator[str, None]:
    return stream_text(model, options, answer_messages(options.input))


async def stream_answer(
    model: ChatOpenAI, options: GenerationRequest[AnswerInput], state: State | None = None
) -> AsyncIterator[str]:
    context = request_state.set(state) if state is not None else None
    try:
        async with aclosing(answer_chunks(model, options)) as chunks:
            async for chunk in chunks:
                yield stream_event("chunk", chunk)
        yield stream_event("done")
    except HTTPException:
        yield stream_event("failure")
    finally:
        if context is not None:
            request_state.reset(context)


async def generate_questions(
    request: Request, options: GenerationRequest[QuestionBankInput]
) -> GeneratedQuestions:
    user = BANK_USER.format_map(options.input.model_dump())
    return await structured_result(request, options, BANK_SYSTEM, user, GeneratedQuestions)
