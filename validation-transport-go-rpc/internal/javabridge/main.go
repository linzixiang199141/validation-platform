// javabridge 仅用于跨语言验收：由 Java 创建隔离平台后调用，不是对外业务接入接口。
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	reconcile "io.reconcile/validation-sdk-go"
	rpc "io.reconcile/validation-transport-go-rpc"
	"os"
	"path/filepath"
	"time"
)

// job 携带临时联调参数；认证信息通过临时文件传入，不放命令行。
type job struct {
	RegistryType    string              // 可选注册中心类型。
	RegistryAddress string              // 隔离测试注册服务。
	Protocol        string              // 明确选择 GRPC 或 THRIFT。
	Host            string              // 本机测试入口。
	Port            int                 // 随机端口。
	Principal       string              // 可信应用身份。
	Secret          string              // 临时 RPC 密钥。
	URL             string              // 随机本机平台地址。
	Token           string              // 一次测试的应用令牌。
	Bindings        []reconcile.Binding // 与平台对齐的采集点。
	Tasks           []struct {
		Name      string // match/diff/reverse，用于与 Java 侧断言对应。
		Binding   string // 本次选择的采集点。
		EventID   string // 固定事件身份。
		Args      any    // 限额规则请求字段。
		Result    any    // 本次真实结果。
		Context   any    // 原始观测时间等依据。
		Duplicate bool   // 是否验证重复与冲突。
	}
}

// run 使用真正 Go Collector 和 RPC 通道，结果只包含回执和关联键。
func run(input, output string) error {
	raw, e := os.ReadFile(input)
	if e != nil {
		return errors.New("bridge input unavailable")
	}
	var j job
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber()
	if e = d.Decode(&j); e != nil {
		return errors.New("bridge input invalid")
	}
	options := rpc.Options{Host: j.Host, Port: j.Port, Principal: j.Principal, Secret: j.Secret, Timeout: 3 * time.Second, Plaintext: true}
	if j.RegistryType != "" {
		options.Host = ""
		options.Port = 0
		options.DiscoveryMode = "REGISTRY"
		options.Discovery = &rpc.DiscoveryOptions{Type: j.RegistryType, ServerAddress: j.RegistryAddress}
	}

	// 先通过新门面提交，后续原始协议重复事件必须返回DUPLICATE。
	directory, e := os.MkdirTemp("", "reconcile-facade-")
	if e != nil {
		return e
	}
	defer os.RemoveAll(directory)
	config := filepath.Join(directory, "reconcile.json")
	data, e := json.Marshal(map[string]any{"bindings": j.Bindings})
	if e != nil {
		return e
	}
	if e = os.WriteFile(config, data, 0600); e != nil {
		return e
	}
	client, e := rpc.NewClient(config, j.Protocol, options, reconcile.DeliveryOptions{Mode: reconcile.Sync})
	if e != nil {
		return e
	}
	facadeErr := func() error {
		defer client.Close(context.Background())
		for _, task := range j.Tasks {
			if !client.Capture(context.Background(), task.Binding, reconcile.Observation{
				Args: []any{task.Args}, Result: task.Result, Context: task.Context, EventID: task.EventID,
			}) {
				return errors.New("facade capture failed")
			}
		}
		if client.Metrics().Delivered != uint64(len(j.Tasks)) {
			return errors.New("facade receipt mismatch")
		}
		return nil
	}()
	if facadeErr != nil {
		return facadeErr
	}
	tr, e := rpc.New(j.Protocol, options)
	if e != nil {
		return e
	}
	defer tr.Close()
	p, e := reconcile.NewPublisher(tr, reconcile.DeliveryOptions{Mode: reconcile.Sync})
	if e != nil {
		return e
	}
	defer func() {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		p.Close(ctx)
	}()
	c, e := reconcile.NewCollector(j.Bindings, p)
	if e != nil {
		return e
	}
	records := []map[string]any{}
	var last *reconcile.Event
	for _, task := range j.Tasks {
		o := reconcile.Observation{Args: []any{task.Args}, Result: task.Result, Context: task.Context, EventID: task.EventID}
		event, e := c.Prepare(context.Background(), task.Binding, o)
		if e != nil || event == nil {
			return errors.New("bridge capture failed")
		}
		last = event
		receipt, e := tr.Send(context.Background(), event)
		if e != nil {
			return e
		}
		if receipt.Status != "DUPLICATE" {
			return errors.New("facade did not persist the same event")
		}
		snapshot, e := event.Snapshot()
		if e != nil {
			return e
		}
		record := map[string]any{"name": task.Name, "id": receipt.ID, "status": receipt.Status, "matchKey": snapshot["matchKey"]}
		if task.Duplicate {
			again, e := tr.Send(context.Background(), event)
			if e != nil {
				return e
			}
			record["duplicate"] = again.Status
			o.Result = map[string]any{"pass": false}
			changed, e := c.Prepare(context.Background(), task.Binding, o)
			if e != nil {
				return e
			}
			_, e = tr.Send(context.Background(), changed)
			var failure *reconcile.TransportError
			if !errors.As(e, &failure) {
				return errors.New("changed duplicate accepted")
			}
			record["conflictStatus"] = failure.Status
		}
		records = append(records, record)
	}
	options.Secret = "invalid-rpc-signature-secret"
	invalid, e := rpc.New(j.Protocol, options)
	if e != nil {
		return e
	}
	defer invalid.Close()
	_, e = invalid.Send(context.Background(), last)
	var failure *reconcile.TransportError
	if !errors.As(e, &failure) || failure.Status != 401 {
		return errors.New("invalid credential accepted")
	}
	raw, e = json.Marshal(records)
	if e != nil {
		return e
	}
	return os.WriteFile(output, raw, 0600)
}

// main 只打印脱敏测试错误；实际 SDK 用户不需要运行本程序。
func main() {
	if len(os.Args) != 3 {
		fmt.Fprintln(os.Stderr, "expected job and output paths")
		os.Exit(2)
	}
	if e := run(os.Args[1], os.Args[2]); e != nil {
		fmt.Fprintln(os.Stderr, e)
		os.Exit(1)
	}
}
