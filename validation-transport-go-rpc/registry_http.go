package evidencerpc

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const maxRegistryBytes = 4 * 1024 * 1024 // 与Java注册客户端相同的响应预算。
// httpRegistry 只读REST注册适配，不暴露登录token或响应正文。
type httpRegistry struct {
	options    DiscoveryOptions
	protocol   string
	client     *http.Client
	pool       *http.Transport
	token      string
	tokenUntil time.Time
}

// newHTTPRegistry 固定可信注册URL，禁用跨地址重定向。
func newHTTPRegistry(d DiscoveryOptions, p string) *httpRegistry {
	pool := http.DefaultTransport.(*http.Transport).Clone()
	pool.Proxy = nil
	return &httpRegistry{options: d, protocol: p, pool: pool, client: &http.Client{Transport: pool, Timeout: d.Timeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
}

// request 统一有限时限、认证、响应大小和JSON解析；拒绝API内嵌错误。
func (r *httpRegistry) request(ctx context.Context, method, path string, body []byte, form, allow404 bool) (json.RawMessage, error) {
	req, err := http.NewRequestWithContext(ctx, method, strings.TrimRight(r.options.ServerAddress, "/")+path, bytes.NewReader(body))
	if err != nil {
		return nil, errors.New("invalid registry request")
	}
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
		if form {
			req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		}
	}
	if r.options.Type == "CONSUL" && r.options.Token != "" {
		req.Header.Set("X-Consul-Token", r.options.Token)
	}
	if r.options.Type == "ETCD" && r.options.Token != "" {
		req.Header.Set("Authorization", r.options.Token)
	}
	if r.options.Type == "EUREKA" && r.options.Username != "" {
		req.SetBasicAuth(r.options.Username, r.options.Password)
	}
	response, err := r.client.Do(req)
	if err != nil {
		return nil, errors.New("registry request failed")
	}
	defer response.Body.Close()
	if allow404 && response.StatusCode == 404 {
		return nil, nil
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		if r.options.Type == "NACOS" && (response.StatusCode == 401 || response.StatusCode == 403) {
			r.tokenUntil = time.Time{}
		}
		return nil, errors.New("registry HTTP failed")
	}
	raw, err := io.ReadAll(io.LimitReader(response.Body, maxRegistryBytes+1))
	if err != nil || len(raw) > maxRegistryBytes || !json.Valid(raw) {
		return nil, errors.New("invalid registry response")
	}
	raw = bytes.TrimSpace(raw)
	var obj map[string]json.RawMessage
	if json.Unmarshal(raw, &obj) == nil {
		if b, ok := obj["error"]; ok && string(b) != "null" {
			return nil, errors.New("registry API failed")
		}
	}
	return raw, nil
}

// Discover 按类型调用固定解析器，不接受注册数据指定任意协议执行器。
func (r *httpRegistry) Discover(ctx context.Context) ([]ServiceInstance, error) {
	parsers := map[string]func(context.Context) ([]string, error){"CONSUL": r.consul, "EUREKA": r.eureka, "ETCD": r.etcd, "NACOS": r.nacos}
	parser, ok := parsers[r.options.Type]
	if !ok {
		return nil, errors.New("unsupported HTTP registry")
	}
	raw, err := parser(ctx)
	if err != nil {
		return nil, err
	}
	if len(raw) > r.options.MaxInstances {
		return nil, errors.New("registry instance limit exceeded")
	}
	found := make([]ServiceInstance, 0, len(raw))
	for _, s := range raw {
		i, err := parseInstance([]byte(s))
		if err != nil {
			return nil, err
		}
		found = append(found, i)
	}
	return found, nil
}

// consul 只读取passing实例中平台专属reconcile元数据。
func (r *httpRegistry) consul(ctx context.Context) ([]string, error) {
	raw, e := r.request(ctx, "GET", "/v1/health/service/"+url.PathEscape(r.options.directory(r.protocol))+"?passing=true", nil, false, false)
	if e != nil {
		return nil, e
	}
	var rows []struct {
		Service struct{ Meta map[string]string }
	}
	if len(raw) == 0 || raw[0] != '[' || json.Unmarshal(raw, &rows) != nil {
		return nil, errors.New("invalid Consul response")
	}
	var result []string
	for _, row := range rows {
		if s, ok := row.Service.Meta["reconcile"]; ok {
			result = append(result, s)
		}
	}
	return result, nil
}

// eureka 同时匹配UP状态和原始directory，防止大写应用名引发隔离串线。
func (r *httpRegistry) eureka(ctx context.Context) ([]string, error) {
	directory := r.options.directory(r.protocol)
	raw, e := r.request(ctx, "GET", "/apps/"+strings.ToUpper(directory), nil, false, true)
	if e != nil || raw == nil {
		return nil, e
	}
	var envelope struct {
		Application struct{ Instance json.RawMessage }
	}
	if json.Unmarshal(raw, &envelope) != nil || len(envelope.Application.Instance) == 0 {
		return nil, errors.New("invalid Eureka response")
	}
	type instance struct {
		Status   string
		Metadata map[string]string
	}
	var rows []instance
	b := envelope.Application.Instance
	if b[0] == '[' {
		e = json.Unmarshal(b, &rows)
	} else {
		var row instance
		e = json.Unmarshal(b, &row)
		rows = append(rows, row)
	}
	if e != nil {
		return nil, errors.New("invalid Eureka instance")
	}
	var result []string
	for _, row := range rows {
		if row.Status == "UP" && row.Metadata["directory"] == directory {
			if s, ok := row.Metadata["reconcile"]; ok {
				result = append(result, s)
			}
		}
	}
	return result, nil
}

// etcd 读取Java租约节点前缀，拒绝分页截断和越界key。
func (r *httpRegistry) etcd(ctx context.Context) ([]string, error) {
	prefix := "/reconcile/" + r.options.directory(r.protocol) + "/"
	b64 := func(s string) string { return base64.StdEncoding.EncodeToString([]byte(s)) }
	body, _ := json.Marshal(map[string]string{"key": b64(prefix), "range_end": b64(prefix[:len(prefix)-1] + "0"), "limit": strconv.Itoa(r.options.MaxInstances + 1)})
	raw, e := r.request(ctx, "POST", "/v3/kv/range", body, false, false)
	if e != nil {
		return nil, e
	}
	var envelope struct {
		More bool
		Kvs  []struct {
			Key   string
			Value string
		}
	}
	if len(raw) == 0 || raw[0] != '{' || json.Unmarshal(raw, &envelope) != nil || envelope.More {
		return nil, errors.New("invalid etcd response")
	}
	var result []string
	for _, kv := range envelope.Kvs {
		key, err := base64.StdEncoding.DecodeString(kv.Key)
		if err != nil || !strings.HasPrefix(string(key), prefix) {
			return nil, errors.New("wrong etcd directory")
		}
		v, err := base64.StdEncoding.DecodeString(kv.Value)
		if err != nil {
			return nil, errors.New("invalid etcd value")
		}
		result = append(result, string(v))
	}
	return result, nil
}

// nacos 使用v1兼容查询及登录API，token提前过期刷新，认证失败使缓存token失效。
func (r *httpRegistry) nacos(ctx context.Context) ([]string, error) {
	o := r.options
	if o.Username != "" && time.Now().After(r.tokenUntil) {
		form := url.Values{"username": {o.Username}, "password": {o.Password}}
		raw, e := r.request(ctx, "POST", "/v1/auth/login", []byte(form.Encode()), true, false)
		if e != nil {
			return nil, e
		}
		var auth struct {
			AccessToken string
			TokenTtl    int64
		}
		if json.Unmarshal(raw, &auth) != nil || auth.AccessToken == "" || auth.TokenTtl <= 0 || auth.TokenTtl > 86400*365 {
			return nil, errors.New("invalid Nacos login")
		}
		r.token = auth.AccessToken
		r.tokenUntil = time.Now().Add(time.Duration(auth.TokenTtl) * time.Second * 8 / 10)
	}
	namespace := o.Namespace
	if namespace == "default" {
		namespace = ""
	}
	q := url.Values{"serviceName": {o.ServiceName + "--" + strings.ToLower(r.protocol)}, "groupName": {o.Group}, "namespaceId": {namespace}, "healthyOnly": {"true"}}
	if r.token != "" {
		q.Set("accessToken", r.token)
	}
	raw, e := r.request(ctx, "GET", "/v1/ns/instance/list?"+q.Encode(), nil, false, false)
	if e != nil {
		return nil, e
	}
	var envelope struct{ Hosts json.RawMessage }
	if json.Unmarshal(raw, &envelope) != nil || len(envelope.Hosts) == 0 || envelope.Hosts[0] != '[' {
		return nil, errors.New("invalid Nacos response")
	}
	var rows []struct {
		Healthy  bool
		Enabled  bool
		Metadata map[string]string
	}
	if json.Unmarshal(envelope.Hosts, &rows) != nil {
		return nil, errors.New("invalid Nacos instances")
	}
	var result []string
	for _, row := range rows {
		if row.Healthy && row.Enabled {
			if s, ok := row.Metadata["reconcile"]; ok {
				result = append(result, s)
			}
		}
	}
	return result, nil
}

// Close 释放空闲连接；在途查询由RegistryTransport生命周期context取消。
func (r *httpRegistry) Close() error { r.pool.CloseIdleConnections(); return nil }
