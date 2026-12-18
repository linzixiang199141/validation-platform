package evidencerpc

import (
	"context"
	"errors"
	"google.golang.org/grpc"
	reconcile "io.reconcile/validation-sdk-go"
)

// CaptureRoute 定义一个 unary RPC 的采集点；投影仅提取必要字段，不执行比对或查库。
type CaptureRoute struct {
	Binding string                                            // 对应已下载采集配置的 bindingId。
	Project func(request, response any) reconcile.Observation // 将 protobuf 对象投影为 SDK 可处理的 JSON 值。
}

// UnaryCaptureInterceptor 对明确配置的方法在成功返回后采集；业务返回值/error/panic 原样保留。
// FullMethod 例如 /trade.Limit/Check。流式 RPC 不适用；事务提交不由拦截器推断。
func UnaryCaptureInterceptor(client *reconcile.Client, routes map[string]CaptureRoute) (grpc.UnaryServerInterceptor, error) {
	if client == nil {
		return nil, errors.New("capture client required")
	}
	fixed := map[string]CaptureRoute{}
	for method, r := range routes {
		if method == "" || r.Binding == "" || r.Project == nil {
			return nil, errors.New("invalid capture route")
		}
		fixed[method] = r
	}
	return func(ctx context.Context, req any, info *grpc.UnaryServerInfo, handler grpc.UnaryHandler) (any, error) {
		result, err := handler(ctx, req)
		if route, ok := fixed[info.FullMethod]; ok && err == nil {
			func() {
				defer func() {
					if recover() != nil {
						client.RecordCaptureFailure()
					}
				}()
				client.Capture(ctx, route.Binding, route.Project(req, result))
			}()
		}
		return result, err
	}, nil
}
