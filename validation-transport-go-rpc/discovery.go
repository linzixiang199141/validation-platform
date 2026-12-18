package evidencerpc

import (
	"context"
	"encoding/json"
	"errors"
	reconcile "io.reconcile/validation-sdk-go"
	"net"
	"net/url"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// DiscoveryOptions 对应平台统一注册目录；不负责将业务应用注册到平台。
type DiscoveryOptions struct {
	Type          string        // NACOS/ZOOKEEPER/CONSUL/EUREKA/ETCD。
	ServerAddress string        // HTTP(S)根地址；ZooKeeper为逗号分隔host:port。
	ServiceName   string        // 服务逻辑名；空值默认reconcile-evidence。
	Namespace     string        // 环境隔离；空值默认default，Nacos映射公共namespace。
	Group         string        // 资源组；空值默认DEFAULT_GROUP。
	Alias         string        // 服务别名；空值默认Reconcile.Evidence.Service。
	Timeout       time.Duration // 注册查询总时限；0默认3秒。
	Refresh       time.Duration // 后台刷新周期；0默认5秒。
	MaxStale      time.Duration // 故障时从最后成功起允许缓存多久；0为失败立即禁用。
	MaxInstances  int           // 节点和连接总数上限；0默认256。
	Username      string        // Nacos/Eureka/ZK账户，不写日志。
	Password      string        // 与账户配套，不写日志。
	Token         string        // Consul ACL或etcd认证，不写日志。
}

// normalized 返回不可变副本，明确拒绝不支持的原生注册协议和冲突认证。
func (d DiscoveryOptions) normalized() (DiscoveryOptions, error) {
	if d.ServiceName == "" {
		d.ServiceName = "reconcile-evidence"
	}
	if d.Namespace == "" {
		d.Namespace = "default"
	}
	if d.Group == "" {
		d.Group = "DEFAULT_GROUP"
	}
	if d.Alias == "" {
		d.Alias = "Reconcile.Evidence.Service"
	}
	if d.Timeout == 0 {
		d.Timeout = 3 * time.Second
	}
	if d.Refresh == 0 {
		d.Refresh = 5 * time.Second
	}
	if d.MaxInstances == 0 {
		d.MaxInstances = 256
	}
	if !map[string]bool{"NACOS": true, "ZOOKEEPER": true, "CONSUL": true, "EUREKA": true, "ETCD": true}[d.Type] {
		return d, errors.New("unsupported registry type; native SOFA/TARS registries unavailable")
	}
	for _, s := range []string{d.ServiceName, d.Namespace, d.Group} {
		if !regexp.MustCompile(`^[A-Za-z0-9_.-]{1,100}$`).MatchString(s) || strings.Contains(s, "--") {
			return d, errors.New("invalid registry service dimensions")
		}
	}
	if !instanceID.MatchString(d.Alias) || d.Timeout <= 0 || d.Timeout > time.Minute || d.Refresh < 100*time.Millisecond || d.Refresh > time.Minute || d.MaxStale < 0 || d.MaxStale > time.Hour || d.MaxInstances < 1 || d.MaxInstances > 4096 {
		return d, errors.New("invalid discovery resource bounds")
	}
	if (d.Username == "") != (d.Password == "") || d.Username != "" && !map[string]bool{"NACOS": true, "EUREKA": true, "ZOOKEEPER": true}[d.Type] || d.Token != "" && (d.Type != "CONSUL" && d.Type != "ETCD") {
		return d, errors.New("unsupported registry credentials")
	}
	for _, s := range []string{d.Username, d.Password, d.Token} {
		if strings.ContainsAny(s, "\r\n") {
			return d, errors.New("invalid registry credentials")
		}
	}
	if d.Type == "ZOOKEEPER" {
		for _, s := range strings.Split(d.ServerAddress, ",") {
			h, p, e := net.SplitHostPort(s)
			if e != nil || h == "" || p == "" || strings.ContainsAny(s, " /?#@\r\n") {
				return d, errors.New("invalid ZooKeeper address")
			}
		}
	} else {
		u, e := url.Parse(d.ServerAddress)
		if e != nil || u.Hostname() == "" || (u.Scheme != "https" && u.Scheme != "http") || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
			return d, errors.New("registry requires explicit HTTP(S) URL")
		}
	}
	return d, nil
}

// directory 精确匹配Java发布目录，不混用不同协议的服务端口。
func (d DiscoveryOptions) directory(protocol string) string {
	return d.Namespace + "--" + d.Group + "--" + d.ServiceName + "--" + strings.ToLower(protocol)
}

var instanceID = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,150}$`)

// ServiceInstance 是平台发布的公开路由元数据，不含业务密钥。
type ServiceInstance struct {
	ID       string `json:"id"`       // 每次进程启动的唯一标识。
	Host     string `json:"host"`     // 客户端可达地址，禁止通配地址。
	Port     int    `json:"port"`     // 本协议监听端口。
	Protocol string `json:"protocol"` // 必须与当前传输匹配。
	Alias    string `json:"alias"`    // 必须与使用方所选别名一致。
	Secure   bool   `json:"secure"`   // 必须与TLS配置一致。
}

// parseInstance 校验必填项和类型，不把未知注册数据当作任意调用URL。
func parseInstance(raw []byte) (ServiceInstance, error) {
	var i ServiceInstance
	var required map[string]json.RawMessage
	if len(raw) > maxRegistryBytes || json.Unmarshal(raw, &required) != nil {
		return i, errors.New("invalid registry instance")
	}
	for _, k := range []string{"id", "host", "port", "protocol", "alias", "secure"} {
		if b, ok := required[k]; !ok || string(b) == "null" {
			return i, errors.New("incomplete registry instance")
		}
	}
	if json.Unmarshal(raw, &i) != nil || !instanceID.MatchString(i.ID) || !instanceID.MatchString(i.Alias) || i.Port < 1 || i.Port > 65535 || !regexp.MustCompile(`^[A-Za-z0-9_.:-]{1,253}$`).MatchString(i.Host) || i.Host == "0.0.0.0" || i.Host == "::" || strings.Contains(i.Host, ":") && net.ParseIP(i.Host) == nil {
		return i, errors.New("invalid registry instance")
	}
	return i, nil
}

// registrySource 统一发现边界；实现只查询，不注册或修改服务实例。
type registrySource interface {
	Discover(context.Context) ([]ServiceInstance, error)
	Close() error
}

// discoveredEntry 包含在途引用计数，防止节点下线时中断已经发送的请求。
type discoveredEntry struct {
	client  Transport
	users   int
	retired bool
}

// DiscoveryStatus 只暴露健康度和刷新指标，不包含地址或凭据。
// 各字段均为实例累计计数或当前状态，不作为上报成功率分母。
type DiscoveryStatus struct {
	HealthyInstances int    // 当前匹配协议/别名/TLS的节点数。
	RefreshSucceeded uint64 // 成功查询次数，包括返回空目录。
	RefreshFailed    uint64
	CacheExpired     bool
	Closed           bool
}

// RegistryTransport 后台刷新注册快照，请求线程只做本地轮询选址。
type RegistryTransport struct {
	options             Options                              // 不包含直连地址的冻结通道配置。
	discovery           DiscoveryOptions                     // 冻结发现维度和期限。
	protocol            string                               // 固定上报协议。
	source              registrySource                       // 独占只读注册客户端。
	factory             func(Options) (Transport, error)     // 已验证的直连通道构造器。
	mu                  sync.Mutex                           // 保护实例、连接、指标、关闭状态。
	refreshMu           sync.Mutex                           // 防止手动刷新和后台刷新并发访问注册会话。
	instances           []ServiceInstance                    // 最近成功的健康快照。
	clients             map[ServiceInstance]*discoveredEntry // 有界活动连接缓存。
	retired             map[*discoveredEntry]bool            // 退役但仍有在途请求的连接也计入上限。
	next                uint64                               // 轮询索引。
	lastSuccess         time.Time                            // 故障缓存截止的唯一依据。
	failed              bool                                 // 最近刷新是否失败。
	closed              bool                                 // 关闭后禁止发送和创建连接。
	succeeded, failures uint64                               // 发现成功/失败计数。
	cancel              context.CancelFunc                   // 取消轮询及注册查询。
	done                chan struct{}                        // 后台线程终态。
}

// NewRegistryTransport 构造并首次同步发现，失败关闭资源，不静默切换直连。
func NewRegistryTransport(protocol string, o Options) (*RegistryTransport, error) {
	if o.Discovery == nil {
		return nil, errors.New("REGISTRY requires discovery options")
	}
	if o.TLSConfig != nil {
		o.TLSConfig = o.TLSConfig.Clone()
	}
	d, e := o.Discovery.normalized()
	if e != nil {
		return nil, e
	}
	if o.Host != "" || o.Port != 0 {
		return nil, errors.New("REGISTRY conflicts with direct host/port")
	}
	factory, ok := directFactories()[protocol]
	if !ok {
		return nil, errors.New("unsupported RPC protocol")
	}
	probe := o
	probe.Host = "localhost"
	probe.Port = 1
	probe.Discovery = nil
	probe.DiscoveryMode = "DIRECT"
	tr, e := factory(probe)
	if e != nil {
		return nil, e
	}
	tr.Close()
	var source registrySource
	if d.Type == "ZOOKEEPER" {
		source = newZookeeperRegistry(d, protocol)
	} else {
		source = newHTTPRegistry(d, protocol)
	}
	return startRegistry(protocol, o, d, source, factory)
}

// startRegistry 统一生命周期，也供同包测试注入可控发现源。
func startRegistry(protocol string, o Options, d DiscoveryOptions, source registrySource, factory func(Options) (Transport, error)) (*RegistryTransport, error) {
	ctx, cancel := context.WithCancel(context.Background())
	t := &RegistryTransport{options: o, discovery: d, protocol: protocol, source: source, factory: factory, clients: make(map[ServiceInstance]*discoveredEntry), retired: make(map[*discoveredEntry]bool), cancel: cancel, done: make(chan struct{})}
	if err := t.Refresh(ctx); err != nil {
		cancel()
		source.Close()
		return nil, err
	}
	go func() {
		defer close(t.done)
		timer := time.NewTicker(d.Refresh)
		defer timer.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-timer.C:
				_ = t.Refresh(ctx)
			}
		}
	}()
	return t, nil
}

// Refresh 可由管理调用显式触发；成功返回空列表时立即摘除旧节点。
func (t *RegistryTransport) Refresh(ctx context.Context) error {
	t.refreshMu.Lock()
	defer t.refreshMu.Unlock()
	t.mu.Lock()
	closed := t.closed
	t.mu.Unlock()
	if closed {
		return failure("registry transport closed", 0, false)
	}
	bounded, cancel := context.WithTimeout(ctx, t.discovery.Timeout)
	defer cancel()
	found, err := t.source.Discover(bounded)
	if bounded.Err() != nil {
		err = bounded.Err()
	}
	selected := make([]ServiceInstance, 0, len(found))
	seen := map[string]bool{}
	if len(found) > t.discovery.MaxInstances {
		err = errors.New("registry instance limit exceeded")
	}
	if err == nil {
		for _, i := range found {
			if i.Protocol != t.protocol || i.Alias != t.discovery.Alias || i.Secure == t.options.Plaintext {
				continue
			}
			if seen[i.ID] {
				err = errors.New("duplicate registry instance ID")
				break
			}
			seen[i.ID] = true
			selected = append(selected, i)
		}
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.closed {
		return failure("registry transport closed", 0, false)
	}
	if err != nil {
		t.failed = true
		t.failures++
		if t.discovery.MaxStale == 0 {
			t.instances = nil
		}
		return failure("registry refresh failed", 0, true)
	}
	sort.Slice(selected, func(i, j int) bool { return selected[i].ID < selected[j].ID })
	t.instances = selected
	t.failed = false
	t.lastSuccess = time.Now()
	t.succeeded++
	keep := map[ServiceInstance]bool{}
	for _, i := range selected {
		keep[i] = true
	}
	for key, entry := range t.clients {
		if !keep[key] {
			delete(t.clients, key)
			entry.retired = true
			if entry.users == 0 {
				entry.client.Close()
			} else {
				t.retired[entry] = true
			}
		}
	}
	return nil
}

// expired 必须持有mu；即使没有新刷新，请求时仍执行故障缓存到期检查。
func (t *RegistryTransport) expired() bool {
	return t.failed && (t.discovery.MaxStale == 0 || time.Since(t.lastSuccess) > t.discovery.MaxStale)
}

// Send 不触发注册请求，只选择一个实例，重试继续由Publisher管理。
func (t *RegistryTransport) Send(ctx context.Context, event *reconcile.Event) (reconcile.Receipt, error) {
	if ctx == nil || ctx.Err() != nil {
		return reconcile.Receipt{}, failure("invalid or cancelled context", 0, false)
	}
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		return reconcile.Receipt{}, failure("registry transport closed", 0, false)
	}
	if t.expired() || len(t.instances) == 0 {
		t.mu.Unlock()
		return reconcile.Receipt{}, failure("no usable registry instance", 0, true)
	}
	selected := t.instances[t.next%uint64(len(t.instances))]
	t.next++
	entry := t.clients[selected]
	if entry == nil {
		if len(t.clients)+len(t.retired) >= t.discovery.MaxInstances {
			t.mu.Unlock()
			return reconcile.Receipt{}, failure("RPC connection limit reached", 0, true)
		}
		o := t.options
		o.Host = selected.Host
		o.Port = selected.Port
		o.Discovery = nil
		o.DiscoveryMode = "DIRECT"
		client, err := t.factory(o)
		if err != nil {
			t.mu.Unlock()
			return reconcile.Receipt{}, failure("discovered RPC construction failed", 0, false)
		}
		entry = &discoveredEntry{client: client}
		t.clients[selected] = entry
	}
	entry.users++
	t.mu.Unlock()
	defer func() {
		t.mu.Lock()
		defer t.mu.Unlock()
		entry.users--
		if entry.retired && entry.users == 0 {
			entry.client.Close()
			delete(t.retired, entry)
		}
	}()
	return entry.client.Send(ctx, event)
}

// Status 返回脱敏发现诊断快照。
func (t *RegistryTransport) Status() DiscoveryStatus {
	t.mu.Lock()
	defer t.mu.Unlock()
	return DiscoveryStatus{len(t.instances), t.succeeded, t.failures, t.expired(), t.closed}
}

// Close 取消后台发现和所有在途调用，资源由本实例独占，不影响宿主其他注册客户端。
func (t *RegistryTransport) Close() error {
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		return nil
	}
	t.closed = true
	t.cancel()
	var entries []*discoveredEntry
	for _, e := range t.clients {
		entries = append(entries, e)
	}
	for e := range t.retired {
		entries = append(entries, e)
	}
	t.mu.Unlock()
	for _, e := range entries {
		e.client.Close()
	}
	t.source.Close()
	<-t.done
	return nil
}
