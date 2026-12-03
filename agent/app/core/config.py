from asyncio import AbstractEventLoop, SelectorEventLoop
from os import environ

JAVA_INTERNAL_BASE_URL = environ.get("JAVA_INTERNAL_BASE_URL", "http://127.0.0.1:8080")


def postgres_loop_factory() -> AbstractEventLoop:
    """供 Windows Uvicorn 使用，psycopg 异步连接池要求 Selector 循环。"""
    return SelectorEventLoop()
