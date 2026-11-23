from asyncio import timeout

from langchain_openai import ChatOpenAI
from langsmith import tracing_context
from openai import APIStatusError, APITimeoutError, OpenAIError

from app.modules.providers.schemas import ProviderTestResult


async def test_chat(model: ChatOpenAI, model_name: str, timeout_seconds: float) -> ProviderTestResult:
    try:
        with tracing_context(enabled=False):
            async with timeout(timeout_seconds):
                reply = await model.ainvoke("Reply OK", extra_body={"max_tokens": 16})
        if reply.text.strip():
            return ProviderTestResult(success=True, message="文字模型连接成功", model=model_name)
        message = "接口响应缺少文字内容"
    except (TimeoutError, APITimeoutError):
        message = "文字模型连接超时"
    except APIStatusError as error:
        message = f"连接失败（HTTP {error.status_code}）"
    except (OpenAIError, ValueError):
        message = "连接失败，请检查地址、API Key 和模型权限"
    return ProviderTestResult(success=False, message=message, model=model_name)
