import base64
import hashlib
import os
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from app.common.error_logging import log


class EncryptionError(RuntimeError):
    pass


def _master_key(create: bool) -> bytes:
    configured = os.environ.get("APP_AI_CONFIG_ENCRYPTION_KEY", "")
    if configured.strip():
        return hashlib.sha256(configured.encode("utf-8")).digest()

    project = Path(__file__).resolve().parents[4]
    path = project / (os.environ.get("APP_AI_CONFIG_ENCRYPTION_KEY_FILE") or "app/storage/provider-encryption.key")
    try:
        if create and not path.exists():
            path.parent.mkdir(parents=True, exist_ok=True)
            try:
                descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            except FileExistsError:
                pass
            else:
                with os.fdopen(descriptor, "wb") as file:
                    file.write(os.urandom(32))
        key = path.read_bytes()
        if len(key) != 32:
            raise EncryptionError("模型加密密钥长度无效")
        return key
    except OSError as error:
        log.exception("模型凭据处理失败")
        raise EncryptionError("无法读取模型加密密钥") from error


def encrypt(value: str, *, create_key: bool) -> tuple[str, str]:
    nonce = os.urandom(12)
    ciphertext = AESGCM(_master_key(create_key)).encrypt(nonce, value.encode("utf-8"), None)
    return base64.b64encode(nonce).decode("ascii"), base64.b64encode(ciphertext).decode("ascii")


def decrypt(nonce: str, ciphertext: str) -> str:
    try:
        return AESGCM(_master_key(False)).decrypt(
            base64.b64decode(nonce, validate=True), base64.b64decode(ciphertext, validate=True), None
        ).decode("utf-8")
    except (InvalidTag, ValueError) as error:
        log.exception("模型凭据处理失败")
        raise EncryptionError("无法解密模型密钥") from error
