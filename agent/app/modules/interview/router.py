from fastapi import APIRouter, Request

from app.core.generation import GenerationRequest
from app.modules.interview import service
from app.modules.interview.schemas import (
    EvaluationInput,
    EvaluationSummary,
    InterviewEvaluation,
    InterviewQuestions,
    JdCategories,
    JdInput,
    QuestionInput,
    SummaryInput,
)

router = APIRouter(prefix="/internal/v1/ai")


@router.post("/interview-jd")
async def jd(options: GenerationRequest[JdInput], request: Request) -> JdCategories:
    return await service.parse_jd(request, options)


@router.post("/interview-questions")
async def questions(options: GenerationRequest[QuestionInput], request: Request) -> InterviewQuestions:
    return await service.generate_questions(request, options)


@router.post("/interview-evaluation")
async def evaluation(options: GenerationRequest[EvaluationInput], request: Request) -> InterviewEvaluation:
    return await service.evaluate_batch(request, options)


@router.post("/interview-summary")
async def summary(options: GenerationRequest[SummaryInput], request: Request) -> EvaluationSummary:
    return await service.summarize(request, options)
