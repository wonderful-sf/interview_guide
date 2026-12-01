from pathlib import Path

from fastapi import Request

from app.core.generation import structured_result
from app.modules.resume_analysis.schemas import ResumeAnalysisRequest, ResumeAnalysisResult

PROMPTS = Path(__file__).with_name("prompts")
SYSTEM = (PROMPTS / "resume-analysis-system.st").read_text(encoding="utf-8")
USER = (PROMPTS / "resume-analysis-user.st").read_text(encoding="utf-8")


async def analyze_resume(request: Request, options: ResumeAnalysisRequest) -> ResumeAnalysisResult:
    user = USER.format(resumeText=options.resume_text)
    return await structured_result(request, options, SYSTEM, user, ResumeAnalysisResult)
