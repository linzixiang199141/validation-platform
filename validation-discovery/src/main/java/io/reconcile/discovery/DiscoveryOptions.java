package io.reconcile.discovery;
/** 纯 Java 的服务发现配置；Spring 使用对应属性绑定，凭据从部署配置注入。 */
public final class DiscoveryOptions {
  /** 地址模式；默认直连，保留已有部署行为。 */
  private DiscoveryMode mode = DiscoveryMode.DIRECT;
  /** 注册中心类型；直连时必须留空。 */
  private RegistryType type = null;
  /** 注册中心连接地址；不是业务服务地址。 */
  private String serverAddress = null;
  /** 服务逻辑名称，客户端与服务端一致。 */
  private String serviceName = "reconcile-evidence";
  /** 环境隔离名称；Nacos 使用实际 namespace ID。 */
  private String namespace = "default";
  /** 资源分组，不作为租户授权依据。 */
  private String group = "DEFAULT_GROUP";
  /** 注册中心用户名，禁止记录到日志。 */
  private String username = null;
  /** 注册中心密码，禁止记录到日志。 */
  private String password = null;
  /** Consul ACL 或 etcd 认证 token；禁止日志输出。 */
  private String token = null;
  /** 注册请求及首次连接超时，毫秒。 */
  private int timeoutMs = 3000;
  /** 客户端地址刷新及服务端续约间隔，毫秒。 */
  private int refreshMs = 5000;
  /** 注册租约或健康心跳期限，秒。 */
  private int leaseSeconds = 30;
  /** 注册中心故障时旧地址允许使用的最长时间；0 表示首次失败即禁用缓存。 */
  private long maxStaleMs = 30000L;
  /** 单服务最大实例数，防止无界地址和客户端缓存。 */
  private int maxInstances = 256;
  /** 服务端公布给客户端的真实地址；不能使用通配监听地址。 */
  private String advertiseHost = null;
  /** 服务端注册地址端口；0 使用实际监听端口。 */
  private int advertisePort = 0;
  /** HTTP/gRPC 网络连接是否启用 TLS；两端配置必须一致。 */
  private boolean secure = false;
  /** Tars 平台 Node 服务地址；原生 Tars 服务端心跳使用。 */
  private String nodeAddress = null;
  /** Tars 平台预部署的 application。 */
  private String application = null;
  /** Tars 平台预部署的 serverName。 */
  private String serverName = null;
  /** 读取地址模式；默认直连，保留已有部署行为。 */
  public DiscoveryMode getMode() {
    return mode;
  }
  /** 设置地址模式；默认直连，保留已有部署行为。 */
  public void setMode(DiscoveryMode value) {
    mode = value;
  }
  /** 读取注册中心类型；直连时必须留空。 */
  public RegistryType getType() {
    return type;
  }
  /** 设置注册中心类型；直连时必须留空。 */
  public void setType(RegistryType value) {
    type = value;
  }
  /** 读取注册中心连接地址；不是业务服务地址。 */
  public String getServerAddress() {
    return serverAddress;
  }
  /** 设置注册中心连接地址；不是业务服务地址。 */
  public void setServerAddress(String value) {
    serverAddress = value;
  }
  /** 读取服务逻辑名称，客户端与服务端一致。 */
  public String getServiceName() {
    return serviceName;
  }
  /** 设置服务逻辑名称，客户端与服务端一致。 */
  public void setServiceName(String value) {
    serviceName = value;
  }
  /** 读取环境隔离名称；Nacos 使用实际 namespace ID。 */
  public String getNamespace() {
    return namespace;
  }
  /** 设置环境隔离名称；Nacos 使用实际 namespace ID。 */
  public void setNamespace(String value) {
    namespace = value;
  }
  /** 读取资源分组，不作为租户授权依据。 */
  public String getGroup() {
    return group;
  }
  /** 设置资源分组，不作为租户授权依据。 */
  public void setGroup(String value) {
    group = value;
  }
  /** 读取注册中心用户名，禁止记录到日志。 */
  public String getUsername() {
    return username;
  }
  /** 设置注册中心用户名，禁止记录到日志。 */
  public void setUsername(String value) {
    username = value;
  }
  /** 读取注册中心密码，禁止记录到日志。 */
  public String getPassword() {
    return password;
  }
  /** 设置注册中心密码，禁止记录到日志。 */
  public void setPassword(String value) {
    password = value;
  }
  /** 读取Consul ACL 或 etcd 认证 token；禁止日志输出。 */
  public String getToken() {
    return token;
  }
  /** 设置Consul ACL 或 etcd 认证 token；禁止日志输出。 */
  public void setToken(String value) {
    token = value;
  }
  /** 读取注册请求及首次连接超时，毫秒。 */
  public int getTimeoutMs() {
    return timeoutMs;
  }
  /** 设置注册请求及首次连接超时，毫秒。 */
  public void setTimeoutMs(int value) {
    timeoutMs = value;
  }
  /** 读取客户端地址刷新及服务端续约间隔，毫秒。 */
  public int getRefreshMs() {
    return refreshMs;
  }
  /** 设置客户端地址刷新及服务端续约间隔，毫秒。 */
  public void setRefreshMs(int value) {
    refreshMs = value;
  }
  /** 读取注册租约或健康心跳期限，秒。 */
  public int getLeaseSeconds() {
    return leaseSeconds;
  }
  /** 设置注册租约或健康心跳期限，秒。 */
  public void setLeaseSeconds(int value) {
    leaseSeconds = value;
  }
  /** 读取注册中心故障时旧地址允许使用的最长时间；0 表示首次失败即禁用缓存。 */
  public long getMaxStaleMs() {
    return maxStaleMs;
  }
  /** 设置注册中心故障时旧地址允许使用的最长时间；0 表示首次失败即禁用缓存。 */
  public void setMaxStaleMs(long value) {
    maxStaleMs = value;
  }
  /** 读取单服务最大实例数，防止无界地址和客户端缓存。 */
  public int getMaxInstances() {
    return maxInstances;
  }
  /** 设置单服务最大实例数，防止无界地址和客户端缓存。 */
  public void setMaxInstances(int value) {
    maxInstances = value;
  }
  /** 读取服务端公布给客户端的真实地址；不能使用通配监听地址。 */
  public String getAdvertiseHost() {
    return advertiseHost;
  }
  /** 设置服务端公布给客户端的真实地址；不能使用通配监听地址。 */
  public void setAdvertiseHost(String value) {
    advertiseHost = value;
  }
  /** 读取服务端注册地址端口；0 使用实际监听端口。 */
  public int getAdvertisePort() {
    return advertisePort;
  }
  /** 设置服务端注册地址端口；0 使用实际监听端口。 */
  public void setAdvertisePort(int value) {
    advertisePort = value;
  }
  /** 读取HTTP/gRPC 网络连接是否启用 TLS；两端配置必须一致。 */
  public boolean isSecure() {
    return secure;
  }
  /** 设置HTTP/gRPC 网络连接是否启用 TLS；两端配置必须一致。 */
  public void setSecure(boolean value) {
    secure = value;
  }
  /** 读取Tars 平台 Node 服务地址；原生 Tars 服务端心跳使用。 */
  public String getNodeAddress() {
    return nodeAddress;
  }
  /** 设置Tars 平台 Node 服务地址；原生 Tars 服务端心跳使用。 */
  public void setNodeAddress(String value) {
    nodeAddress = value;
  }
  /** 读取Tars 平台预部署的 application。 */
  public String getApplication() {
    return application;
  }
  /** 设置Tars 平台预部署的 application。 */
  public void setApplication(String value) {
    application = value;
  }
  /** 读取Tars 平台预部署的 serverName。 */
  public String getServerName() {
    return serverName;
  }
  /** 设置Tars 平台预部署的 serverName。 */
  public void setServerName(String value) {
    serverName = value;
  }
  /** 构造独立快照，防止运行中修改配置绕过启动校验。 */
  public DiscoveryOptions copy() {
    DiscoveryOptions c = new DiscoveryOptions();
    c.mode = mode;
    c.type = type;
    c.serverAddress = serverAddress;
    c.serviceName = serviceName;
    c.namespace = namespace;
    c.group = group;
    c.username = username;
    c.password = password;
    c.token = token;
    c.timeoutMs = timeoutMs;
    c.refreshMs = refreshMs;
    c.leaseSeconds = leaseSeconds;
    c.maxStaleMs = maxStaleMs;
    c.maxInstances = maxInstances;
    c.advertiseHost = advertiseHost;
    c.advertisePort = advertisePort;
    c.secure = secure;
    c.nodeAddress = nodeAddress;
    c.application = application;
    c.serverName = serverName;
    return c;
  }
  /** 生成只包含服务维度的目录键，不包含认证凭据。 */
  public String directory(TransportProtocol protocol) {
    return namespace
        + "--"
        + group
        + "--"
        + serviceName
        + "--"
        + protocol.wire().name().toLowerCase(java.util.Locale.ROOT);
  }
}
