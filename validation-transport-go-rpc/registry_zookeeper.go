package evidencerpc

import (
	"context"
	"errors"
	"github.com/go-zookeeper/zk"
	"strings"
	"sync"
	"time"
)

// quietZKLogger 防止依赖库输出地址/服务元数据；诊断通过发现计数提供。
type quietZKLogger struct{}

func (quietZKLogger) Printf(string, ...interface{}) {}

// zookeeperRegistry 复用本实例独占只读会话；超时关闭该会话，避免无界阻塞goroutine。
type zookeeperRegistry struct {
	options DiscoveryOptions // 固定目录与认证设置。
	root    string           // Java注册节点的目录根。
	mu      sync.Mutex       // 保护会话与关闭状态。
	active  *zk.Conn         // 正常刷新复用的独占会话。
	closed  bool             // 禁止关闭后重新连接。
}

// newZookeeperRegistry 延迟建连，首次Refresh负责带期限初始化。
func newZookeeperRegistry(o DiscoveryOptions, p string) *zookeeperRegistry {
	return &zookeeperRegistry{options: o, root: "/reconcile/" + o.directory(p)}
}

// Discover 读取平台临时节点，不创建节点；deadline取消时关闭原生会话中断等待。
func (r *zookeeperRegistry) Discover(ctx context.Context) (result []ServiceInstance, resultErr error) {
	r.mu.Lock()
	if r.closed {
		r.mu.Unlock()
		return nil, errors.New("ZooKeeper registry closed")
	}
	conn := r.active
	r.mu.Unlock()
	var events <-chan zk.Event
	var err error
	fresh := conn == nil
	if fresh {
		conn, events, err = zk.Connect(strings.Split(r.options.ServerAddress, ","), 5*time.Second, zk.WithLogger(quietZKLogger{}), zk.WithMaxBufferSize(maxRegistryBytes))
		if err != nil {
			return nil, errors.New("ZooKeeper connection failed")
		}
		r.mu.Lock()
		if r.closed {
			r.mu.Unlock()
			conn.Close()
			return nil, errors.New("ZooKeeper registry closed")
		}
		r.active = conn
		r.mu.Unlock()
	}
	stop := context.AfterFunc(ctx, func() { r.invalidate(conn) })
	defer func() {
		stop()
		if resultErr != nil || ctx.Err() != nil {
			r.invalidate(conn)
		}
	}()
	if fresh {
		connected := false
		for !connected {
			select {
			case <-ctx.Done():
				return nil, errors.New("ZooKeeper connection timeout")
			case event, ok := <-events:
				if !ok {
					return nil, errors.New("ZooKeeper connection closed")
				}
				connected = event.State == zk.StateHasSession
			}
		}
		if r.options.Username != "" {
			if err = conn.AddAuth("digest", []byte(r.options.Username+":"+r.options.Password)); err != nil {
				return nil, errors.New("ZooKeeper authentication failed")
			}
		}
	} else if conn.State() != zk.StateHasSession {
		return nil, errors.New("ZooKeeper disconnected")
	}
	children, _, err := conn.Children(r.root)
	if err == zk.ErrNoNode {
		return nil, nil
	}
	if err != nil {
		return nil, errors.New("ZooKeeper listing failed")
	}
	if len(children) > r.options.MaxInstances {
		return nil, errors.New("registry instance limit exceeded")
	}
	found := make([]ServiceInstance, 0, len(children))
	for _, name := range children {
		if !instanceID.MatchString(name) {
			return nil, errors.New("invalid ZooKeeper node")
		}
		raw, _, e := conn.Get(r.root + "/" + name)
		if e == zk.ErrNoNode {
			continue
		}
		if e != nil {
			return nil, errors.New("ZooKeeper read failed")
		}
		i, e := parseInstance(raw)
		if e != nil {
			return nil, e
		}
		found = append(found, i)
	}
	return found, nil
}

// Close 中断本适配的会话，不影响业务方自己的ZooKeeper客户端。
func (r *zookeeperRegistry) Close() error {
	r.mu.Lock()
	r.closed = true
	conn := r.active
	r.mu.Unlock()
	if conn != nil {
		conn.Close()
	}
	return nil
}

// invalidate 超时或读取失败时摘除本会话，下次后台刷新重新连接并认证。
func (r *zookeeperRegistry) invalidate(conn *zk.Conn) {
	r.mu.Lock()
	if r.active == conn {
		r.active = nil
	}
	r.mu.Unlock()
	conn.Close()
}
