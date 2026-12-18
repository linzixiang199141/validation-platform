# 本地 MySQL 配置与 IDEA 启动

本页面向开发环境，说明配置文件和启动方式，不表示当前机器的数据库或服务已经启动。无需持久化时使用 [H2 演示环境](部署与运行.md)。

## 一、准备数据库

默认连接目标为 `127.0.0.1:3306/validation_platform`，运行用户为 `validation_app`。在自己的本地 MySQL 中创建数据库与运行账号，再对空库执行仓库 `validation-store/src/main/resources/schema-mysql.sql`。已存在数据库先核对结构与迁移脚本，不重复执行空库建表操作。

运行账号按实际需要授予该库的 SELECT、INSERT、UPDATE、DELETE，DDL 使用独立维护账号执行。表说明见 [存储设计](存储设计.md)。

## 二、保存私有配置

在仓库根目录的 `config/application-local.yml` 配置自己的数据库与身份；该文件不作为公共文档发布，不要在问题截图、导出样例或仓库中暴露密码。

```yaml
validation:
  server:
    jdbc-url: ${VALIDATION_JDBC_URL}
    db-user: ${VALIDATION_DB_USER}
    db-password: ${VALIDATION_DB_PASSWORD}
    initialize-schema: false
    tokens:
      admin: ${RECONCILE_ADMIN_TOKEN}
      trade-source: ${RECONCILE_SOURCE_TOKEN}
      trade-target: ${RECONCILE_TARGET_TOKEN}
```

通过运行环境注入实际值。默认 `application.yml` 从仓库根目录导入该文件，因此 IDEA 工作目录也应设为仓库根目录。`example` profile 用于内存 H2，使用第二套启动配置时清除私有文件导入。

## 三、IDEA 启动

导入根 Maven 工程，选择 JDK 8，直接运行 `io.reconcile.server.ServerApplication`。默认端口 9080；确认没有另一个实例占用它。调试监控/RPC 时同时激活所需 Maven profile，具体见 [部署与运行](部署与运行.md)。

- `/studio-vue/`：完整工作台。
- `/studio`：原版配置页面。
- `/studio/docs/index.html`：文档中心。

使用自己配置的管理员令牌连接页面。停止服务使用 IDEA Stop；数据库独立运行，不随服务停止。

## 四、终端启动

```bash
python3 scripts/build-docs.py
mvn -s config/maven-settings.xml -pl validation-server -am -DskipTests package
bash scripts/run-server.sh --server.port=9080
```

运行前配置 JAVA_HOME 指向本机 JDK 8，并注入上述环境变量。前台 Ctrl+C 停止；后台实例按自己的进程管理方式定位和停止，不使用历史文档中的固定 PID。

历史本机联调记录见 [验证记录](验证结果.md)，其中的环境、时间和数据仅代表当时测试，不是当前启动状态。
