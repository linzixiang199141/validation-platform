package io.reconcile.discovery;

import java.util.List;

/** 平台服务目录 SPI；一次客户端只属于一个协议和服务维度。 */
public interface RegistryClient extends AutoCloseable {
  /** 注册一个进程实例；必须在对应监听启动成功后调用。 */
  void register(ServiceInstance instance) throws Exception;
  /** 续约或心跳；失败必须抛异常，不能伪报健康。 */
  void renew(ServiceInstance instance) throws Exception;
  /** 只删除当前进程的注册记录，关闭监听前调用。 */
  void deregister(ServiceInstance instance) throws Exception;
  /** 返回当前健康实例；空列表与查询失败的语义不同。 */
  List<ServiceInstance> discover() throws Exception;
  /** 释放该适配器拥有的资源，不关闭业务其他客户端。 */
  void close() throws Exception;
}
