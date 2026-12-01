import json
from asyncio import timeout
from collections.abc import AsyncIterator
from pathlib import Path

from fastapi import HTTPException, Request
from langchain_core.messages import AIMessage, BaseMessage, HumanMessage, SystemMessage
from langchain_openai import ChatOpenAI
from openai import APITimeoutError, OpenAIError

from app.common.error_logging import log
from app.core.generation import GenerationRequest, structured_result
from app.core.model_client import chat_model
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


async def complete_text(
    request: Request,
    options: GenerationRequest[AnswerInput] | GenerationRequest[RewriteInput],
    messages: list[BaseMessage],
) -> TextResult:
    try:
        async with timeout(options.timeout_seconds):
            model = await chat_model(request, options)
            reply = await model.ainvoke(messages)
            return TextResult(text=reply.text)
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Knowledge answer failed")
        raise HTTPException(status_code=504, detail="模型调用超时") from error
    except OpenAIError as error:
        log.exception("Knowledge answer failed")
        raise HTTPException(status_code=502, detail="模型调用失败") from error


async def answer(request: Request, options: GenerationRequest[AnswerInput]) -> TextResult:
    return await complete_text(request, options, answer_messages(options.input))


async def rewrite(request: Request, options: GenerationRequest[RewriteInput]) -> TextResult:
    user = f"用户原始问题：\n{options.input.question}\n\n对话历史：\n{options.input.history}"
    return await complete_text(request, options, [
        SystemMessage(content=REWRITE_SYSTEM), HumanMessage(content=user),
    ])


def stream_event(event: str, text: str = "") -> str:
    return "data: " + json.dumps({"event": event, "text": text}, ensure_ascii=False) + "\n\n"


async def stream_answer(model: ChatOpenAI, options: GenerationRequest[AnswerInput]) -> AsyncIterator[str]:
    try:
        async with timeout(options.timeout_seconds):
            async for chunk in model.astream(answer_messages(options.input)):
                if chunk.text:
                    yield stream_event("chunk", chunk.text)
        yield stream_event("done")
    except (TimeoutError, APITimeoutError, OpenAIError):
        log.exception("Knowledge answer stream failed")
        yield stream_event("failure")


async def generate_questions(
    request: Request, options: GenerationRequest[QuestionBankInput]
) -> GeneratedQuestions:
    user = BANK_USER.format_map(options.input.model_dump())
    return await structured_result(request, options, BANK_SYSTEM, user, GeneratedQuestions)
