package evidencerpc

import reconcile "io.reconcile/validation-sdk-go"

// NewClient 一次装配 gRPC/Thrift 通道与采集客户端；支持现有 DIRECT/REGISTRY 参数。
// 返回的 Client 拥有通道，关闭时先排空再关闭 RPC；失败时自动回收已创建资源。
func NewClient(configPath, protocol string, connection Options, delivery reconcile.DeliveryOptions) (*reconcile.Client, error) {
	transport, err := New(protocol, connection)
	if err != nil {
		return nil, err
	}
	return reconcile.NewOwnedClient(configPath, transport, delivery)
}
