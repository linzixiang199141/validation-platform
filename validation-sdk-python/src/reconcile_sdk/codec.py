"""严格 JSON 与跨语言关联键编码；不改变服务端既有 Java 摘要算法。"""
import hashlib
import json
import math
import re
from decimal import Decimal, InvalidOperation
from typing import Any
from .errors import ConfigurationError

MAX_BYTES = 1024 * 1024  # 单个事件的 SDK 上限，与平台 1 MiB 校验对齐。
MAX_NODES = 10000  # 快照最大节点数，避免采集巨大对象阻塞业务线程。
MAX_DEPTH = 64  # SDK 快照深度限制。


def strict_loads(raw: str | bytes) -> Any:
    """拒绝重复键、NaN/Infinity 和非法编码；小数解析为 Decimal 避免精度损失。"""
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ConfigurationError("Duplicate JSON field")
            result[key] = value
        return result
    def invalid(value):
        raise ConfigurationError("Non-finite JSON number")
    try:
        if isinstance(raw, bytes):
            raw = raw.decode("utf-8")
        return json.loads(raw, object_pairs_hook=pairs, parse_float=Decimal, parse_constant=invalid)
    except (ValueError, UnicodeError, RecursionError) as error:
        raise ConfigurationError("Invalid JSON") from None


def decimal_text(value: str | int | Decimal) -> str:
    """等价于 BigDecimal.stripTrailingZeros().toPlainString；不使用会舍入的 normalize。"""
    text = str(value)
    if len(text) > 4096 or not re.fullmatch(r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?", text):
        raise ConfigurationError("DECIMAL requires a finite decimal string or integer")
    try:
        number = Decimal(text)
        if not number.is_finite() or abs(number.as_tuple().exponent) > 4096 or len(number.as_tuple().digits) > 4096:
            raise ConfigurationError("Decimal exceeds portable limits")
        plain = format(number, "f")
        if "." in plain:
            plain = plain.rstrip("0").rstrip(".")
        return "0" if number == 0 else plain
    except InvalidOperation:
        raise ConfigurationError("Invalid decimal") from None


def _quote(value: str) -> str:
    """匹配 Jackson 默认字符串转义：UTF-8 原文、控制字符的大写十六进制转义。"""
    value.encode("utf-8")  # 拒绝孤立 surrogate；不隐式做 Unicode 归一化。
    escapes = {'"': '\\"', '\\': '\\\\', '\b': '\\b', '\f': '\\f', '\n': '\\n', '\r': '\\r', '\t': '\\t'}
    return '"' + ''.join(escapes.get(c, "\\u%04X" % ord(c) if ord(c) < 32 else c) for c in value) + '"'


def json_bytes(value: Any, *, canonical: bool = False, max_bytes: int = MAX_BYTES) -> bytes:
    """有界序列化并冻结快照；canonical 按 Java UTF-16 字段顺序排序，数组保序。"""
    chunks = []
    size = 0
    count = 0
    active = set()
    def emit(text):
        nonlocal size
        raw = text.encode("utf-8")
        size += len(raw)
        if size > max_bytes:
            raise ConfigurationError("JSON snapshot exceeds byte limit")
        chunks.append(raw)
    def visit(item, depth):
        nonlocal count
        count += 1
        if count > MAX_NODES or depth > MAX_DEPTH:
            raise ConfigurationError("JSON snapshot exceeds structure limit")
        if item is None:
            emit("null")
        elif type(item) is bool:
            emit("true" if item else "false")
        elif type(item) is int:
            if item.bit_length() > 14000:
                raise ConfigurationError("Integer exceeds limit")
            emit(str(item))
        elif isinstance(item, Decimal):
            emit(decimal_text(item))
        elif type(item) is float:
            if not math.isfinite(item):
                raise ConfigurationError("Non-finite number")
            emit(json.dumps(item, allow_nan=False))
        elif isinstance(item, str):
            if len(item) > max_bytes:
                raise ConfigurationError("String exceeds limit")
            emit(_quote(item))
        elif isinstance(item, (dict, list, tuple)):
            if id(item) in active:
                raise ConfigurationError("Cyclic snapshot")
            active.add(id(item))
            if isinstance(item, dict):
                if any(not isinstance(k, str) or len(k) > max_bytes for k in item):
                    raise ConfigurationError("JSON object keys must be strings")
                keys = sorted(item, key=lambda k: k.encode("utf-16-be")) if canonical else item
                emit("{")
                for index, key in enumerate(keys):
                    if index:
                        emit(",")
                    emit(_quote(key)); emit(":"); visit(item[key], depth + 1)
                emit("}")
            else:
                emit("[")
                for index, child in enumerate(item):
                    if index:
                        emit(",")
                    visit(child, depth + 1)
                emit("]")
            active.remove(id(item))
        else:
            raise ConfigurationError("Only explicit JSON-compatible snapshots are accepted")
    try:
        visit(value, 0)
    except (UnicodeError, RecursionError, ValueError) as error:
        if isinstance(error, ConfigurationError):
            raise
        raise ConfigurationError("Invalid JSON snapshot") from None
    return b"".join(chunks)


def digest(value: Any) -> str:
    """规范化 UTF-8 JSON 的 SHA-256 小写十六进制；关联键仅使用受支持的标量类型。"""
    return hashlib.sha256(json_bytes(value, canonical=True)).hexdigest()


def pointer(root: Any, path: str) -> Any:
    """按 JSON Pointer 取值，支持嵌套、数组及 ~0/~1；缺字段与显式 null 区分。"""
    if path == "":
        return root
    if not isinstance(path, str) or not path.startswith("/"):
        raise ConfigurationError("JSON Pointer must be empty or start with /")
    current = root
    for token in path[1:].split("/"):
        if re.search(r"~(?![01])", token):
            raise ConfigurationError("Invalid JSON Pointer escape")
        token = token.replace("~1", "/").replace("~0", "~")
        if isinstance(current, dict) and token in current:
            current = current[token]
        elif isinstance(current, (list, tuple)) and re.fullmatch(r"0|[1-9][0-9]*", token) and len(token) < 10 and int(token) < len(current):
            current = current[int(token)]
        else:
            raise ConfigurationError("Capture path missing")
    return current
