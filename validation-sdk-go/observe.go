package reconcile

import "context"

// Observe 在公共组件统一执行和采集；invoke 只运行一次，返回值/error/panic 保持原语义。
// project 只能投影已经获得的结果和输入，不能重新查库计算预期值；投影 panic 被隔离。
// 事务内成功返回不能当成 COMMITTED，提交结果应在实际提交成功后单独 Capture。
func Observe[T any](ctx context.Context, client *Client, binding string,
	invoke func() (T, error), project func(T) Observation) (T, error) {
	result, err := invoke()
	if err == nil {
		func() {
			defer func() {
				if recover() != nil {
					client.RecordCaptureFailure()
				}
			}()
			client.Capture(ctx, binding, project(result))
		}()
	}
	return result, err
}
