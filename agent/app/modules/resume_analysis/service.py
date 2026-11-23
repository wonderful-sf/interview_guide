from asyncio import timeout
from pathlib import Path

from langchain_core.output_parsers import PydanticOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_openai import ChatOpenAI
from langsmith import tracing_context

from app.modules.resume_analysis.schemas import ResumeAnalysisResult

PROMPTS = Path(__file__).with_name("prompts")
OUTPUT = PydanticOutputParser(pydantic_object=ResumeAnalysisResult)
PROMPT = ChatPromptTemplate.from_messages([
    ("system", (PROMPTS / "resume-analysis-system.st").read_text(encoding="utf-8")),
    ("human", (PROMPTS / "resume-analysis-user.st").read_text(encoding="utf-8") + "\n\n{format_instructions}"),
]).partial(format_instructions=OUTPUT.get_format_instructions())


async def analyze_resume(model: ChatOpenAI, resume_text: str, timeout_seconds: float) -> ResumeAnalysisResult:
    chain = PROMPT | model | OUTPUT
    with tracing_context(enabled=False):
        async with timeout(timeout_seconds):
            return await chain.ainvoke({"resumeText": resume_text})
