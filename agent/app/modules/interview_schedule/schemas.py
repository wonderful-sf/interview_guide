import re
from datetime import date
from typing import Annotated, Literal

from pydantic import BaseModel, Field, NaiveDatetime, field_validator

from app.core.model_client import NonBlank


class InviteInput(BaseModel):
    reference_date: date = Field(alias="referenceDate")
    invite_text: NonBlank = Field(alias="inviteText")


class ParsedInvite(BaseModel):
    companyName: NonBlank
    position: NonBlank
    interviewTime: NaiveDatetime
    interviewType: Literal["ONSITE", "VIDEO", "PHONE"] | None = None
    meetingLink: str | None = None
    roundNumber: Annotated[int, Field(strict=True, ge=1, le=10)] | None = None
    interviewer: str | None = None
    notes: str | None = None

    @field_validator("interviewTime", mode="before")
    @classmethod
    def validate_local_time_format(cls, value: object) -> str:
        if not isinstance(value, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?", value):
            raise ValueError("Expected a local ISO 8601 date and time")
        return value
