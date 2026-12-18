package io.reconcile.rpc.discovery;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import java.util.*;

/** 根据后台更新的实例快照选址，复用有界客户端；在途调用完成后关闭摘除实例。 */
public final class DiscoveryRpcClient implements ManagedEvidenceRpc {
  /** 后台维护的地址目录，请求线程只从本地快照取地址。 */
  private final InstanceDirectory directory;
  /** 当前协议的原生客户端构造插件。 */
  private final RpcClientProvider provider;
  /** 允许缓存或返回的最大实例数，避免无界资源增长。 */
  private final int timeout, max;
  /** 按实例身份缓存的连接集合；实例摘除后延迟释放在途连接。 */
  private final Map<String, Entry> clients = new LinkedHashMap<>();
  /** 资源是否已关闭，用于禁止关闭后的调用并保证幂等释放。 */
  private boolean closed;
  /** 连接引用计数；不持锁执行远程请求，支持并发上报。 */
  private static final class Entry {
    final EvidenceRpc client;
    int users;
    boolean retired;

    Entry(EvidenceRpc c) {
      client = c;
    }
  }

  /** 固定此组件所需的依赖与配置；资源所有权遵循所属客户端或 Spring 生命周期。 */
  public DiscoveryRpcClient(
      InstanceDirectory directory, RpcClientProvider provider, int timeout, int max) {
    this.directory = directory;
    this.provider = provider;
    this.timeout = timeout;
    this.max = max;
  }

  /** 生成连接缓存键，实例 ID、地址、别名和 TLS 任意变化都创建新连接。 */
  private String key(ServiceInstance i) {
    return i.id + "/" + i.authority() + "/" + i.alias + "/" + i.secure;
  }
  /** 只对一次请求选择一个实例，重试交给上层 SDK 并沿用同一事件 ID。 */
  public String submit(String envelope) {
    ServiceInstance selected = directory.select();
    Entry entry;
    synchronized (this) {
      if (closed) throw new IllegalStateException("RPC discovery client closed");
      Set<String> current = new HashSet<>();
      for (ServiceInstance i : directory.snapshot()) current.add(key(i));
      Iterator<Map.Entry<String, Entry>> it = clients.entrySet().iterator();
      while (it.hasNext()) {
        Map.Entry<String, Entry> e = it.next();
        if (!current.contains(e.getKey())) {
          it.remove();
          retire(e.getValue());
        }
      }
      String k = key(selected);
      entry = clients.get(k);
      if (entry == null) {
        if (clients.size() >= max) throw new IllegalStateException("RPC connection limit exceeded");
        try {
          entry = new Entry(provider.direct(selected, timeout));
        } catch (Exception e) {
          throw new IllegalStateException("Cannot create discovered RPC client", e);
        }
        clients.put(k, entry);
      }
      entry.users++;
    }
    try {
      return entry.client.submit(envelope);
    } finally {
      synchronized (this) {
        entry.users--;
        if (entry.retired && entry.users == 0) closeClient(entry.client);
      }
    }
  }

  /** 标记连接待释放；仍有在途请求时延后关闭，防止中断上报。 */
  private void retire(Entry e) {
    e.retired = true;
    if (e.users == 0) closeClient(e.client);
  }
  /** 释放支持 AutoCloseable 的原生代理，不关闭调用方共享对象。 */
  static void closeClient(EvidenceRpc client) {
    if (client instanceof AutoCloseable)
      try {
        ((AutoCloseable) client).close();
      } catch (Exception ignored) {
      }
  }

  /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
  public void close() {
    synchronized (this) {
      if (closed) return;
      closed = true;
      for (Entry e : clients.values()) retire(e);
      clients.clear();
    }
    directory.close();
  }
}
