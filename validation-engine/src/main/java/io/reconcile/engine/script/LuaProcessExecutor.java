package io.reconcile.engine.script;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.spi.RuleExecutor;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** 平台 Lua 子进程执行器；每任务独立 JVM/堆/超时，不加载 Java、文件、网络、包管理 Lua 库。 */
public final class LuaProcessExecutor implements RuleExecutor {
  /** 将不可变任务输入交给隔离进程，超时强制终止；生产环境还应加容器资源配额。 */
  public CheckResult execute(ValidationTask task, CheckSpec rule) throws Exception {
    String script = rule.params.path("script").asText();
    if (script.isEmpty() || script.length() > 16384)
      throw new IllegalArgumentException("Script size invalid");
    long timeout = Math.max(1, Math.min(2000, task.deadlineAt - System.currentTimeMillis()));
    String body = Json.write(task);
    if (body.length() > 1024 * 1024) throw new IllegalArgumentException("Script input too large");
    Path dir = Files.createTempDirectory("reconcile-lua-");
    Process process = null;
    try {
      Path input = dir.resolve("input.json"),
          output = dir.resolve("result.json"),
          errors = dir.resolve("stderr");
      Files.write(input, body.getBytes("UTF-8"));
      String cp =
          System.getProperty("reconcile.script.classpath", System.getProperty("java.class.path"));
      process =
          new ProcessBuilder(
                  System.getProperty("java.home") + "/bin/java",
                  "-Xmx64m",
                  "-Xss512k",
                  "-cp",
                  cp,
                  LuaWorkerMain.class.getName(),
                  input.toString(),
                  rule.checkId,
                  output.toString())
              .redirectOutput(dir.resolve("stdout").toFile())
              .redirectError(errors.toFile())
              .start();
      if (!process.waitFor(timeout, TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        return CheckResult.of(rule.checkId, CheckStatus.ERROR, "SCRIPT_TIMEOUT");
      }
      if (process.exitValue() != 0 || !Files.exists(output))
        return CheckResult.of(rule.checkId, CheckStatus.ERROR, "SCRIPT_PROCESS_ERROR");
      if (Files.size(output) > 65536) throw new IllegalArgumentException("Script output too large");
      return Json.read(new String(Files.readAllBytes(output), "UTF-8"), CheckResult.class);
    } finally {
      if (process != null && process.isAlive()) {
        process.destroyForcibly();
        process.waitFor(1, TimeUnit.SECONDS);
      }
      try (java.util.stream.Stream<Path> files = Files.list(dir)) {
        files.forEach(
            p -> {
              try {
                Files.deleteIfExists(p);
              } catch (IOException ignored) {
              }
            });
      }
      Files.deleteIfExists(dir);
    }
  }
}
