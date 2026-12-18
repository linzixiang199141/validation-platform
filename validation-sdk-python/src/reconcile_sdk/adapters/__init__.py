"""可选采集适配器；只获取实际结果，继续由客户端负责投递、平台负责比对。"""
from .method import observe
from .asgi import CaptureASGI, HttpRoute

__all__ = ["observe", "CaptureASGI", "HttpRoute"]
