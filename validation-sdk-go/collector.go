package reconcile

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"math"
	"os"
)

// Binding 表达一个采集点，沿用平台 reconcile.json 的 bindings 字段。
// 指针字段区分“省略使用默认值”和“显式空路径/零采样”。
type Binding struct {
	BindingID       string            `json:"bindingId"`          // 本应用选择采集点的名称。
	TenantID        string            `json:"tenantId,omitempty"` // 可选租户提示，不能代替服务端授权。
	AppID           string            `json:"appId"`              // 计划归属应用，两侧一致。
	SceneID         string            `json:"sceneId"`            // 场景 ID，同一应用可有多个场景。
	PlanID          string            `json:"planId"`             // 已发布计划。
	RunID           string            `json:"runId"`              // 两侧共同批次，省略使用 default。
	Side            string            `json:"side"`               // 被授权的数据侧。
	Stage           string            `json:"stage"`              // 阶段，省略使用 CALCULATION。
	CorrelationMode string            `json:"correlationMode"`    // RULE 或 CONTEXT，省略使用 CONTEXT。
	KeyPaths        map[string]string `json:"keyPaths"`           // 共同别名到本侧 JSON Pointer 的映射。
	KeyTransforms   map[string]string `json:"keyTransforms"`      // STRING/DECIMAL 转换，未指定保留标量类型。
	ResultPath      *string           `json:"resultPath"`         // 结果路径，nil 默认为 /result，空串表示根。
	ContextPath     *string           `json:"contextPath"`        // 依据路径，nil 默认为 /context。
	ObservedAtPath  *string           `json:"observedAtPath"`     // 可选原始毫秒时间路径，消息重放使用稳定源时间。
	SampleRate      *float64          `json:"sampleRate"`         // nil 为 1，显式 0 为关闭采集。
}

// Observation 是一次调用已经产生的真实数据，Error 仅提取类型，不读取错误正文。
type Observation struct {
	Args       []any  // 对应配置取值根 args。
	Result     any    // 对应取值根 result，可为显式 null。
	Context    any    // 对应取值根 context，包含当时的计数、配置等必要依据。
	EventID    string // 重放时沿用原始事件 ID；首次空值自动生成。
	ObservedAt int64  // 未配置 ObservedAtPath 时使用；零值首次生成当前时间。
	Error      error  // 可选业务异常，只报告 Go 类型名，业务自己决定是否返回该错误。
}

// Collector 冻结场景绑定配置，只采集不上规则；创建后允许多个 goroutine 并发使用。
type Collector struct {
	bindings  map[string]Binding // 构造时深复制，调用方修改原配置不会影响采集。
	publisher *Publisher         // 实例独立的投递器，宿主负责生命周期。
}

// NewCollector 校验每个采集点并复制配置，错误时拒绝启动。
func NewCollector(bindings []Binding, publisher *Publisher) (*Collector, error) {
	if publisher == nil {
		return nil, errors.New("publisher required")
	}
	c := &Collector{bindings: map[string]Binding{}, publisher: publisher}
	for _, original := range bindings {
		raw, e := json.Marshal(original)
		if e != nil || len(raw) > jsonvalue.MaxBytes {
			return nil, errors.New("invalid binding")
		}
		var b Binding
		if e = json.Unmarshal(raw, &b); e != nil {
			return nil, errors.New("invalid binding")
		}
		if b.RunID == "" {
			b.RunID = "default"
		}
		if b.Stage == "" {
			b.Stage = "CALCULATION"
		}
		if b.CorrelationMode == "" {
			b.CorrelationMode = "CONTEXT"
		}
		if b.ResultPath == nil {
			s := "/result"
			b.ResultPath = &s
		}
		if b.ContextPath == nil {
			s := "/context"
			b.ContextPath = &s
		}
		if b.SampleRate == nil {
			n := 1.0
			b.SampleRate = &n
		}
		for _, id := range []string{b.BindingID, b.AppID, b.SceneID, b.PlanID, b.RunID, b.Side, b.Stage} {
			if !validID(id) {
				return nil, errors.New("invalid binding identifier")
			}
		}
		if _, ok := c.bindings[b.BindingID]; ok {
			return nil, errors.New("duplicate binding")
		}
		if b.CorrelationMode != "RULE" && b.CorrelationMode != "CONTEXT" || b.CorrelationMode == "RULE" && len(b.KeyPaths) == 0 || math.IsNaN(*b.SampleRate) || *b.SampleRate < 0 || *b.SampleRate > 1 {
			return nil, errors.New("invalid correlation mode or sampling")
		}
		paths := []string{*b.ResultPath, *b.ContextPath}
		if b.ObservedAtPath != nil {
			paths = append(paths, *b.ObservedAtPath)
		}
		for alias, path := range b.KeyPaths {
			if alias == "" {
				return nil, errors.New("empty alias")
			}
			paths = append(paths, path)
		}
		for alias, transform := range b.KeyTransforms {
			if _, ok := b.KeyPaths[alias]; !ok || transform != "STRING" && transform != "DECIMAL" {
				return nil, errors.New("invalid key transform")
			}
		}
		for _, path := range paths {
			if !jsonvalue.ValidPointer(path) {
				return nil, errors.New("invalid configured JSON Pointer")
			}
		}
		c.bindings[b.BindingID] = b
	}
	return c, nil
}

// LoadCollector 只读取平台导出配置的 bindings；Java 投递/切面设置不自动应用于 Go。
// 非空 methods/scopes 拒绝，不会把未采集误认为已经接入。投递参数通过 NewPublisher 配置。
func LoadCollector(path string, publisher *Publisher) (*Collector, error) {
	f, e := os.Open(path)
	if e != nil {
		return nil, errors.New("collection config unavailable")
	}
	defer f.Close()
	raw, e := io.ReadAll(io.LimitReader(f, jsonvalue.MaxBytes+1))
	if e != nil {
		return nil, errors.New("collection config unavailable")
	}
	parsed, e := jsonvalue.Decode(raw)
	if e != nil {
		return nil, e
	}
	root, ok := parsed.(map[string]any)
	if !ok {
		return nil, errors.New("config object required")
	}
	for _, name := range []string{"methods", "scopes"} {
		if v, ok := root[name]; ok && v != nil {
			m, ok := v.(map[string]any)
			if !ok || len(m) != 0 {
				return nil, errors.New("Java methods/scopes unsupported in Go")
			}
		}
	}
	bindings, ok := root["bindings"].([]any)
	if !ok {
		return nil, errors.New("bindings list required")
	}
	raw, e = jsonvalue.Encode(bindings)
	if e != nil {
		return nil, e
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	var values []Binding
	if e = d.Decode(&values); e != nil {
		return nil, errors.New("invalid binding fields")
	}
	return NewCollector(values, publisher)
}

// Prepare 固定快照并构造不可变事件；返回 nil,nil 表示采样跳过，联调错误直接返回。
func (c *Collector) Prepare(ctx context.Context, bindingID string, o Observation) (*Event, error) {
	b, ok := c.bindings[bindingID]
	if !ok {
		return nil, errors.New("unknown binding")
	}
	if ctx == nil || ctx.Err() != nil {
		return nil, errors.New("capture context unavailable")
	}
	if *b.SampleRate == 0 {
		c.publisher.update(func(m *Metrics) { m.SampledOut++ })
		return nil, nil
	}
	if o.Context == nil {
		o.Context = map[string]any{}
	}
	root, e := jsonvalue.Copy(map[string]any{"args": o.Args, "result": o.Result, "context": o.Context})
	if e != nil {
		return nil, e
	}
	var key string
	if b.CorrelationMode == "CONTEXT" {
		key, e = correlationKey(ctx, b.SceneID)
	} else {
		key, e = RuleKey(root, b.KeyPaths, b.KeyTransforms)
	}
	if e != nil {
		return nil, e
	}
	hit, e := Sampled(b.AppID, b.SceneID, key, *b.SampleRate)
	if e != nil {
		return nil, e
	}
	if !hit {
		c.publisher.update(func(m *Metrics) { m.SampledOut++ })
		return nil, nil
	}
	result, e := jsonvalue.Pointer(root, *b.ResultPath)
	if e != nil {
		return nil, e
	}
	evidence, e := jsonvalue.Pointer(root, *b.ContextPath)
	if e != nil {
		return nil, e
	}
	if b.ObservedAtPath != nil {
		timeValue, e := jsonvalue.Pointer(root, *b.ObservedAtPath)
		if e != nil {
			return nil, e
		}
		o.ObservedAt, e = observedTime(timeValue)
		if e != nil {
			return nil, e
		}
	}
	errorType := ""
	if o.Error != nil {
		errorType = fmt.Sprintf("%T", o.Error)
	}
	return NewEvent(Evidence{EventID: o.EventID, AppID: b.AppID, SceneID: b.SceneID, PlanID: b.PlanID, RunID: b.RunID, Side: b.Side, Stage: b.Stage, MatchKey: key, ObservedAt: o.ObservedAt, Result: result, Evidence: evidence, ExecutionError: errorType, TenantID: b.TenantID})
}

// Capture 隔离 SDK 采集异常为 false 和指标；不吞业务调用本身的 error/panic。
// 未采样返回 true；异步 true 仅表示入队，最终对账结果到平台查看。
func (c *Collector) Capture(ctx context.Context, bindingID string, o Observation) (accepted bool) {
	defer func() {
		if recover() != nil {
			c.publisher.update(func(m *Metrics) { m.CaptureFailed++; m.Failed++ })
			accepted = false
		}
	}()
	event, e := c.Prepare(ctx, bindingID, o)
	if e != nil {
		c.publisher.update(func(m *Metrics) { m.CaptureFailed++; m.Failed++ })
		return false
	}
	if event == nil {
		return true
	}
	return c.publisher.Publish(ctx, event)
}
