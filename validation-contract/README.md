# 语言无关采集协议

本模块提供可分发的协议资源，不包含客户端运行时、规则执行器或业务数据库。Java 服务端将这些资源作为只读固定路径公开。

## 一、下载与用途

| 契约 | 内容 | 服务端路径 |
|---|---|---|
| [OpenAPI](/contracts/openapi.json) | POST /evidence、Bearer 认证、字段、回执和错误状态 | `/contracts/openapi.json` |
| [JSON Schema](/contracts/evidence.schema.json) | 采集事件结构及基础约束 | `/contracts/evidence.schema.json` |
| [共享验收样例](/contracts/conformance-vectors.json) | 字段映射、摘要、采样和签名标准输入输出 | `/contracts/conformance-vectors.json` |

仅这三个 GET 路径公开；上报、配置发布、结果查询仍使用原有认证。资源随平台构建发布。OpenAPI 只覆盖业务上报接口，不提供管理员权限。

## 二、身份、事件与归组

| 字段 | 明确定义 |
|---|---|
| `appId` | 对账计划的归属应用，两侧使用同一个值；发送来源由认证身份决定 |
| `sceneId` / `planId` | 已发布的场景及规则计划；客户端不携带或执行比对规则 |
| `runId` | 本次运行批次；两侧一致，重验新批次使用新值 |
| `stage` | 本次采集的数据阶段，双边必须一致；如 CALCULATION 或 COMMITTED |
| `side` | 本事件的数据侧，由计划授权，例如 BASELINE、CANDIDATE |
| `matchKey` | 同一业务操作在两侧的共同关联键，不能直接使用各自新生成的随机 ID |
| `eventId` | 一次观测的幂等标识，失败重试沿用，不等于 matchKey |
| `observedAt` | 采集当时的 Unix 毫秒时间，重试不刷新 |
| `input` / `result` / `evidence` | 显式输入快照、真实结果、规则所需依据；只采必要字段 |
| `executionError` | 执行失败标记；不要包含密钥或敏感异常正文 |
| `tenantId` | 可选声明；不能代替服务端可信身份解析与租户授权 |

归组维度是可信租户与 `appId + sceneId + planId + runId + stage + matchKey`。两侧来源应用不同也必须使用同一计划归属 appId。`sources` 决定每个 side 允许哪个来源身份上报。

HTTP 200 回执 `id` 为 caseId，`status` 是 ACCEPTED 或 DUPLICATE，只表示平台接收；最终一致/差异/缺边须查看对账结果。

## 三、可移植关联键

双方将各自字段路径映射到相同别名。例如 Java 的 `/requestId` 与 Python 的 `/args/0/bizRequestNo` 都映射为 `operation`。对别名到值的对象按 Java UTF-16 字段顺序排序，使用兼容字符串转义的紧凑 UTF-8 JSON，计算 SHA-256 小写十六进制。

无转换时仅允许字符串、整数、布尔；STRING 将这些值转为文本；DECIMAL 接收精确字符串/整数并消除指数、尾零与负零。Python Decimal 可使用 DECIMAL 转换。浮点数不能用于关联键，金额使用十进制字符串。缺字段、null、空字符串、对象与数组不能作为键值。数组可通过 JSON Pointer 下标提取标量。

这是一组兼容现有 Java 的键规则，不是任意 JSON 的跨语言规范化标准。字符串不做隐式 Unicode 归一化。`matchKey` 上限按 Java UTF-16 的 512 个编码单元校验；JSON Schema maxLength 不能单独表达该限制。

同 appId、sceneId、matchKey 与采样比例使用共同摘要分桶，确保双侧采样一致。公开样例包含 RPC 签名测试数据，但本次 Python SDK 仅实现 HTTP Bearer 上报，不支持 RPC 签名传输。

## 四、失败与兼容边界

网络错误、429、5xx 可有限重试；401/403 修正身份，409 排查重复 ID 内容冲突，422 修正字段，413 缩减报文。业务应用不自动重试配置错误。

SDK 正文限制 1 MiB，平台规范化后的事件也限制 1 MiB；HTTP 原始正文另有 2 MiB 上限。SDK 校验不替代服务端权限、计划、字段及大小校验。

新增非 Java SDK 必须先运行相同验收样例，再执行真实服务端双边联调。OpenAPI 生成客户端只解决传输模型，不自动提供关联键、采样、幂等重试和异步队列。

接入流程：[跨语言接入](../docs/跨语言接入.md)；首个实现：[Python SDK](../validation-sdk-python/README.md)。

Go 实现：[validation-sdk-go](../validation-sdk-go/README.md)，与 Java/Python 消费同一套共享验收样例。
