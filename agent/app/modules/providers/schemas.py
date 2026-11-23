from pydantic import BaseModel


class ProviderTestResult(BaseModel):
    success: bool
    message: str
    model: str
