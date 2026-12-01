from fastapi import APIRouter, Request

from app.common.schemas import ErrorResponse
from app.modules.resume_analysis.schemas import ResumeAnalysisRequest, ResumeAnalysisResult
from app.modules.resume_analysis.service import analyze_resume

router = APIRouter(prefix="/internal/v1/ai")


@router.post("/resume-analysis", responses={
    502: {"model": ErrorResponse, "description": "模型调用或结果校验失败"},
    504: {"model": ErrorResponse, "description": "模型调用超时"},
})
async def analyze(options: ResumeAnalysisRequest, request: Request) -> ResumeAnalysisResult:
    return await analyze_resume(request, options)
