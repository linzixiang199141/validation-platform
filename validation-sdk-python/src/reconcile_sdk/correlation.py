"""字段取键及 ContextVar 关联；不拦截宿主 RPC，不把 traceId 自动当作业务键。"""
from contextlib import contextmanager
from contextvars import ContextVar
from decimal import Decimal
from .codec import digest, pointer, decimal_text
from .errors import ConfigurationError

_scope = ContextVar("reconcile_scope", default=None)  # 当前异步上下文的场景与业务关联键。


def rule_key(snapshot: dict, paths: dict[str, str], transforms: dict[str, str] | None = None) -> str:
    """按共同字段名计算关联键；浮点数禁止直接入键，应传精确字符串并使用 DECIMAL。"""
    if not paths:
        raise ConfigurationError("keyPaths required")
    transforms = transforms or {}
    if set(transforms) - set(paths):
        raise ConfigurationError("Transform has no matching keyPath")
    key = {}
    for alias, path in paths.items():
        value = pointer(snapshot, path)
        if value is None or isinstance(value, (dict, list, tuple)) or value == "":
            raise ConfigurationError("Nonempty scalar key required")
        transform = transforms.get(alias)
        if type(value) is float:
            raise ConfigurationError("Floating key requires an exact decimal string")
        if transform == "DECIMAL":
            if type(value) not in (str, int, Decimal):
                raise ConfigurationError("DECIMAL requires string, integer or Decimal")
            key[alias] = decimal_text(value)
        elif transform == "STRING":
            if type(value) not in (str, bool, int):
                raise ConfigurationError("STRING decimal keys must be supplied as strings")
            key[alias] = "true" if value is True else "false" if value is False else str(value)
        elif transform is None and type(value) in (str, bool, int):
            key[alias] = value
        else:
            raise ConfigurationError("Unsupported portable key type or transform")
    return digest(key)


def sampled(app_id: str, scene_id: str, match_key: str, rate: float) -> bool:
    """与 Java Collector 相同的前八位摘要分桶；双边相同键与比例得到相同结论。"""
    return int(digest([app_id, scene_id, match_key])[:8], 16) / 4294967296.0 < rate


@contextmanager
def correlation_scope(scene_id: str, match_key: str):
    """显式建立/恢复场景上下文；asyncio 可继承，新线程需宿主 copy_context 后运行。"""
    if not scene_id or not match_key or len(match_key.encode("utf-16-le")) // 2 > 512:
        raise ConfigurationError("Invalid correlation context")
    token = _scope.set((scene_id, match_key))
    try:
        yield
    finally:
        _scope.reset(token)


def context_key(scene_id: str) -> str:
    """读取匹配场景的关联键；缺失时拒绝采集，绝不生成无法与另一侧关联的随机键。"""
    current = _scope.get()
    if current is None or current[0] != scene_id:
        raise ConfigurationError("Missing matching correlation scope")
    return current[1]
