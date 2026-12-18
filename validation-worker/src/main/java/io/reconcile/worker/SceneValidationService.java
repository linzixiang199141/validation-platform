package io.reconcile.worker;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.model.ValidationContext;
import io.reconcile.store.Database;
import io.reconcile.store.repository.RelationalStore;
import io.reconcile.worker.transport.ValidationReportClient;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

/** 可选远程执行器服务。持久任务去重、有限并发执行、执行结果缓存后直接回报；默认平台内置规则无需部署。 */
public final class SceneValidationService implements AutoCloseable {
  /** 组件日志记录器；只输出标识和原因，不输出完整业务快照或密钥。 */
  private static final Logger LOG = Logger.getLogger(SceneValidationService.class.getName());
  /** 可选远程校验器注册表，平台默认规则不依赖业务注册表。 */
  private final ValidatorRegistry registry;
  /** 平台或可选远程执行器的持久层；采集 SDK 不依赖此对象。 */
  private final Database db;
  /** 可选远程任务的关系存储，规则与证据分表保存。 */
  private final RelationalStore store;
  /** 远程校验报告客户端，执行后将结果交回平台统一判定。 */
  private final ValidationReportClient reports;
  /** 远程校验执行池，线程和队列均受容量限制。 */
  private final ThreadPoolExecutor pool;

  /** 构造SceneValidationService，固定所需依赖和运行参数；可选远程执行器服务。持久任务去重、有限并发执行、执行结果缓存后直接回报；默认平台内置规则无需部署。 */
  public SceneValidationService(
      ValidatorRegistry registry,
      Database db,
      ValidationReportClient reports,
      int threads,
      int capacity) {
    this.registry = registry;
    db.requireFlatSchema();
    this.db = db;
    this.store = new RelationalStore(db);
    this.reports = reports;
    this.pool =
        new ThreadPoolExecutor(
            threads,
            threads,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(capacity),
            new ThreadPoolExecutor.AbortPolicy());
  }

  /** 去重固定任务后在有界执行池运行，处理超时/异常并直接回报；回报失败时由上游重投任务。 */
  public ValidationReport execute(ValidationTask incoming) {
    ValidationTask task = Json.copy(incoming, ValidationTask.class);
    Json.id(task.taskId);
    Json.require(task.checks != null && !task.checks.isEmpty(), "Empty task");
    final String digest = Json.digest(task), token = UUID.randomUUID().toString();
    // The server/broker retries duplicate deliveries; SDK does not acknowledge an in-flight
    // duplicate.
    ValidationReport cached =
        db.tx(
            c -> {
              io.reconcile.store.mapper.PlatformSqlMapper mapper =
                  db.mapper(io.reconcile.store.mapper.PlatformSqlMapper.class);
              io.reconcile.store.entity.StorageRows.ExecutionRow existing =
                  mapper.lockExecution(task.taskId);
              if (existing == null) {
                store.insertExecution(
                    task,
                    digest,
                    Math.max(System.currentTimeMillis(), task.deadlineAt) + 10000,
                    token);
                return null;
              }
              Json.require(existing.digest.equals(digest), "Task ID content conflict");
              ValidationReport report = store.executionReport(existing);
              if (report != null) return report;
              int n =
                  mapper.claimExecution(
                      task.taskId,
                      token,
                      Math.max(System.currentTimeMillis(), task.deadlineAt) + 10000,
                      System.currentTimeMillis());
              if (n == 0) throw new ProtocolException(429, "Task already running");
              return null;
            });
    if (cached != null) {
      reports.report(cached);
      return cached;
    }
    long start = System.currentTimeMillis();
    ValidationReport report = ValidationReport.forTask(task);
    for (CheckSpec check : task.checks) {
      CheckResult result;
      long remaining = task.deadlineAt - System.currentTimeMillis();
      if (remaining <= 0) {
        result = CheckResult.of(check.checkId, CheckStatus.ERROR, "VALIDATOR_TIMEOUT");
      } else {
        Future<CheckResult> future = null;
        try {
          future = pool.submit(() -> runCheck(task, check));
          result = future.get(remaining, TimeUnit.MILLISECONDS);
          if (result == null || result.status == null || !check.checkId.equals(result.checkId))
            result = CheckResult.of(check.checkId, CheckStatus.ERROR, "INVALID_CHECK_RESULT");
        } catch (TimeoutException e) {
          if (future != null) future.cancel(true);
          result = CheckResult.of(check.checkId, CheckStatus.ERROR, "VALIDATOR_TIMEOUT");
        } catch (InterruptedException e) {
          if (future != null) future.cancel(true);
          Thread.currentThread().interrupt();
          result = CheckResult.of(check.checkId, CheckStatus.ERROR, "EXECUTION_INTERRUPTED");
        } catch (Exception e) {
          LOG.log(
              Level.WARNING,
              "Validation failed task="
                  + task.taskId
                  + " check="
                  + check.checkId
                  + " type="
                  + e.getClass().getSimpleName());
          result =
              CheckResult.of(
                  check.checkId,
                  CheckStatus.ERROR,
                  e instanceof RejectedExecutionException
                      ? "EXECUTOR_OVERLOADED"
                      : "VALIDATOR_EXECUTION_ERROR");
        }
      }
      report.checks.add(result);
    }
    report.costMs = System.currentTimeMillis() - start;
    db.tx(
        c -> {
          int n = store.completeExecution(report, token);
          if (n != 1) throw new IllegalStateException("Execution lease lost");
          return null;
        });
    // 先提交执行结果缓存，再调用网络；重投任务复用缓存，不建立本地待发消息。
    reports.report(report);
    return Json.copy(report, ValidationReport.class);
  }

  /** 为单规则复制输入，查找对应校验器，补充证据并执行，避免规则之间修改共享数据。 */
  private CheckResult runCheck(ValidationTask task, CheckSpec check) throws Exception {
    ValidationTask isolated = Json.copy(task, ValidationTask.class);
    CheckSpec isolatedCheck = Json.copy(check, CheckSpec.class);
    ValidatorRegistry.Binding binding = registry.find(task.appId, task.sceneId, check.validatorId);
    if (binding == null)
      return CheckResult.of(check.checkId, CheckStatus.ERROR, "VALIDATOR_NOT_FOUND");
    ValidationContext initial = new ValidationContext(isolated, isolatedCheck, null);
    JsonNode evidence = binding.provider == null ? null : binding.provider.collect(initial);
    CheckResult result =
        binding.validator.validate(new ValidationContext(isolated, isolatedCheck, evidence));
    if (result != null && evidence != null) result.evidence = evidence.deepCopy();
    return result;
  }

  /** 停止组件拥有的线程和服务，释放资源；调用方拥有的外部连接由调用方管理。 */
  @Override
  public void close() {
    pool.shutdownNow();
  }
}
