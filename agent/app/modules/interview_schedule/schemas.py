from datetime import date

from pydantic import BaseModel, Field

from app.core.model_client import NonBlank


class InviteInput(BaseModel):
    reference_date: date = Field(alias="referenceDate")
    invite_text: NonBlank = Field(alias="inviteText")


class ParsedInvite(BaseModel):
    companyName: str | None = None
    position: str | None = None
    interviewTime: str | None = None
    interviewType: str | None = None
    meetingLink: str | None = None
    roundNumber: str | int | None = None
    interviewer: str | None = None
    notes: str | None = None
