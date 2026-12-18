"""公共组件方法采集；支持同步与 async 方法，保持原有返回值和业务异常。"""
import inspect
from functools import wraps


def observe(client, binding: str, *, project):
    """包装公共方法。project(args, kwargs, result) 返回 capture 的 args/result/context。

    显式投影避免自动序列化 self、数据库会话或整个请求；project 仅提取已有值，不能查库。
    普通投影/采集错误只计数，不改变业务结果。业务抛异常原样传播，本适配器不伪造结果。
    生成器/异步生成器不代表已完成结果，启动时拒绝。COMMITTED 必须另在提交成功后采集。
    """
    if not callable(project) or not binding or not callable(getattr(client, "capture", None)):
        raise ValueError("client, binding and project required")

    def capture(args, kwargs, result):
        """在当前调用上下文中冻结快照；投递模式沿用客户端配置。"""
        try:
            snapshot = project(args, kwargs, result)
            client.capture(binding, **snapshot)
        except Exception:
            client.metrics.increment("captureFailed")
            client.metrics.increment("failed")

    def decorate(fn):
        """保留原方法签名元数据，await 结束后才采集异步结果。"""
        if inspect.isgeneratorfunction(fn) or inspect.isasyncgenfunction(fn):
            raise ValueError("Streaming methods require explicit completed-result capture")
        if inspect.iscoroutinefunction(fn):
            @wraps(fn)
            async def asynchronous(*args, **kwargs):
                result = await fn(*args, **kwargs)
                capture(args, kwargs, result)
                return result
            return asynchronous
        @wraps(fn)
        def synchronous(*args, **kwargs):
            result = fn(*args, **kwargs)
            capture(args, kwargs, result)
            return result
        return synchronous
    return decorate
