"""SDK 异常：不包含认证令牌、请求正文或服务端敏感响应。"""

class ConfigurationError(ValueError):
    """启动配置或采集字段不合法；显式 API 抛出，capture 边界转为失败计数。"""

class TransportError(Exception):
    """网络、HTTP 或回执失败。status 为 HTTP 状态，retryable 明确是否可重试。"""

    def __init__(self, message: str, *, status: int | None = None, retryable: bool = False):
        """固定脱敏描述及重试分类，不携带原始请求或服务端响应。"""
        super().__init__(message)
        self.status = status
        self.retryable = retryable
