# 独立规则计算算子

本模块只处理输入值、计算参数和输出值，运行依赖仅 Jackson。对账场景、规则计划、任务、数据侧、Spring、SDK、MyBatis 和结果状态都不进入此模块。

| 抽象 | 输入 | 输出 |
|---|---|---|
| ValueTransformer | 单个值、转换参数 | 转换后的 JsonNode |
| ComparisonOperator | 左值、右值、比较参数 | boolean |
| ExpressionOperator | 两个已求值操作数、参数 | 计算后的 JsonNode |
| AggregateOperator | 明细数组、聚合参数 | 聚合后的 JsonNode |

接口保留明确的输入输出类型，不通过 Object 强转统一不同运算。RuleOperatorRegistry 管理四类目录，支持启动时注册和冻结；无 Spring 时可独立使用。既有 Java 包名保留，避免服务端扩展修改 import。

```java
RuleOperatorRegistry operators = new RuleOperatorRegistry().freeze();
JsonNode options = JsonNodeFactory.instance.objectNode();
JsonNode total = operators.expression("ADD")
    .evaluate(IntNode.valueOf(3), IntNode.valueOf(1), options);
boolean allowed = operators.comparison("LTE")
    .compare(total, IntNode.valueOf(3), options);
```

单独依赖 validation-rule-operators 即可执行上述计算。平台通过 validation-engine 间接依赖本模块，平台的 RuleOperatorConfiguration 负责发现 Spring Bean；普通业务 SDK 无需引入或执行算子。

```text
validation-server：调度、Spring 注册、结果保存
        ↓
validation-engine：任务上下文组装、模式编排、结果转换
        ↓
validation-rule-operators：复杂取值与执行限制、纯值计算、默认算子、扩展接口、注册目录
        ↓
Jackson
```

缺少输入时抛 MissingRuleInputException，平台引擎将其转换为 UNCOMPARABLE；算子本身不返回 PASS/DIFF 或写数据库。直接使用低层算子时，调用者负责输入类型与集合大小限制；ValueResolver 提供统一入口检查，平台 RuleEvaluation 委托它解析取值。算子实现必须只读、线程安全且有限耗时。

独立构建验证：`mvn -pl validation-rule-operators -am test`。

## 算子明细与复杂取值

OperatorDefinition/OperatorParameter 描述名称、输入输出和参数，RuleOperatorRegistry.catalog() 查询实际目录。ValueResolver 在本模块中独立解释嵌套对象、固定下标、集合 FILTER/PROJECT/FLATTEN 与聚合表达式，不依赖任务协议。平台 RuleEvaluation 仅负责把计算结果转换为校验结果。

复杂配置与边界见 [算子明细与复杂取值](../docs/算子明细与复杂取值.md)。新增内置 ALL/ANY 用于非空布尔数组的量化判断。
