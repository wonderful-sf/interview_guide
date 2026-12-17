from asyncio import timeout
from math import isfinite

from langchain_openai import ChatOpenAI, OpenAIEmbeddings
from openai import APIStatusError, APITimeoutError, OpenAIError

from app.common.error_logging import log
from app.modules.providers.schemas import ProviderTestResult

CHAT_TEST_MAX_TOKENS = 256


async def test_chat(model: ChatOpenAI, model_name: str, timeout_seconds: float) -> ProviderTestResult:
    try:
        async with timeout(timeout_seconds):
            # 推理模型可能会先消耗部分预算，再生成可见文本。
            reply = await model.ainvoke("Reply OK", extra_body={"max_tokens": CHAT_TEST_MAX_TOKENS})
        if reply.text.strip():
            return ProviderTestResult(success=True, message="文字模型连接成功", model=model_name)
        message = "接口响应缺少文字内容"
    except (TimeoutError, APITimeoutError):
        log.exception("文字模型连接测试超时")
        message = "文字模型连接超时"
    except APIStatusError as error:
        log.exception("文字模型连接测试失败")
        message = f"连接失败（HTTP {error.status_code}）"
    except (OpenAIError, ValueError):
        log.exception("文字模型连接测试失败")
        message = "连接失败，请检查地址、API Key 和模型权限"
    return ProviderTestResult(success=False, message=message, model=model_name)


async def test_embedding(model: OpenAIEmbeddings, timeout_seconds: float) -> ProviderTestResult:
    try:
        async with timeout(timeout_seconds):
            vectors = await model.aembed_documents(["HireU"])
        if len(vectors) == 1 and len(vectors[0]) == model.dimensions and all(map(isfinite, vectors[0])):
            return ProviderTestResult(success=True, message="向量模型连接成功", model=model.model)
        message = "接口未返回有效的 1024 维向量"
    except (TimeoutError, APITimeoutError):
        log.exception("向量模型连接测试超时")
        message = "向量模型连接超时"
    except APIStatusError as error:
        log.exception("向量模型连接测试失败")
        message = f"连接失败（HTTP {error.status_code}）"
    except (OpenAIError, ValueError):
        log.exception("向量模型连接测试失败")
        message = "连接失败，请检查地址、API Key 和模型权限"
    return ProviderTestResult(success=False, message=message, model=model.model)
