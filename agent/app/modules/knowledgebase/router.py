from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import StreamingResponse

from app.core.generation import GenerationRequest
from app.core.model_client import chat_model
from app.modules.knowledgebase import rag_graph, service, vectors
from app.modules.knowledgebase.schemas import (
    AnswerInput,
    GeneratedQuestions,
    QuestionBankInput,
    RewriteInput,
    TextResult,
)
from app.modules.knowledgebase.vector_schemas import SplitRequest, StoredChunks, VectorBatch, VectorChunks, VectorQuery

router = APIRouter(prefix="/internal/v1/ai")


@router.post("/knowledge-rewrite")
async def rewrite(options: GenerationRequest[RewriteInput], request: Request) -> TextResult:
    return await service.rewrite(request, options)


@router.post("/knowledge-answer")
async def answer(options: GenerationRequest[AnswerInput], request: Request) -> TextResult:
    return await service.answer(request, options)


@router.post("/knowledge-answer-stream", response_class=StreamingResponse, responses={
    200: {"content": {"text/event-stream": {"schema": {"type": "string"}}}},
})
async def answer_stream(options: GenerationRequest[AnswerInput], request: Request) -> StreamingResponse:
    model = await chat_model(request, options)
    return StreamingResponse(
        service.stream_answer(model, options, request.state),
        media_type="text/event-stream",
    )


@router.post("/knowledge-questions")
async def questions(options: GenerationRequest[QuestionBankInput], request: Request) -> GeneratedQuestions:
    return await service.generate_questions(request, options)


@router.post("/knowledge-split")
def split(options: SplitRequest) -> VectorChunks:
    return vectors.split_document(options)


@router.post("/knowledge-vectors")
async def write_batch(options: VectorBatch, request: Request) -> StoredChunks:
    return await vectors.write_batch(request, options)


@router.post("/knowledge-vector-search")
async def search(options: VectorQuery, request: Request) -> VectorChunks:
    result = await rag_graph.retrieve_verified_sources(request, options)
    if result["status"] == "grading_unavailable":
        raise HTTPException(status_code=502, detail="知识库来源审查暂不可用，请稍后重试")
    return VectorChunks(chunks=result["verified_sources"])
