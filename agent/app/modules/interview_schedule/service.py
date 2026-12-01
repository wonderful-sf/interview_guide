from pathlib import Path

from fastapi import Request

from app.core.generation import GenerationRequest, structured_result
from app.modules.interview_schedule.schemas import InviteInput, ParsedInvite

PROMPTS = Path(__file__).with_name("prompts")
SYSTEM = (PROMPTS / "interview-invite-system.st").read_text(encoding="utf-8")
USER = (PROMPTS / "interview-invite-user.st").read_text(encoding="utf-8")


async def parse_invite(request: Request, options: GenerationRequest[InviteInput]) -> ParsedInvite:
    invite = options.input
    user = USER.format(referenceDate=invite.reference_date.isoformat(), inviteText=invite.invite_text)
    return await structured_result(request, options, SYSTEM, user, ParsedInvite)
