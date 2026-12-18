"""可选 RPC 通道入口。选择未实现协议/注册中心时失败，不静默变成 HTTP。"""
from .grpc_transport import GrpcEvidenceTransport
from .thrift_transport import ThriftEvidenceTransport
from ..errors import ConfigurationError

_TRANSPORTS = {"GRPC": GrpcEvidenceTransport, "THRIFT": ThriftEvidenceTransport}


def create_rpc_transport(protocol: str, *, mode: str = "DIRECT", discovery=None, **options):
    """DIRECT保留原入口；REGISTRY使用统一目录且禁止混入直连地址。"""
    constructor = _TRANSPORTS.get(protocol)
    if constructor is None:
        raise ConfigurationError("Requested RPC protocol is unavailable")
    if mode == "REGISTRY":
        return RegistryEvidenceTransport(protocol, discovery, constructor, options)
    if mode != "DIRECT" or discovery is not None:
        raise ConfigurationError("Invalid discovery mode or DIRECT registry conflict")
    return constructor(**options)

from .discovery import DiscoveryOptions, RegistryEvidenceTransport
__all__ = ["GrpcEvidenceTransport", "ThriftEvidenceTransport", "create_rpc_transport", "DiscoveryOptions", "RegistryEvidenceTransport"]
