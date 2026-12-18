"""不可变采集事件与回执；事件冻结后重试复用原始字节和 eventId。"""
from dataclasses import dataclass, field
import re
import time
import uuid
from typing import Any
from .codec import json_bytes, strict_loads
from .errors import ConfigurationError

ID_PATTERN = re.compile(r"[A-Za-z0-9_.:-]{1,128}")  # 与 Java Json.id 的字符及长度约束一致。
FIELDS = {"eventId", "appId", "sceneId", "planId", "runId", "matchKey", "side", "stage", "observedAt", "input", "result", "evidence", "executionError", "tenantId"}


def validate_id(value: str) -> None:
    """检查平台标识字段，避免错误配置直到第一次上报才暴露。"""
    if not isinstance(value, str) or not ID_PATTERN.fullmatch(value):
        raise ConfigurationError("Invalid identifier")


@dataclass(frozen=True, init=False)
class EvidenceEvent:
    """单侧事件。内部只保存不可变 JSON 字节，不持有调用方可变业务对象。"""
    _body: bytes = field(repr=False)  # 已冻结的 EvidenceEvent JSON，不在 repr 输出业务数据。

    def __init__(self, payload: dict[str, Any]):
        """校验显式事件字段；只为 stage/input/evidence/executionError 补充已有协议默认值。"""
        data = dict(payload)
        if set(data) - FIELDS:
            raise ConfigurationError("Unknown evidence field")
        data.setdefault("stage", "CALCULATION")
        data.setdefault("input", {})
        data.setdefault("evidence", {})
        data.setdefault("executionError", None)
        for key in ("eventId", "appId", "sceneId", "planId", "runId", "side", "stage"):
            validate_id(data.get(key))
        key = data.get("matchKey")
        if not isinstance(key, str) or not key or len(key.encode("utf-16-le")) // 2 > 512:
            raise ConfigurationError("Invalid matchKey")
        observed = data.get("observedAt")
        if type(observed) is not int or not 0 < observed <= 9223372036854775807:
            raise ConfigurationError("observedAt must be a positive int64 Unix millisecond value")
        if "result" not in data:
            raise ConfigurationError("result must be explicitly captured")
        for name in ("executionError", "tenantId"):
            if data.get(name) is not None and not isinstance(data[name], str):
                raise ConfigurationError("Optional text field has wrong type")
        object.__setattr__(self, "_body", json_bytes(data))

    @property
    def body(self) -> bytes:
        """取得固定请求字节；每次重试使用相同内容。"""
        return self._body

    def to_dict(self) -> dict:
        """返回独立副本供联调/审计，不允许调用方修改内部快照。"""
        return strict_loads(self._body)

    @classmethod
    def create(cls, *, app_id: str, scene_id: str, plan_id: str, run_id: str, side: str,
               match_key: str, result: Any, evidence: Any = None, input: Any = None,
               event_id: str | None = None, observed_at: int | None = None,
               stage: str = "CALCULATION", execution_error: str | None = None,
               tenant_id: str | None = None):
        """创建一次观测；首次可自动生成事件 ID/时间，消息重放需传原始 ID/时间或重用事件。"""
        data = dict(appId=app_id, sceneId=scene_id, planId=plan_id, runId=run_id,
                    side=side, matchKey=match_key, stage=stage, result=result,
                    evidence={} if evidence is None else evidence, input={} if input is None else input,
                    eventId=str(uuid.uuid4()) if event_id is None else event_id,
                    observedAt=time.time_ns() // 1000000 if observed_at is None else observed_at,
                    executionError=execution_error)
        if tenant_id is not None:
            data["tenantId"] = tenant_id
        return cls(data)


@dataclass(frozen=True)
class Receipt:
    """平台接收回执；id 是 caseId，ACCEPTED/DUPLICATE 不代表规则通过。"""
    id: str  # 平台生成的实例标识。
    status: str  # 仅接受明确的平台确认状态。
