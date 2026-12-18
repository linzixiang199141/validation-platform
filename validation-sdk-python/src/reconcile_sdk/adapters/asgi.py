"""ASGI JSON 接口采集：精确路由白名单、有界旁观缓冲，不提前读取或改写请求/响应。"""
from dataclasses import dataclass
from ..codec import strict_loads


@dataclass(frozen=True)
class HttpRoute:
    """一个明确允许采集的接口；binding 对应平台配置，状态码表示可采集的实际返回。"""
    method: str  # 大写 HTTP 方法。
    path: str  # 精确 URL path，不含 query；不支持通配符以免无意采集其他接口。
    binding: str  # 当前采集点，在 reconcile.json 中定义。
    statuses: tuple[int, ...] = (200,)  # 仅采集配置允许且完整送出的 JSON 响应。


class _Buffer:
    """独立请求/响应缓冲，超限释放已有数据，绝不上传截断正文。"""
    def __init__(self, limit):
        self.limit = limit  # 单侧最大字节数。
        self.data = bytearray()  # 仅保存已经经过业务读写的数据。
        self.overflow = False  # 超限后不再复制。

    def add(self, data):
        """在分块复制前检查上限。"""
        if self.overflow:
            return
        if len(data) > self.limit - len(self.data):
            self.overflow = True
            self.data.clear()
        else:
            self.data.extend(data)


def _json_headers(headers):
    """只接受未压缩 JSON，不采集认证头、Cookie 或其他请求头。"""
    values = {k.lower(): v.lower() for k, v in headers}
    content = values.get(b"content-type", b"").split(b";", 1)[0].strip()
    return (content == b"application/json" or content.endswith(b"+json")) and values.get(b"content-encoding", b"identity") == b"identity"


class CaptureASGI:
    """套在 FastAPI/Starlette 等 ASGI 应用外；WebSocket、SSE、下载、未命中接口直接透传。

    args[0] 为请求 JSON，result 为响应 JSON，context.http.status 为 HTTP 状态。
    默认只采集完整、允许状态的 JSON；不推断事务提交。需使用 ASYNC+DROP_AND_COUNT
    避免同步网络发送阻塞事件循环；该要求不会偷偷改写客户端投递配置。
    """
    def __init__(self, app, client, routes, *, max_body_bytes=65536):
        """固定路由配置；错误配置启动即失败，保护每请求内存上限。"""
        if not 1 <= max_body_bytes <= 1048576:
            raise ValueError("max_body_bytes must be in [1, 1048576]")
        self.app = app  # 原 ASGI 应用，业务异常与取消原样传播。
        self.client = client  # 共享客户端，不为每个请求创建线程池。
        self.limit = max_body_bytes  # 每一侧的缓冲字节上限。
        self.routes = {}  # (method,path) 到固定采集点。
        for route in routes:
            key = (route.method, route.path)
            if key in self.routes or not route.method.isupper() or not route.path.startswith("/") or not route.binding or not route.statuses or any(type(code) is not int or not 100 <= code <= 599 for code in route.statuses):
                raise ValueError("Invalid or duplicate capture route")
            self.routes[key] = HttpRoute(route.method, route.path, route.binding, tuple(route.statuses))

    async def __call__(self, scope, receive, send):
        """只旁观下游实际读取/写出的数据，所有网络操作仍调用原 ASGI 方法。"""
        route = self.routes.get((scope.get("method"), scope.get("path"))) if scope["type"] == "http" else None
        if route is None or not _json_headers(scope.get("headers", [])):
            return await self.app(scope, receive, send)
        request, response = _Buffer(self.limit), _Buffer(self.limit)
        state = {"request_done": False, "response_done": False, "json": False, "status": 0, "disconnected": False}

        async def observed_receive():
            """业务调用 receive 时才读取；不额外消费请求流。"""
            message = await receive()
            if message["type"] == "http.request":
                request.add(message.get("body", b""))
                state["request_done"] = not message.get("more_body", False)
            elif message["type"] == "http.disconnect":
                state["disconnected"] = True
            return message

        async def observed_send(message):
            """先发送原消息，发送成功才记录，避免把未送出的内容当成结果。"""
            await send(message)
            if message["type"] == "http.response.start":
                state["status"] = message["status"]
                state["json"] = _json_headers(message.get("headers", []))
            elif message["type"] == "http.response.body":
                response.add(message.get("body", b""))
                state["response_done"] = not message.get("more_body", False)

        await self.app(scope, observed_receive, observed_send)
        if state["status"] not in route.statuses or not state["json"]:
            self.client.metrics.increment("adapterSkipped")
            return
        if request.overflow or response.overflow or not state["request_done"] or not state["response_done"] or state["disconnected"]:
            self.client.metrics.increment("adapterRejected")
            return
        try:
            self.client.capture(route.binding, args=[strict_loads(bytes(request.data))],
                                result=strict_loads(bytes(response.data)),
                                context={"http": {"status": state["status"]}})
        except Exception:
            self.client.metrics.increment("captureFailed")
            self.client.metrics.increment("failed")
