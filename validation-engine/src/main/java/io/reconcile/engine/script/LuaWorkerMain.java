package io.reconcile.engine.script;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import java.nio.file.*;
import org.luaj.vm2.*;
import org.luaj.vm2.compiler.LuaC;
import org.luaj.vm2.lib.*;

/** 隔离子进程入口；只向 Lua 暴露 input 数据和受限基础库，脚本必须返回布尔值。 */
public final class LuaWorkerMain {
  /** 工具入口不实例化。 */
  private LuaWorkerMain() {}
  /** 读取固定任务和规则；禁止脚本指定任意输出文件或调用 Java 类。 */
  public static void main(String[] args) throws Exception {
    ValidationTask task =
        Json.read(
            new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8"), ValidationTask.class);
    CheckSpec rule = null;
    for (CheckSpec c : task.checks) if (c.checkId.equals(args[1])) rule = c;
    if (rule == null) throw new IllegalArgumentException("Rule missing");
    CheckResult result;
    try {
      Globals g = new Globals();
      g.load(new BaseLib());
      LuaTable packages = new LuaTable();
      packages.set("loaded", new LuaTable());
      g.set("package", packages);
      g.load(new TableLib());
      g.set("package", LuaValue.NIL);
      // 不装载 JsePlatform、LuajavaLib、PackageLib、io/os/debug/字符串重复等扩展。
      for (String name :
          new String[] {"dofile", "loadfile", "load", "loadstring", "collectgarbage", "print"})
        g.set(name, LuaValue.NIL);
      LoadState.install(g);
      LuaC.install(g);
      g.set("input", convert(Json.tree(task), 0));
      LuaValue value = g.load(rule.params.path("script").asText(), "rule").call();
      if (!value.isboolean()) throw new IllegalArgumentException("Boolean script result required");
      result =
          CheckResult.of(
              rule.checkId,
              value.toboolean() ? CheckStatus.PASS : CheckStatus.FAIL,
              value.toboolean() ? "SCRIPT_PASSED" : "SCRIPT_DIFFERENCE");
      result.actual = Json.tree(value.toboolean());
      result.expected = Json.tree(true);
    } catch (Exception e) {
      result = CheckResult.of(rule.checkId, CheckStatus.ERROR, "SCRIPT_EXECUTION_ERROR");
      result.message = e.getClass().getSimpleName();
    }
    Files.write(Paths.get(args[2]), Json.write(result).getBytes("UTF-8"));
  }
  /** JSON 递归映射到 Lua；数组从 1 开始，缺失/null 为 nil，整数超出安全范围须由规则改用字符串。 */
  private static LuaValue convert(JsonNode n, int depth) {
    if (depth > 32) throw new IllegalArgumentException("Input nesting too deep");
    if (n == null || n.isNull()) return LuaValue.NIL;
    if (n.isBoolean()) return LuaValue.valueOf(n.booleanValue());
    if (n.isNumber()) return LuaValue.valueOf(n.doubleValue());
    if (n.isTextual()) return LuaValue.valueOf(n.asText());
    LuaTable table = new LuaTable();
    if (n.isArray()) {
      for (int i = 0; i < n.size(); i++) table.set(i + 1, convert(n.get(i), depth + 1));
    } else {
      java.util.Iterator<String> names = n.fieldNames();
      while (names.hasNext()) {
        String name = names.next();
        table.set(name, convert(n.get(name), depth + 1));
      }
    }
    return table;
  }
}
