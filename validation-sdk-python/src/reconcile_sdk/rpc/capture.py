"""同步 grpc.Server 的 unary 方法采集；按需导入 grpc，不影响纯 HTTP SDK。"""
from dataclasses import dataclass
import grpc


@dataclass(frozen=True)
class RpcRoute:
    """单个完整 RPC 方法的绑定与最小字段投影。"""
    binding: str  # 平台 bindingId。
    project: object  # callable(request, response) -> capture 参数字典；不能查库。


class UnaryCaptureInterceptor(grpc.ServerInterceptor):
    """仅同步 unary-unary；业务异常和返回对象不变。grpc.aio/streaming 不在本适配器范围。"""
    def __init__(self, client, routes):
        """复制精确方法路由，未配置方法不拦截。"""
        self.client = client  # 应用共享的采集客户端。
        self.routes = dict(routes)  # /package.Service/Method 到 RpcRoute。
        for method, route in self.routes.items():
            if not method.startswith("/") or not route.binding or not callable(route.project):
                raise ValueError("Invalid RPC capture route")

    def intercept_service(self, continuation, handler_call_details):
        """保持原请求反序列化、响应序列化函数；只在 handler 成功完成后投影。"""
        handler = continuation(handler_call_details)
        route = self.routes.get(handler_call_details.method)
        if handler is None or route is None:
            return handler
        if handler.request_streaming or handler.response_streaming:
            self.client.metrics.increment("adapterSkipped")
            return handler

        def invoke(request, context):
            """业务异常继续由 gRPC 处理，采集异常只计数。"""
            response = handler.unary_unary(request, context)
            if context.code() not in (None, grpc.StatusCode.OK):
                self.client.metrics.increment("adapterSkipped")
                return response
            try:
                self.client.capture(route.binding, **route.project(request, response))
            except Exception:
                self.client.metrics.increment("captureFailed")
                self.client.metrics.increment("failed")
            return response
        return grpc.unary_unary_rpc_method_handler(invoke, request_deserializer=handler.request_deserializer,
                                                   response_serializer=handler.response_serializer)
