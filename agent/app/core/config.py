from asyncio import AbstractEventLoop, SelectorEventLoop
from os import environ

JAVA_INTERNAL_BASE_URL = environ.get("JAVA_INTERNAL_BASE_URL", "http://127.0.0.1:8080")

# Java 与 Python 内部服务令牌：为空表示本地无鉴权；配置后 /internal/v1 路由强制校验 X-Internal-Token。
HIREU_INTERNAL_TOKEN = environ.get("HIREU_INTERNAL_TOKEN", "").strip()
INTERNAL_TOKEN_HEADER = "X-Internal-Token"


def postgres_loop_factory() -> AbstractEventLoop:
    """供 Windows Uvicorn 使用，psycopg 异步连接池要求 Selector 循环。"""
    return SelectorEventLoop()
