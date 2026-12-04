import hmac
from os import environ

from fastapi import HTTPException, Request

from app.core.config import INTERNAL_TOKEN_HEADER

# 内部路由统一依赖：/health 等运维探针不注册该依赖，其余 /internal/v1/** 业务路由全部校验。
INTERNAL_PREFIX = "/internal/"


def configured_token() -> str:
    """每次调用读取环境变量，测试可以独立设置而不影响其他用例。"""
    return environ.get("HIREU_INTERNAL_TOKEN", "").strip()


def verify_internal_token(request: Request) -> None:
    """令牌为空时保持本地无配置运行；配置后缺失或不匹配一律返回 403，并使用常量时间比对。"""
    expected = configured_token()
    if not expected:
        return
    provided = request.headers.get(INTERNAL_TOKEN_HEADER)
    if provided is None or not hmac.compare_digest(provided, expected):
        raise HTTPException(status_code=403, detail="内部服务令牌无效")
