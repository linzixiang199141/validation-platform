// Package jsonvalue 提供受限 JSON 快照，不执行业务自定义 MarshalJSON 方法。
package jsonvalue

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"reflect"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode/utf16"
	"unicode/utf8"
)

// MaxBytes 是 SDK 单个快照或事件的上限；平台另会校验规范化事件大小。
const MaxBytes = 1024 * 1024

// errInvalid 不带原始数据，避免把业务字段暴露到宿主日志。
var errInvalid = errors.New("invalid or oversized JSON snapshot")

// decimalPattern 限定可移植的十进制文本，不接受 NaN、空白或本地化分隔符。
var decimalPattern = regexp.MustCompile(`^[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?$`)

// integerPattern 区分整数与小数，禁止把浮点值隐式转成关联标识。
var integerPattern = regexp.MustCompile(`^-?(0|[1-9][0-9]*)$`)

// Decimal 以字符串运算去除尾零、指数与负零，不通过浮点数或有限精度上下文。
func Decimal(text string) (string, error) {
	if len(text) > 4096 || !decimalPattern.MatchString(text) {
		return "", errInvalid
	}
	sign := ""
	if text[0] == '-' {
		sign = "-"
		text = text[1:]
	} else if text[0] == '+' {
		text = text[1:]
	}
	exponent := 0
	if i := strings.IndexAny(text, "eE"); i >= 0 {
		n, e := strconv.Atoi(text[i+1:])
		if e != nil || n < -4096 || n > 4096 {
			return "", errInvalid
		}
		exponent = n
		text = text[:i]
	}
	point := len(text)
	if i := strings.IndexByte(text, '.'); i >= 0 {
		point = i
		text = text[:i] + text[i+1:]
	}
	point += exponent
	if strings.Trim(text, "0") == "" {
		return "0", nil
	}
	if point <= 0 {
		text = "0." + strings.Repeat("0", -point) + text
	} else if point >= len(text) {
		text += strings.Repeat("0", point-len(text))
	} else {
		text = text[:point] + "." + text[point:]
	}
	if strings.Contains(text, ".") {
		text = strings.TrimRight(strings.TrimRight(text, "0"), ".")
	}
	text = strings.TrimLeft(text, "0")
	if strings.HasPrefix(text, ".") {
		text = "0" + text
	}
	return sign + text, nil
}

// Copy 仅接收 JSON 标量、字符串键 map、数组/slice；拒绝指针、结构体和自定义编码器。
// 浮点快照保留其类型，后续取关联键时能够拒绝精度不明确的数据。
func Copy(value any) (any, error) {
	nodes, size := 0, 0
	var visit func(reflect.Value, int) (any, error)
	visit = func(v reflect.Value, depth int) (any, error) {
		nodes++
		if nodes > 10000 || depth > 64 || size > MaxBytes {
			return nil, errInvalid
		}
		if !v.IsValid() {
			return nil, nil
		}
		if v.Kind() == reflect.Interface {
			if v.IsNil() {
				return nil, nil
			}
			return visit(v.Elem(), depth)
		}
		if v.Type() == reflect.TypeOf(json.Number("")) {
			text := v.Interface().(json.Number).String()
			if len(text) > 4096 || !decimalPattern.MatchString(text) || !json.Valid([]byte(text)) {
				return nil, errInvalid
			}
			size += len(text)
			return json.Number(text), nil
		}
		switch v.Kind() {
		case reflect.Bool:
			return v.Bool(), nil
		case reflect.String:
			s := v.String()
			if !utf8.ValidString(s) {
				return nil, errInvalid
			}
			size += len(s)
			if size > MaxBytes {
				return nil, errInvalid
			}
			return s, nil
		case reflect.Int, reflect.Int8, reflect.Int16, reflect.Int32, reflect.Int64:
			return json.Number(strconv.FormatInt(v.Int(), 10)), nil
		case reflect.Uint, reflect.Uint8, reflect.Uint16, reflect.Uint32, reflect.Uint64:
			return json.Number(strconv.FormatUint(v.Uint(), 10)), nil
		case reflect.Float32, reflect.Float64:
			f := v.Float()
			if math.IsNaN(f) || math.IsInf(f, 0) {
				return nil, errInvalid
			}
			return f, nil
		case reflect.Map:
			if v.Type().Key().Kind() != reflect.String || v.Len() > 10000 {
				return nil, errInvalid
			}
			if v.IsNil() {
				return nil, nil
			}
			out := map[string]any{}
			it := v.MapRange()
			for it.Next() {
				k := it.Key().String()
				if !utf8.ValidString(k) {
					return nil, errInvalid
				}
				size += len(k)
				child, e := visit(it.Value(), depth+1)
				if e != nil {
					return nil, e
				}
				out[k] = child
			}
			return out, nil
		case reflect.Slice, reflect.Array:
			if v.Len() > 10000 {
				return nil, errInvalid
			}
			if v.Kind() == reflect.Slice && v.IsNil() {
				return nil, nil
			}
			out := make([]any, v.Len())
			for i := range out {
				child, e := visit(v.Index(i), depth+1)
				if e != nil {
					return nil, e
				}
				out[i] = child
			}
			return out, nil
		default:
			return nil, errInvalid
		}
	}
	return visit(reflect.ValueOf(value), 0)
}

// validUnicodeEscapes 拒绝 encoding/json 默认替换的孤立 UTF-16 surrogate，保留原始关联键语义。
func validUnicodeEscapes(raw []byte) bool {
	quoted := false
	for i := 0; i < len(raw); i++ {
		if raw[i] == '"' {
			quoted = !quoted
			continue
		}
		if !quoted || raw[i] != '\\' {
			continue
		}
		i++
		if i >= len(raw) {
			return false
		}
		if raw[i] != 'u' {
			continue
		}
		if i+4 >= len(raw) {
			return false
		}
		n, e := strconv.ParseUint(string(raw[i+1:i+5]), 16, 16)
		if e != nil {
			return false
		}
		i += 4
		if n >= 0xDC00 && n <= 0xDFFF {
			return false
		}
		if n >= 0xD800 && n <= 0xDBFF {
			if i+6 >= len(raw) || raw[i+1] != '\\' || raw[i+2] != 'u' {
				return false
			}
			low, e := strconv.ParseUint(string(raw[i+3:i+7]), 16, 16)
			if e != nil || low < 0xDC00 || low > 0xDFFF {
				return false
			}
			i += 6
		}
	}
	return true
}

// Decode 严格读取 JSON：保留 json.Number、拒绝重复字段、尾随内容、无效 Unicode 与超大结构。
func Decode(raw []byte) (any, error) {
	if len(raw) > MaxBytes || !utf8.Valid(raw) || !validUnicodeEscapes(raw) {
		return nil, errInvalid
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber()
	nodes := 0
	var read func(int) (any, error)
	read = func(depth int) (any, error) {
		nodes++
		if nodes > 10000 || depth > 64 {
			return nil, errInvalid
		}
		token, e := d.Token()
		if e != nil {
			return nil, errInvalid
		}
		if delim, ok := token.(json.Delim); ok {
			if delim == '{' {
				m := map[string]any{}
				for d.More() {
					k, e := d.Token()
					if e != nil {
						return nil, errInvalid
					}
					key, ok := k.(string)
					if !ok {
						return nil, errInvalid
					}
					if _, ok = m[key]; ok {
						return nil, errInvalid
					}
					v, e := read(depth + 1)
					if e != nil {
						return nil, e
					}
					m[key] = v
				}
				end, e := d.Token()
				if e != nil || end != json.Delim('}') {
					return nil, errInvalid
				}
				return m, nil
			}
			if delim == '[' {
				a := []any{}
				for d.More() {
					v, e := read(depth + 1)
					if e != nil {
						return nil, e
					}
					a = append(a, v)
				}
				end, e := d.Token()
				if e != nil || end != json.Delim(']') {
					return nil, errInvalid
				}
				return a, nil
			}
			return nil, errInvalid
		}
		return token, nil
	}
	v, e := read(0)
	if e != nil {
		return nil, e
	}
	if _, e = d.Token(); e != io.EOF {
		return nil, errInvalid
	}
	return v, nil
}

// quote 使用 Jackson 兼容转义，不把 HTML 字符、中文或 U+2028 隐式转义。
func quote(s string) string {
	var b strings.Builder
	b.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			b.WriteString(`\"`)
		case '\\':
			b.WriteString(`\\`)
		case '\b':
			b.WriteString(`\b`)
		case '\f':
			b.WriteString(`\f`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			if r < 32 {
				fmt.Fprintf(&b, `\u%04X`, r)
			} else {
				b.WriteRune(r)
			}
		}
	}
	b.WriteByte('"')
	return b.String()
}

// lessUTF16 复现 Java String.compareTo；补充平面字符与 BMP 字符的排序不能按 UTF-8 比较。
func lessUTF16(a, b string) bool {
	aa, bb := utf16.Encode([]rune(a)), utf16.Encode([]rune(b))
	for i := 0; i < len(aa) && i < len(bb); i++ {
		if aa[i] != bb[i] {
			return aa[i] < bb[i]
		}
	}
	return len(aa) < len(bb)
}

// Encode 固定快照并按 Java 字段序输出有界紧凑 JSON；数组保序。
func Encode(value any) ([]byte, error) {
	v, e := Copy(value)
	if e != nil {
		return nil, e
	}
	var b bytes.Buffer
	var write func(any) error
	write = func(v any) error {
		switch x := v.(type) {
		case nil:
			b.WriteString("null")
		case bool:
			b.WriteString(strconv.FormatBool(x))
		case string:
			b.WriteString(quote(x))
		case json.Number:
			b.WriteString(x.String())
		case float64:
			b.WriteString(strconv.FormatFloat(x, 'g', -1, 64))
		case map[string]any:
			keys := make([]string, 0, len(x))
			for k := range x {
				keys = append(keys, k)
			}
			sort.Slice(keys, func(i, j int) bool { return lessUTF16(keys[i], keys[j]) })
			b.WriteByte('{')
			for i, k := range keys {
				if i > 0 {
					b.WriteByte(',')
				}
				b.WriteString(quote(k))
				b.WriteByte(':')
				if e := write(x[k]); e != nil {
					return e
				}
			}
			b.WriteByte('}')
		case []any:
			b.WriteByte('[')
			for i, c := range x {
				if i > 0 {
					b.WriteByte(',')
				}
				if e := write(c); e != nil {
					return e
				}
			}
			b.WriteByte(']')
		default:
			return errInvalid
		}
		if b.Len() > MaxBytes {
			return errInvalid
		}
		return nil
	}
	if e = write(v); e != nil {
		return nil, e
	}
	return b.Bytes(), nil
}

// Digest 用规范化 JSON 计算 SHA-256，供关联键和采样共用。
func Digest(value any) (string, error) {
	raw, e := Encode(value)
	if e != nil {
		return "", e
	}
	sum := sha256.Sum256(raw)
	return hex.EncodeToString(sum[:]), nil
}

// ValidPointer 校验 JSON Pointer 及 ~0/~1 转义；空串表示整个根。
func ValidPointer(path string) bool {
	if path != "" && !strings.HasPrefix(path, "/") {
		return false
	}
	for i := 0; i < len(path); i++ {
		if path[i] == '~' {
			if i+1 >= len(path) || (path[i+1] != '0' && path[i+1] != '1') {
				return false
			}
			i++
		}
	}
	return true
}

// Pointer 区分缺失字段和显式 null，支持嵌套对象、数组下标与转义字段名。
func Pointer(root any, path string) (any, error) {
	if !ValidPointer(path) {
		return nil, errInvalid
	}
	if path == "" {
		return root, nil
	}
	for _, raw := range strings.Split(path[1:], "/") {
		key := strings.ReplaceAll(strings.ReplaceAll(raw, "~1", "/"), "~0", "~")
		switch v := root.(type) {
		case map[string]any:
			var ok bool
			root, ok = v[key]
			if !ok {
				return nil, errors.New("capture path missing")
			}
		case []any:
			if !integerPattern.MatchString(key) || strings.HasPrefix(key, "-") {
				return nil, errInvalid
			}
			i, e := strconv.Atoi(key)
			if e != nil || i >= len(v) {
				return nil, errInvalid
			}
			root = v[i]
		default:
			return nil, errInvalid
		}
	}
	return root, nil
}

// IntegerText 验证并规范化 JSON 整数；不接受科学计数或隐式浮点转换。
func IntegerText(n json.Number) (string, error) {
	s := n.String()
	if len(s) > 4096 || !integerPattern.MatchString(s) {
		return "", errInvalid
	}
	if s == "-0" {
		s = "0"
	}
	return s, nil
}
