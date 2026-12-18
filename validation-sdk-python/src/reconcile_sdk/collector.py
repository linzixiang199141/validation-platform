"""平台 bindings 配置驱动的显式采集；不执行 Java 方法切面或业务校验规则。"""
import math
import re
from pathlib import Path
from .codec import json_bytes, strict_loads, pointer
from .correlation import rule_key, context_key, sampled
from .events import EvidenceEvent, validate_id
from .errors import ConfigurationError
from .publisher import EvidencePublisher

BINDING_FIELDS = {"bindingId", "tenantId", "appId", "sceneId", "planId", "runId", "side", "stage",
                  "correlationMode", "keyPaths", "keyTransforms", "resultPath", "contextPath", "observedAtPath", "sampleRate"}


class Collector:
    """按配置固定当时结果、依据、关联键与事件；capture 隔离普通采集异常。"""
    def __init__(self, bindings: list[dict], publisher: EvidencePublisher):
        """校验并复制采集点，禁止未知字段、重复绑定和不支持的采样/模式。"""
        if not isinstance(bindings, list):
            raise ConfigurationError("bindings must be a list")
        self.publisher = publisher  # 当前应用显式创建的投递器。
        self._bindings = {}  # 冻结的配置副本，不受外部修改影响。
        for original in bindings:
            b = strict_loads(json_bytes(original))
            if not isinstance(b, dict) or set(b) - BINDING_FIELDS:
                raise ConfigurationError("Unknown binding field")
            for key, default in (("runId","default"), ("stage","CALCULATION"), ("correlationMode","CONTEXT"),
                                 ("sampleRate",1), ("resultPath","/result"), ("contextPath","/context")):
                b.setdefault(key,default)
            for key in ("bindingId","appId","sceneId","planId","runId","side","stage"):
                validate_id(b.get(key))
            if b["bindingId"] in self._bindings:
                raise ConfigurationError("Duplicate binding")
            if b["correlationMode"] not in ("RULE","CONTEXT"):
                raise ConfigurationError("Unknown correlation mode")
            if isinstance(b["sampleRate"], bool):
                raise ConfigurationError("Invalid sample rate")
            rate = float(b["sampleRate"])
            if not math.isfinite(rate) or not 0 <= rate <= 1:
                raise ConfigurationError("Invalid sample rate")
            if b["correlationMode"] == "RULE" and not b.get("keyPaths"):
                raise ConfigurationError("RULE requires keyPaths")
            paths, transforms = b.get("keyPaths", {}), b.get("keyTransforms", {})
            if not isinstance(paths, dict) or not isinstance(transforms, dict) or set(transforms) - set(paths):
                raise ConfigurationError("Invalid key mapping")
            if any(not alias or not isinstance(alias, str) for alias in paths):
                raise ConfigurationError("Invalid key alias")
            if any(value not in ("STRING", "DECIMAL") for value in transforms.values()):
                raise ConfigurationError("Unsupported key transform")
            configured_paths = list(paths.values()) + [b["resultPath"], b["contextPath"]]
            if b.get("observedAtPath") is not None:
                configured_paths.append(b["observedAtPath"])
            for path in configured_paths:
                if not isinstance(path, str) or (path != "" and not path.startswith("/")) or re.search(r"~(?![01])", path):
                    raise ConfigurationError("Invalid configured JSON Pointer")
            self._bindings[b["bindingId"]] = b

    @classmethod
    def from_config(cls, path: str | Path, publisher: EvidencePublisher):
        """读取平台 reconcile.json 的 bindings；Java methods/scopes 必须清空，不能误认为 Python 已切面采集。"""
        with Path(path).open("rb") as source:
            raw = source.read(1024 * 1024 + 1)
        if len(raw) > 1024 * 1024:
            raise ConfigurationError("Collection config too large")
        config = strict_loads(raw)
        if not isinstance(config,dict) or not isinstance(config.get("bindings"),list):
            raise ConfigurationError("bindings list required")
        if config.get("methods") or config.get("scopes"):
            raise ConfigurationError("Java methods/scopes are unsupported; use explicit Python capture")
        return cls(config["bindings"], publisher)

    def prepare(self, binding_id: str, *, args: list, result, context: dict | None = None,
                event_id: str | None = None, observed_at: int | None = None,
                error: Exception | None = None) -> EvidenceEvent | None:
        """构造冻结事件；显式 prepare 暴露错误供联调，未采样返回 None。"""
        b = self._bindings.get(binding_id)
        if b is None:
            raise ConfigurationError("Unknown binding")
        if b["sampleRate"] == 0:
            self.publisher.metrics.increment("sampledOut")
            return None
        original = {"args": args, "result": result, "context": {} if context is None else context}
        if b["correlationMode"] == "RULE":
            # 在浮点数被 JSON 解码为 Decimal 前拒绝它，避免错误精度被掩盖。
            for path in b["keyPaths"].values():
                if type(pointer(original, path)) is float:
                    raise ConfigurationError("Floating key requires an exact decimal string")
        root = strict_loads(json_bytes(original))
        key = context_key(b["sceneId"]) if b["correlationMode"] == "CONTEXT" else rule_key(root, b["keyPaths"], b.get("keyTransforms"))
        if not sampled(b["appId"],b["sceneId"],key,float(b["sampleRate"])):
            self.publisher.metrics.increment("sampledOut")
            return None
        if b.get("observedAtPath") is not None:
            observed_at = pointer(root,b["observedAtPath"])
        return EvidenceEvent.create(app_id=b["appId"],scene_id=b["sceneId"],plan_id=b["planId"],run_id=b["runId"],
            side=b["side"],stage=b["stage"],tenant_id=b.get("tenantId"),match_key=key,
            result=pointer(root,b["resultPath"]),evidence=pointer(root,b["contextPath"]),
            event_id=event_id,observed_at=observed_at,
            execution_error=None if error is None else type(error).__module__+"."+type(error).__qualname__)

    def capture(self, binding_id: str, **kwargs) -> bool:
        """业务入口：普通采集/发送失败只返回 false 并计数；原始业务异常仍由业务自行抛出。"""
        try:
            event = self.prepare(binding_id, **kwargs)
            return True if event is None else self.publisher.publish(event)
        except Exception:
            self.publisher.metrics.increment("captureFailed")
            self.publisher.metrics.increment("failed")
            return False
