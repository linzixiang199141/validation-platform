# SDK 接入

首次接入先阅读 [业务系统接入指南](业务系统接入指南.md)，按步骤完成场景发布、依赖配置、采集与联调。本文提供进阶配置说明。

业务侧只配置采集、关联和传输，无需实现 `RuleValidator`，无需声明 `ValidatorRegistry` 或校验服务 Bean。单边验证也一样：将实际结果及当时的校验依据上报，由平台规则计算预期并生成结果。所有内置规则、脚本和 Java 扩展均在服务端执行。规则发布示例见 [平台规则](平台规则.md)。

## 选择接入方式

| 方式 | 使用方修改 | 适用位置 |
|---|---|---|
| 注解 AOP | 公共入口加作用域注解，双边方法加采集注解 | Spring 管理的限额限次方法 |
| 配置式 AOP | 配置类名、方法签名、绑定；业务方法不加注解 | 能定位稳定 Bean 方法的现有系统 |
| 显式 SDK | 调用 Collector.capture | 需要额外计算依据、非 Spring 或特殊时机 |
| 已有消息 | 消费端把消息映射为结果事件，保留稳定消息 ID | 复用现有 ROCKETMQ 数据，避免主流程改造 |
| 已有查询/批量结果 | 调用方取数后逐条 capture | 回填与补偿；SDK 不主动扫业务库 |
| 直接 RocketMQ/HTTP | 按 EvidenceEvent 协议上报 | 不希望引入采集 AOP 的应用 |

关联键获取支持 CONTEXT 和 RULE；比对规则在平台配置。注解采集不会自动调用新逻辑，也不会自动隔离写操作。

## 普通 Spring XML

引入 `io.reconcile:validation-spring:1.0.0-SNAPSHOT`。该模块只依赖采集 SDK 和普通 Spring，不带 Boot、Web 容器、MyBatis 或数据源。

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-spring</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

在业务父工程用 dependencyManagement 固定现有 Spring 全家桶版本。提供 `reconcile.json`，格式见 `validation-examples/src/main/resources/reconcile.json`。

```xml
<bean id="collectionOptions"
      class="io.reconcile.spring.config.CollectionOptionsLoader"
      factory-method="load">
  <constructor-arg value="classpath:reconcile.json"/>
</bean>

<!-- platformClient 为配置好服务地址、应用令牌和超时的 HttpJsonClient。 -->
<bean id="evidenceTransport" class="io.reconcile.sdk.transport.HttpEvidenceTransport">
  <constructor-arg ref="platformClient"/>
  <constructor-arg value="/evidence"/>
</bean>

<import resource="classpath:META-INF/reconcile/collection.xml"/>
```

只在主 Spring 容器导入一次。Spring MVC 的 DispatcherServlet 子容器不重复导入，业务服务 Bean 应由拥有 Advisor 的容器创建。已有自动代理创建器时，可直接声明 Collector/Publisher/CaptureAdvisor 三个 Bean，复用原有代理创建器，避免重复代理。

## 普通 Spring Java 配置

使用相同 `validation-spring` 依赖：

```java
@Configuration
@Import(CollectionConfiguration.class)
public class AppCollectionConfiguration {
    @Bean
    public CollectionOptions collectionOptions() throws IOException {
        return CollectionOptionsLoader.load(
            new ClassPathResource("reconcile.json"));
    }

    @Bean
    public EvidenceTransport evidenceTransport(HttpJsonClient platformClient) {
        return new HttpEvidenceTransport(platformClient, "/evidence");
    }
}
```

XML 与 Java 配置选择一种，不要同时导入。兼容性测试使用 JDK 8；为了允许 Spring 3.2 扫描，Spring 接入模块编译为 Java 7 字节码，但整个 SDK 运行环境仍要求 Java 8。

## Spring Boot

引入 `io.reconcile:validation-spring-boot-starter:1.0.0-SNAPSHOT`，提供一个 EvidenceTransport Bean：

```yaml
reconcile:
  enabled: true
  config: classpath:reconcile.json
```

```java
@Bean
public EvidenceTransport evidenceTransport(HttpJsonClient platformClient) {
    return new HttpEvidenceTransport(platformClient, "/evidence");
}
```

starter 自动创建 Collector、关联解析器、发送队列和 Advisor。默认不开启，开启但缺少发送通道会启动失败，避免业务误认为已接入。也可自行提供 CollectionOptions 或 ReconcileKeyResolver Bean 替换默认行为。当前交付验证 Boot 2.7/JDK 8；未声称兼容 Boot 3/4。

## 上下文关联：新老逻辑共享一个键

```java
@ReconcileScope(scene = "LIMIT_CHECK")
public LimitResult check(LimitInput snapshot) {
    shadowExecutor.execute(() -> newLimitService.calculate(snapshot));
    return oldLimitService.calculate(snapshot);
}

// oldLimitService 是独立 Spring Bean。
@ReconcileCapture(binding = "limit-old")
public LimitResult calculate(LimitInput snapshot) { ... }

// newLimitService 是另一个独立 Spring Bean。
@ReconcileCapture(binding = "limit-new")
public NewLimitResult calculate(LimitInput snapshot) { ... }
```

`shadowExecutor` 使用 `new ContextAwareExecutor(existingExecutor)`，内部采用阿里 TransmittableThreadLocal（TTL）。SDK 已携带 TTL 依赖，无需安装 Java Agent。任务提交时捕获关联键，执行时恢复，结束或异常时还原工作线程原值。业务需在两边分流前固定当时已用次数和配置，避免新老读取不同时间的数据。

普通 Spring / Spring MVC 和 Spring Boot 使用相同的 Bean 配置：

```java
@Bean(name = "shadowExecutor")
public Executor shadowExecutor(@Qualifier("businessExecutor") Executor businessExecutor) {
    return new ContextAwareExecutor(businessExecutor);
}
```

`businessExecutor` 是使用方已有的线程池 Bean，其容量、拒绝策略和关闭由使用方管理。普通 Spring XML 也可以直接构造包装器：

```xml
<bean id="shadowExecutor" class="io.reconcile.sdk.context.ContextAwareExecutor">
    <constructor-arg ref="businessExecutor"/>
</bean>
```

需要 `submit/Callable/Future` 时使用 TTL 的 ExecutorService 包装入口：

```java
ExecutorService shadowPool = TtlExecutors.getTtlExecutorService(existingExecutorService);
try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
    Future<NewLimitResult> candidate = shadowPool.submit(
        () -> newLimitService.calculate(snapshot));
}
```

`CompletableFuture.supplyAsync/runAsync` 必须显式传入包装后的执行器。Spring `@Async` 指定 `@Async("shadowExecutor")` 并启用异步代理。异步方法需经过 Spring 代理调用；类内自调用不会触发异步代理。TTL 在每次实际提交时捕获上下文，延后触发的回调不能假定保留最初注册时的上下文。

关联上下文只放不可变的场景 ID 和关联键。SDK 禁用了新建线程时的隐式继承，所有跨线程关联都经包装后的任务传播；直接使用原线程池或 `new Thread` 不在本接入方式的传播范围内。包装器同时传播应用中其他 TTL 变量，其可变对象需要业务自行处理快照。

跨 HTTP/ROCKETMQ 用 `ContextCarrier.inject(headers)` 写入专用附件，在接收端通过 `try (CorrelationScope scope = ContextCarrier.restore(headers))` 恢复。过滤器/监听器需接到实际框架入口；ThreadLocal 不会自行跨进程传播。

一个入口若有多个独立限次项，需要每项单独作用域或使用含 itemId 的规则键，不能将同侧多个终态结果塞进同一个实例。

## 规则关联：双边无法传上下文

以下字段仅演示映射方式，按业务实际 DTO 配置：

```json
{
  "bindingId": "limit-old",
  "appId": "trade-source",
  "sceneId": "LIMIT_CHECK",
  "planId": "limit-config",
  "runId": "default",
  "side": "BASELINE",
  "stage": "CALCULATION",
  "correlationMode": "RULE",
  "keyPaths": {
    "operation": "/args/0/requestId",
    "item": "/args/0/limitRuleId"
  },
  "keyTransforms": {"operation": "STRING"},
  "resultPath": "/result",
  "contextPath": "/context",
  "sampleRate": 1.0
}
```

新侧可分别映射 `/args/0/bizRequestNo` 和 `/args/0/ruleCode`，但统一名称仍是 `operation/item`。SDK 对规范化对象计算摘要。字段为空/缺失/对象值会失败并增加 captureFailed，不能生成随机键掩盖关联失败。

JSON Pointer 遵循 `/字段/子字段`，不是 SpEL，不执行任意方法；`STRING/DECIMAL` 为显式键类型转换。复杂查库映射可自定义 ReconcileKeyResolver，但它只解析关联键，不做结果校验。

## 无注解 AOP

在同一 reconcile.json 增加完整方法签名；以下包名需要替换成真实业务类名：

```json
{
  "scopes": {
    "com.example.limit.LimitFacade#check(com.example.limit.LimitInput)": "LIMIT_CHECK"
  },
  "methods": {
    "com.example.limit.OldLimitService#calculate(com.example.limit.LimitInput)": {
      "binding": "limit-old", "timing": "RETURN"
    },
    "com.example.limit.NewLimitService#calculate(com.example.limit.LimitInput)": {
      "binding": "limit-new", "timing": "RETURN"
    }
  }
}
```

必须保留前述 bindings 配置。签名含参数类型以区分重载。私有方法、final 方法和同 Bean 的 this 内部调用不能依靠代理采集，需要调整调用边界或使用显式 SDK。SDK 本身不修改业务方法实现。

## 单边新增逻辑与计算依据

```java
Map<String, Object> evidence = new HashMap<>();
evidence.put("usedTimes", usedTimesAtDecision);
evidence.put("requestedTimes", requestedTimes);
evidence.put("limitTimes", configuredLimitAtDecision);

collector.capture("limit-new", new Object[0], actualResult,
                  evidence, null, stableEventId);
```

平台按 `/results/CANDIDATE/evidence/usedTimes` 等路径取值。若直接用 AOP 采集，可把 `contextPath` 配成 `/args/0` 的必要快照或其子字段；生产只保留必要依据，避免整个请求携带无关敏感信息。

## 写入结果与事务

```java
@ReconcileCapture(binding = "limit-committed", timing = CaptureTiming.AFTER_COMMIT)
public PersistResult apply(...) { ... }
```

此绑定的 stage 配为 COMMITTED。切面方法返回时固定快照，Spring 事务提交后才按配置投递（异步入队或同步等待），回滚不发。没有活动事务时记录 captureFailed，不把返回值冒充已提交结果。

若事务与采集在同一方法，事务 Advisor 必须在外层，例如 `@EnableTransactionManagement(order = 0)`，本采集 Advisor order 为 100。也可让外层事务方法调用独立采集 Bean。客户端不提供 Outbox 或消息表，默认提交后使用内存队列发送。可选开启 [文件缓冲](文件缓冲与异步补传.md)，提交后同步落盘再后台补传；业务提交与落盘之间仍有崩溃漏报窗口。单轮发送按配置有限重试或降级；文件模式保留未确认数据并继续后续轮次补传，不进行客户端消息落库和扫表补发。

## 消息和查询接入

`BusinessIngressExamples` 提供可编译示例。RULE 模式从消息/记录提取关联键，消息重投必须复用原始 eventId，并配置 `observedAtPath`（例如 `/args/0/eventTime`）读取消息中稳定的 Unix 毫秒时间；结果和依据也必须保持不变。否则重新采集得到的新时间会使同一个事件内容冲突。查询回填使用“批次+记录标识+侧”的稳定事件标识。

Collector.capture 对未采样请求返回 true，不代表发生发送。已采样请求在默认 ASYNC 模式下返回 true 表示本地接收，不表示平台落库；SYNC 或 CALLER_RUNS 实际执行时返回 true 表示收到传输确认。ROCKETMQ 的确认仍不等于平台落库。已有业务消息若要求消费 ACK 与平台落库一致，消费线程直接调用 EvidenceTransport.send 并确认 ACCEPTED/DUPLICATE 后再 ACK；选择 ROCKETMQ 转发时 Broker 确认也只是下一跳接收。不能把本地排队成功当作端到端可靠确认。

## 采样、异常与容量

- 双边绑定的 appId/sceneId/planId/runId/stage、关联键和 sampleRate 必须一致，side 分别配置。
- SDK 按稳定关联键确定性采样，灰度采用哪套业务结果由使用方流量逻辑决定，SDK 不自动切换业务。
- 默认 ASYNC + DROP_AND_COUNT：编排队列满时返回 false，增加 dropped 和 failed；可以配置 CALLER_RUNS，由提交线程执行投递编排并等待结果。
- 采集根及完整事件默认各不超过 1 MiB、嵌套不超过 32 层，可调低上限。超限整条拒绝；最大重试次数和投递等待时间均有限，失败记录指标，不输出业务 payload。
- 入口声明可通过平台 `/cases/open` 完成，用于检测全部结果缺失；当前 AOP 默认只上报结果，没有自动发送入口声明。未声明且两边都没上报的平台无法发现该样本。
- 指标：queued 本地排队、delivered 通道确认、failed 最终丢弃、fallback 降级次数、captureFailed 采集/关联失败。将这些计数接到使用方现有监控。


## 上报模式与线程池策略

配置放在 `reconcile.json` 顶层。普通 Spring XML、Java 配置、Spring Boot 使用同一套字段；工作台“样例与采集配置 → 采集隔离与上报”可以配置并生成它们。旧配置缺少这些字段时采用默认值。

```json
{
  "deliveryMode": "ASYNC",
  "overflowPolicy": "DROP_AND_COUNT",
  "workerThreads": 2,
  "queueCapacity": 1024,
  "sendAttempts": 3,
  "sendTimeoutMs": 3000,
  "maxSnapshotBytes": 1048576,
  "maxSnapshotDepth": 32,
  "shutdownTimeoutMs": 10000
}
```

以上仅展示投递配置，实际文件保留既有 `bindings`、`methods`、`scopes`。

| 配置项 | 含义与范围 |
|---|---|
| deliveryMode | ASYNC：默认，后台等待发送确认；SYNC：提交线程等待发送确认 |
| overflowPolicy | 仅 ASYNC 编排队列满时生效。DROP_AND_COUNT：丢弃并计数；CALLER_RUNS：提交线程执行编排并等待结果 |
| workerThreads | 编排池、传输隔离池各自的固定线程数，1～64；SYNC 不创建编排工作线程 |
| queueCapacity | 两个池各自的队列容量，1～100000 |
| sendAttempts | 最多尝试次数，1～10，首次发送包含在内；同一 eventId 重试使用独立快照 |
| sendTimeoutMs | 开始投递编排后的总等待预算，1～60000ms；包含传输池排队、调用、重试和退避，不含前面的快照和异步编排队列等待 |
| maxSnapshotBytes | 采集根或完整事件序列化的 UTF-8 上限，1024～1048576 字节；达到上限不截断，超限拒绝 |
| maxSnapshotDepth | 序列化对象/数组层数上限，4～128，包含包装层 |
| shutdownTimeoutMs | 关闭时编排队列排空预算，0～60000ms；之后取消剩余任务并计数 |

```mermaid
flowchart TD
    A[业务方法执行一次] --> B[返回时固定关联键和结果快照]
    B --> C{上报时机}
    C -->|RETURN| D{deliveryMode}
    C -->|AFTER_COMMIT| T[事务提交回调]
    T --> D
    C -->|事务回滚或方法失败| X[不发送提交结果]
    D -->|SYNC| S[提交线程编排并等待]
    D -->|ASYNC| Q{编排池能否接受}
    Q -->|能| W[后台线程编排]
    Q -->|队列满| P{overflowPolicy}
    P -->|DROP_AND_COUNT| F[丢弃并计数 返回 false]
    P -->|CALLER_RUNS| S
    W --> N[有界传输池 执行 RocketMQ / HTTP]
    S --> N
    N --> R[确认成功 / 失败 / 总等待超时]
    R --> M[更新投递指标]
```

`CALLER_RUNS` 中的“调用线程”通常是业务请求线程，也可能是事务提交回调或消息消费线程，不特指 Java main 线程。SYNC 和 CALLER_RUNS 均会增加该线程耗时。底层阻塞网络调用仍在传输隔离池；该池饱和直接拒绝并计数，不继续退回业务线程执行网络调用。

Java 配置方式：使用方提供 `CollectionOptions` Bean；XML 导入 `META-INF/reconcile/collection.xml` 读取同一 Bean；Boot 可以使用相同 Bean，也可以通过 `reconcile.config` 指向统一 JSON 文件。这里没有新增 YAML 字段绑定或运行中动态改池能力，修改配置后重建容器/发送器生效。

```java
@Bean
public CollectionOptions collectionOptions() throws IOException {
    CollectionOptions options = CollectionOptionsLoader.load(
        new ClassPathResource("reconcile.json"));
    options.deliveryMode = DeliveryOptions.DeliveryMode.ASYNC;
    options.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    options.workerThreads = 4;
    options.queueCapacity = 2048;
    return options;
}
```

### 业务隔离与时间边界

- AOP 保护采集准备、采集执行和上下文关闭中的普通运行时异常；保留业务原返回对象与原异常。JVM 致命错误不作吞掉承诺。
- 快照必须在业务方法返回时固定，不能把可变入参和返回对象留给后台读取。默认异步隔离的是投递；采集序列化仍有业务线程开销。
- 采样为 0 直接跳过；CONTEXT 模式先按关联键采样再序列化。RULE 模式需要先固定有界采集根以解析关联字段，再做采样，同时兼容自定义解析器读取根内其他字段。
- 字节限制覆盖整个 args/result/context 采集根和完整事件，深度/字节超限拒绝，未额外提供集合元素数限额。Getter 自身的耗时不受发送预算控制，采集对象应使用已计算好的普通 DTO，避免 getter 内查库或触发懒加载。
- 发送超时停止等待并请求取消，不保证强制终止忽略中断的网络客户端，也不代表远端没有接收。不立即以新任务重试该超时事件；配置 RocketMQ/HTTP 原生超时，保证被占用的传输线程最终释放。
- 双池均有界，但 CALLER_RUNS/SYNC 的并发调用者仍由宿主应用管理。传输池耗尽会产生 transportRejected。默认异步、队列满丢弃优先保护业务请求耗时。
- 关闭后的新请求始终拒绝，不触发 CALLER_RUNS。关闭超时会中断仍在执行的任务，未开始的编排任务计入 failed；不承诺在进程退出前全部送达。

### 监控字段

| 指标 | 含义 |
|---|---|
| queued | 成功提交到异步编排池的数量，包含直接分配工作线程的事件，不等于平台接收 |
| synchronous / callerRuns | 显式同步次数 / 异步满队列回退次数，不代表成功 |
| delivered | 编排器在预算内收到传输确认的事件数量 |
| failed | 投递未确认总数，包含拒绝、超时、重试失败和投递快照失败；不含未采样与 prepare 阶段采集失败 |
| dropped | 编排队列满后丢弃数量，failed 的子集 |
| timedOut | 编排等待预算耗尽数量，failed 的子集；远端可能已接收 |
| transportRejected / closedRejected | 传输隔离池拒绝 / 关闭后拒绝数量，failed 的子集 |
| captureFailed / snapshotRejected | 采集失败 / 其中字节或深度超限数量；不能和 failed 简单求和 |
| sampledOut | 正常未采样数量 |
| fallback | 使用备用通道次数，沿用原有降级通道统计 |
| queueSize() / activeTransportCount() | 当前编排队列长度 / 当前执行传输调用数，区分排队和客户端持续占用 |

采集丢弃率、超时率和缺边率一起观察。自动 AOP 不把 publish 返回值抛给业务；需要从 SDK 指标发现上报缺口，不能只看平台 DIFF 数量。

消息实现及部署以 [RocketMQ 接入](ROCKETMQ接入.md) 为准，包含原生客户端、定时消息、确认语义及 HTTP 降级。

OpenFeign、六种 RPC 的独立客户端/服务端模块与租户隔离部署见 [多协议接入与租户隔离](多协议接入与租户隔离.md)。
