from fastapi import APIRouter, HTTPException, Request
from langchain_core.exceptions import OutputParserException
from openai import APITimeoutError, OpenAIError

from app.common.error_logging import log
from app.common.schemas import ErrorResponse
from app.core.model_client import chat_model
from app.modules.resume_analysis.schemas import ResumeAnalysisRequest, ResumeAnalysisResult
from app.modules.resume_analysis.service import analyze_resume

router = APIRouter(prefix="/internal/v1/ai")


@router.post("/resume-analysis", responses={
    502: {"model": ErrorResponse, "description": "模型调用或结果校验失败"},
    504: {"model": ErrorResponse, "description": "模型调用超时"},
})
async def analyze(options: ResumeAnalysisRequest, request: Request) -> ResumeAnalysisResult:
    try:
        return await analyze_resume(await chat_model(request, options), options.resume_text, options.timeout_seconds)
    except (TimeoutError, APITimeoutError) as error:
        log.exception("Resume analysis failed")
        raise HTTPException(status_code=504, detail="模型调用超时") from error
    except OutputParserException as error:
        log.exception("Resume analysis failed")
        raise HTTPException(status_code=502, detail="模型返回的评分格式无效") from error
    except OpenAIError as error:
        log.exception("Resume analysis failed")
        raise HTTPException(status_code=502, detail="模型调用失败") from error
