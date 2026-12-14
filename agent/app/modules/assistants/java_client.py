from typing import Any, TypeVar

import httpx
from fastapi import HTTPException
from pydantic import TypeAdapter

from app.common.security import configured_token
from app.core.config import INTERNAL_TOKEN_HEADER
from app.modules.assistants.schemas import (
    CandidateSummary,
    HrContext,
    HrConversationRequest,
    HrConversationResult,
    JobDetail,
    JobSummary,
    MockInterviewRequest,
    MockInterviewResult,
    ProfileContext,
    ResumeAnalysisSummary,
    InterviewReview,
)

T = TypeVar("T")


class JavaAssistantClient:
    def __init__(self, http: httpx.AsyncClient, base_url: str):
        self.http = http
        self.base_url = base_url.rstrip("/") + "/internal/v1/assistant-tools"

    async def get_profile_context(
        self, account_id: int, *, request_id: str, timeout: float = 5,
    ) -> ProfileContext:
        return await self._request(
            "GET", f"/candidates/{account_id}/profile-context", ProfileContext, request_id, timeout,
        )

    async def get_resume_analyses(
        self, account_id: int, *, limit: int = 3, request_id: str, timeout: float = 5,
    ) -> list[ResumeAnalysisSummary]:
        return await self._request(
            "GET", f"/candidates/{account_id}/resume-analyses", list[ResumeAnalysisSummary], request_id, timeout,
            params={"limit": min(5, max(1, limit))},
        )

    async def get_interview_reviews(
        self, account_id: int, *, limit: int = 5, request_id: str, timeout: float = 5,
    ) -> list[InterviewReview]:
        return await self._request(
            "GET", f"/candidates/{account_id}/interview-reviews", list[InterviewReview], request_id, timeout,
            params={"limit": min(10, max(1, limit))},
        )

    async def search_jobs(
        self, *, request_id: str, q: str | None = None, skill_tag: str | None = None,
        city: str | None = None, employment_type: str | None = None, limit: int = 10,
        candidate_account_id: int | None = None, exclude_communicated: bool = False,
        timeout: float = 5,
    ) -> list[JobSummary]:
        params = {"q": q, "skillTag": skill_tag, "city": city, "employmentType": employment_type,
                  "limit": limit, "candidateAccountId": candidate_account_id,
                  "excludeCommunicated": exclude_communicated}
        return await self._request("GET", "/jobs", list[JobSummary], request_id, timeout,
                                   params=_present(params))

    async def get_job(self, job_id: int, *, request_id: str, timeout: float = 5) -> JobDetail:
        return await self._request("GET", f"/jobs/{job_id}", JobDetail, request_id, timeout)

    async def create_mock_interview(
        self, options: MockInterviewRequest, *, request_id: str, timeout: float = 90,
    ) -> MockInterviewResult:
        return await self._request("POST", "/mock-interviews", MockInterviewResult, request_id, timeout,
                                   json=options.model_dump(by_alias=True, exclude_none=True))

    async def get_hr_context(
        self, hr_account_id: int, *, request_id: str, timeout: float = 5,
    ) -> HrContext:
        jobs = await self._request("GET", f"/hr/{hr_account_id}/context", list[JobSummary], request_id, timeout)
        return HrContext(published_jobs=jobs)

    async def search_hr_candidates(
        self, hr_account_id: int, *, request_id: str, q: str | None = None,
        skill_tags: list[str] | None = None, job_id: int | None = None,
        exclude_communicated: bool = False, limit: int = 10, timeout: float = 5,
    ) -> list[CandidateSummary]:
        params = _present({"q": q, "jobId": job_id, "excludeCommunicated": exclude_communicated,
                           "limit": limit})
        if skill_tags:
            params["skillTags"] = skill_tags
        return await self._request("GET", f"/hr/{hr_account_id}/candidates", list[CandidateSummary],
                                   request_id, timeout, params=params)

    async def get_hr_candidate(
        self, hr_account_id: int, candidate_id: int, *, request_id: str,
        job_id: int | None = None, timeout: float = 5,
    ) -> CandidateSummary:
        return await self._request("GET", f"/hr/{hr_account_id}/candidates/{candidate_id}", CandidateSummary,
                                   request_id, timeout, params=_present({"jobId": job_id}))

    async def start_hr_conversation(
        self, options: HrConversationRequest, *, request_id: str, timeout: float = 30,
    ) -> HrConversationResult:
        return await self._request("POST", "/hr/conversations", HrConversationResult, request_id, timeout,
                                   json=options.model_dump(by_alias=True, exclude_none=True))

    async def _request(
        self, method: str, path: str, result_type: type[T], request_id: str, timeout: float, **kwargs: Any,
    ) -> T:
        try:
            headers = {"X-Request-Id": request_id}
            token = configured_token()
            if token:
                headers[INTERNAL_TOKEN_HEADER] = token
            response = await self.http.request(
                method, self.base_url + path, headers=headers, timeout=timeout, **kwargs,
            )
            response.raise_for_status()
            body = response.json()
            if not isinstance(body, dict) or body.get("code") != 200:
                raise HTTPException(status_code=502, detail="Java 助手工具执行失败")
            return TypeAdapter(result_type).validate_python(body.get("data"))
        except httpx.TimeoutException as error:
            raise HTTPException(status_code=504, detail="Java 助手工具请求超时") from error
        except (httpx.HTTPError, ValueError) as error:
            raise HTTPException(status_code=502, detail="Java 助手工具响应无效") from error


def _present(params: dict[str, Any]) -> dict[str, Any]:
    return {key: value for key, value in params.items() if value is not None}
