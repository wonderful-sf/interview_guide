from pathlib import Path

from fastapi import Request

from app.core.generation import GenerationRequest, structured_result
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

PROMPTS = Path(__file__).with_name("prompts")
JD_SYSTEM = (PROMPTS / "jd-parse-system.st").read_text(encoding="utf-8")
QUESTION_TEMPLATES = {
    source: (
        (PROMPTS / f"interview-question-{source}-system.st").read_text(encoding="utf-8"),
        (PROMPTS / f"interview-question-{source}-user.st").read_text(encoding="utf-8"),
    )
    for source in ("resume", "skill")
}
EVALUATION_SYSTEM = (PROMPTS / "interview-evaluation-system.st").read_text(encoding="utf-8")
EVALUATION_USER = (PROMPTS / "interview-evaluation-user.st").read_text(encoding="utf-8")
SKILL_ONLY = """
# 通用面试模式
请出该方向的标准面试题，直接考察技术能力。
不要以“你在简历中提到”或“你在项目中”暗示存在简历。
"""
SUMMARY_SYSTEM = "基于逐题评价总结面试表现，不编造经历，给出整体反馈、优势和改进方向。"


async def parse_jd(request: Request, options: GenerationRequest[JdInput]) -> JdCategories:
    system = JD_SYSTEM.format(referenceFileList=options.input.references)
    return await structured_result(request, options, system, options.input.job_description, JdCategories)


async def generate_questions(
    request: Request, options: GenerationRequest[QuestionInput]
) -> InterviewQuestions:
    context = options.input
    system, user = QUESTION_TEMPLATES[context.source]
    if context.source == "skill":
        system += SKILL_ONLY
    return await structured_result(
        request, options, system + context.persona, user.format_map(context.model_dump()), InterviewQuestions
    )


async def evaluate_batch(
    request: Request, options: GenerationRequest[EvaluationInput]
) -> InterviewEvaluation:
    user = EVALUATION_USER.format_map(options.input.model_dump())
    return await structured_result(request, options, EVALUATION_SYSTEM, user, InterviewEvaluation)


async def summarize(request: Request, options: GenerationRequest[SummaryInput]) -> EvaluationSummary:
    return await structured_result(
        request, options, SUMMARY_SYSTEM, options.input.evaluation, EvaluationSummary
    )
