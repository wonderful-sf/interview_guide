"""PII redaction and small output validation helpers shared by assistant nodes."""

import re
from dataclasses import dataclass, field
from typing import Any

_PATTERNS = {
    "PHONE": re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)"),
    "EMAIL": re.compile(r"(?i)(?<![A-Z0-9._%+-])[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}(?![A-Z0-9._%+-])"),
    "IDCARD": re.compile(r"(?i)(?<![0-9A-Z])[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9X](?![0-9A-Z])"),
    "WECHAT": re.compile(r"(?i)(?:微信(?:号)?|wechat)\s*[:：]?\s*([a-z][-_a-z0-9]{5,19})"),
}

@dataclass
class RedactedText:
    text: str
    secrets: dict[str, str] = field(default_factory=dict, repr=False)

    def restore(self, text: str) -> str:
        for token, value in self.secrets.items():
            text = text.replace(token, value)
        return text


def redact_pii(text: str) -> RedactedText:
    secrets: dict[str, str] = {}
    original = text
    for kind, pattern in _PATTERNS.items():
        def replace(match: re.Match[str], category: str = kind) -> str:
            value = match.group(1) if category == "WECHAT" else match.group(0)
            number = 1
            token = f"[{category}_{number}]"
            while token in original or token in secrets:
                number += 1
                token = f"[{category}_{number}]"
            secrets[token] = value
            return match.group(0).replace(value, token)
        text = pattern.sub(replace, text)
    return RedactedText(text, secrets)


def safe_restore(text: str, redacted: RedactedText, *, allow: bool = False) -> str:
    return redacted.restore(text) if allow else text


def filter_entity_ids(text: str, allowed_ids: set[int | str]) -> str:
    allowed = {str(item) for item in allowed_ids}
    return re.sub(r"(?<![\w])(?:candidate|job|resume|account)[_-]?id\s*[:=]?\s*(\d+)(?!\w)",
                  lambda match: match.group(0) if match.group(1) in allowed else "", text, flags=re.I)


def validate_citations(text: str, source_count: int | set[int]) -> str:
    valid = set(range(1, source_count + 1)) if isinstance(source_count, int) else source_count
    return re.sub(r"\[S(\d+)\]",
                  lambda match: match.group(0) if int(match.group(1)) in valid else "", text)


def redact_value(value: Any) -> Any:
    from langchain_core.messages import BaseMessage
    from pydantic import BaseModel
    if isinstance(value, BaseMessage):
        updates = {"content": redact_value(value.content),
                   "additional_kwargs": redact_value(value.additional_kwargs)}
        for field_name in ("tool_calls", "invalid_tool_calls", "artifact"):
            if hasattr(value, field_name):
                updates[field_name] = redact_value(getattr(value, field_name))
        return value.model_copy(update=updates)
    if isinstance(value, BaseModel):
        return redact_value(value.model_dump())
    if isinstance(value, str):
        return redact_pii(value).text
    if isinstance(value, list):
        return [redact_value(item) for item in value]
    if isinstance(value, tuple):
        return tuple(redact_value(item) for item in value)
    if isinstance(value, dict):
        return {key: redact_value(item) for key, item in value.items()}
    return value
