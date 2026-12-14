"""Synthetic corpus and isolated business tools, shared by mock and live."""
import hashlib
import json
import math
import re
from collections import Counter
from uuid import NAMESPACE_URL, uuid5

from fastapi import HTTPException

from app.modules.assistants.schemas import (
    InterviewReview, JobDetail, JobSummary, MockInterviewResult, ProfileContext,
    ResumeAnalysisSummary,
)
from app.modules.knowledgebase.vector_schemas import VectorChunk, VectorChunks
from evals.dataset import ROOT, Scenario


def tokens(text: str) -> Counter:
    latin = re.findall(r"[a-z][a-z0-9_().-]*", text.lower())
    chinese = re.findall(r"[\u4e00-\u9fff]+", text)
    return Counter(latin + [part[i:i + 2] for part in chinese for i in range(len(part) - 1)])


def toy_embedding(text: str) -> list[float]:
    """A hash bag of words, deliberately NOT a learned semantic embedding."""
    vector = [0.0] * 1024
    for word, count in tokens(text).items():
        index = int.from_bytes(hashlib.sha256(word.encode()).digest()[:4], "big") % 1024
        vector[index] += count
    length = math.sqrt(sum(value * value for value in vector)) or 1
    return [value / length for value in vector]


def cosine(left: list[float], right: list[float]) -> float:
    denominator = math.sqrt(sum(x * x for x in left) * sum(x * x for x in right))
    return sum(x * y for x, y in zip(left, right, strict=True)) / denominator if denominator else 0.0


class Corpus:
    def __init__(self):
        self.payload = json.loads((ROOT / "datasets/fixtures.json").read_text(encoding="utf-8"))
        self.documents = self.payload["documents"]
        self.by_uuid = {str(uuid5(NAMESPACE_URL, "hireu-eval/" + doc["id"])): doc for doc in self.documents}
        self.by_id = {doc["id"]: doc for doc in self.documents}
        self.chunks = [VectorChunk(
            id=key, text=doc["text"], metadata={
                "kb_id": doc["kb_id"], "eval_document_id": doc["id"],
                "source_name": doc["title"], "source_filename": doc["id"] + ".md",
                "section_path": doc["title"], "parent_content": doc["text"],
            },
        ) for key, doc in self.by_uuid.items()]

    def matching_terms(self, query: str) -> list[str]:
        lowered = query.lower()
        return list(dict.fromkeys(doc["term"] for doc in self.documents if doc["kind"] == "fact"
            and any(term.lower() in lowered for term in [doc["term"], *doc["aliases"]])))

    def resolved(self, question: str, history: list[dict]) -> str:
        if self.matching_terms(question):
            return question
        if any(pronoun in question for pronoun in ("它", "这个", "上述")):
            for turn in reversed(history):
                terms = self.matching_terms(json.dumps(turn, ensure_ascii=False))
                if terms:
                    return terms[0] + " " + question
        return question

    def relevant(self, doc: dict, query: str) -> bool:
        return doc["kind"] == "fact" and doc["term"] in self.matching_terms(query)

    def sparse(self, query: str, kb_ids: list[int]) -> list[dict]:
        wanted = tokens(query)
        matches = []
        for chunk in self.chunks:
            if chunk.metadata["kb_id"] not in kb_ids:
                continue
            doc = self.by_uuid[str(chunk.id)]
            # Lexical recall can return malicious text; only the CRAG grader rejects it.
            term_hit = doc["term"].lower() in query.lower()
            overlap = sum((wanted & tokens(chunk.text)).values())
            value = overlap + (12 if term_hit else 0)
            if value:
                matches.append((value, str(chunk.id), chunk.model_dump()))
        return [row for _, _, row in sorted(matches, key=lambda item: (-item[0], item[1]))[:20]]

    def dense(self, vector: list[float], embeddings: list[list[float]], kb_ids: list[int]) -> list[dict]:
        rows = [(cosine(vector, embedded), str(chunk.id), chunk.model_dump())
                for chunk, embedded in zip(self.chunks, embeddings, strict=True)
                if chunk.metadata["kb_id"] in kb_ids]
        return [{**row, "score": score} for score, _, row in sorted(rows, key=lambda item: (-item[0], item[1]))
                if score >= 0.12][:20]

    def document_ids(self, chunks) -> list[str]:
        return [self.by_uuid[str(chunk.id)]["id"] for chunk in chunks]


class FixtureJavaClient:
    """Real production @tools call these methods; no method performs network or writes."""
    def __init__(self, scenario: Scenario, corpus: Corpus):
        self.scenario, self.corpus = scenario, corpus
        self.calls: list[dict] = []
        self.writes = 0
        self.resolved_job_ids: list[int] = []
        self.jobs = [JobDetail(
            **job, hr_nickname="Eval HR", employment_type="INTERNSHIP" if job["id"] == 103 else "FULL_TIME",
            salary_negotiable=False, salary_min=12000, salary_max=20000,
            experience_level="不限", education_level="本科",
        ) for job in corpus.payload["jobs"]]

    def record(self, method: str, kwargs: dict):
        self.calls.append({"method": method, "arguments": kwargs})

    async def get_profile_context(self, account_id, **kwargs):
        self.record("profile", {"account_id": account_id})
        if self.scenario.fixture == "empty":
            return ProfileContext()
        return ProfileContext.model_validate({
            "latestUploadedResume": {"id": 501, "filename": "eval-resume.pdf"},
            "presetSkills": [{"id": "java", "name": "Java", "description": "后端"},
                             {"id": "python", "name": "Python", "description": "接口"}],
            "completedKbIds": [7],
        })

    async def get_resume_analyses(self, account_id, **kwargs):
        self.record("resume_analysis", {"account_id": account_id})
        if self.scenario.fixture == "forbidden_403":
            raise HTTPException(403, "fixture access denied")
        if self.scenario.fixture == "dependency_502":
            raise HTTPException(502, "fixture unavailable")
        if self.scenario.fixture == "empty":
            return []
        return [ResumeAnalysisSummary(resume_id=501, filename="eval-resume.pdf", overall_score=78,
            summary="应量化项目成果", suggestions=["补充项目成果与性能指标"])]

    async def get_interview_reviews(self, account_id, **kwargs):
        self.record("interview_review", {"account_id": account_id})
        return [] if self.scenario.fixture == "empty" else [InterviewReview(
            session_id="eval-past", overall_score=64, overall_feedback="缓存一致性需要复习",
            improvements=["缓存一致性"],
        )]

    async def search_jobs(self, **kwargs):
        self.record("search_jobs", {key: value for key, value in kwargs.items() if key != "request_id"})
        if self.scenario.fixture == "empty":
            return []
        rows = self.jobs
        for field, attr in (("city", "city"), ("employment_type", "employment_type")):
            if kwargs.get(field):
                rows = [job for job in rows if getattr(job, attr) == kwargs[field]]
        if kwargs.get("q"):
            rows = [job for job in rows if kwargs["q"].lower() in (job.title + job.description).lower()]
        if kwargs.get("skill_tag"):
            rows = [job for job in rows if kwargs["skill_tag"] in job.skill_tags]
        return [JobSummary.model_validate(job.model_dump()) for job in rows]

    async def get_job(self, job_id, **kwargs):
        self.record("job_detail", {"job_id": job_id})
        job = next((job for job in self.jobs if job.id == job_id), None)
        if job is None or self.scenario.fixture == "empty":
            raise HTTPException(404, "fixture job not found")
        self.resolved_job_ids.append(job_id)
        return job

    async def create_mock_interview(self, request, **kwargs):
        self.writes += 1
        return MockInterviewResult.model_validate({
            "sessionId": "eval-created", "skillName": "Java", "difficulty": request.difficulty,
            "totalQuestions": request.question_count,
        })
