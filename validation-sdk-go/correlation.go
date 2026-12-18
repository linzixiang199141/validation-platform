package reconcile

import (
	"context"
	"encoding/json"
	"errors"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"math"
	"strconv"
	"unicode/utf16"
	"unicode/utf8"
)

// scopeKey 使用私有类型隔离上下文，不占用宿主的字符串键。
type scopeKey struct{}

// correlation 保存本上下文对应的场景和共同业务操作标识，不保存采集数据。
type correlation struct{ scene, key string }

// WithCorrelation 从父上下文派生同场景关联信息；调用方显式传给后续函数或 goroutine。
// 不自动注入 HTTP/RPC 消息头；跨系统需双方中间件明确传递和恢复。
func WithCorrelation(ctx context.Context, scene, key string) (context.Context, error) {
	if ctx == nil || !validID(scene) || !validKey(key) {
		return nil, errors.New("invalid correlation context")
	}
	return context.WithValue(ctx, scopeKey{}, correlation{scene, key}), nil
}

// correlationKey 只接受匹配场景，缺失时拒绝采集，不能生成随机键冒充关联。
func correlationKey(ctx context.Context, scene string) (string, error) {
	if ctx != nil {
		if s, ok := ctx.Value(scopeKey{}).(correlation); ok && s.scene == scene {
			return s.key, nil
		}
	}
	return "", errors.New("matching correlation context missing")
}

// validKey 采用 Java UTF-16 编码单元长度上限，跨语言不按 UTF-8 字节数判断。
func validKey(key string) bool {
	return key != "" && utf8.ValidString(key) && len(utf16.Encode([]rune(key))) <= 512
}

// DecodeSnapshot 用严格 JSON 解析器读取输入，整数保持 json.Number，避免默认 float64 精度丢失。
func DecodeSnapshot(raw []byte) (any, error) { return jsonvalue.Decode(raw) }

// RuleKey 将双方不同字段映射为共同别名，再使用 Java 兼容摘要。原始浮点数禁止参与关联。
func RuleKey(snapshot any, paths, transforms map[string]string) (string, error) {
	root, e := jsonvalue.Copy(snapshot)
	if e != nil {
		return "", e
	}
	if len(paths) == 0 {
		return "", errors.New("keyPaths required")
	}
	for k := range transforms {
		if _, ok := paths[k]; !ok {
			return "", errors.New("transform has no key path")
		}
	}
	values := map[string]any{}
	for alias, path := range paths {
		if alias == "" {
			return "", errors.New("empty key alias")
		}
		v, e := jsonvalue.Pointer(root, path)
		if e != nil {
			return "", e
		}
		var text string
		switch x := v.(type) {
		case string:
			if x == "" {
				return "", errors.New("empty key")
			}
			text = x
		case bool:
			text = strconv.FormatBool(x)
		case json.Number:
			text = x.String()
		default:
			return "", errors.New("key requires nonempty portable scalar; float is forbidden")
		}
		switch transforms[alias] {
		case "DECIMAL":
			if _, ok := v.(bool); ok {
				return "", errors.New("decimal boolean forbidden")
			}
			n, e := jsonvalue.Decimal(text)
			if e != nil {
				return "", e
			}
			values[alias] = n
		case "STRING":
			if n, ok := v.(json.Number); ok {
				text, e = jsonvalue.IntegerText(n)
				if e != nil {
					return "", e
				}
			}
			values[alias] = text
		case "":
			if n, ok := v.(json.Number); ok {
				text, e = jsonvalue.IntegerText(n)
				if e != nil {
					return "", e
				}
				v = json.Number(text)
			}
			values[alias] = v
		default:
			return "", errors.New("unknown portable key transform")
		}
	}
	return jsonvalue.Digest(values)
}

// Sampled 与 Java/Python 使用同一摘要前八位分桶，同键同采样比例得到相同结果。
func Sampled(app, scene, key string, rate float64) (bool, error) {
	if math.IsNaN(rate) || rate < 0 || rate > 1 {
		return false, errors.New("invalid sample rate")
	}
	hash, e := jsonvalue.Digest([]any{app, scene, key})
	if e != nil {
		return false, e
	}
	bucket, e := strconv.ParseUint(hash[:8], 16, 32)
	return float64(bucket)/4294967296.0 < rate, e
}
