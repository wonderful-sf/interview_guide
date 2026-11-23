from fastapi import APIRouter, Request

from app.core.generation import GenerationRequest
from app.modules.interview_schedule.schemas import InviteInput, ParsedInvite
from app.modules.interview_schedule.service import parse_invite

router = APIRouter(prefix="/internal/v1/ai")


@router.post("/interview-invite")
async def invite(options: GenerationRequest[InviteInput], request: Request) -> ParsedInvite:
    return await parse_invite(request, options)
