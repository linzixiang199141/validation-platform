package io.reconcile.worker;

import io.reconcile.api.support.Json;
import io.reconcile.engine.spi.EvidenceProvider;
import io.reconcile.engine.spi.RuleValidator;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 可选远程执行器内部注册表。按应用、场景和校验器标识隔离；不属于采集 SDK。 */
public final class ValidatorRegistry {
  /** 可选远程规则绑定，保留校验器及可选证据提供者对象。 */
  public static final class Binding {
    /** 可选远程规则的数据补充器；需保留真实时点，不隐式查询当前状态替代快照。 */
    public final EvidenceProvider provider;
    /** 可选远程校验器实例；普通采集接入不需要提供。 */
    public final RuleValidator validator;

    /** 构造Binding，固定所需依赖和运行参数；可选远程规则绑定，保留校验器及可选证据提供者对象。 */
    Binding(EvidenceProvider provider, RuleValidator validator) {
      this.provider = provider;
      this.validator = validator;
    }
  }

  /** 按应用、场景、校验器名称隔离的注册表，防止多个场景串用规则。 */
  private final Map<List<String>, Binding> bindings = new ConcurrentHashMap<>();

  /** 注册执行器或规则绑定；重复/保留名称拒绝，避免启动后静默覆盖。 */
  public void register(String app, String scene, String validatorId, RuleValidator validator) {
    register(app, scene, validatorId, null, validator);
  }

  /** 注册执行器或规则绑定；重复/保留名称拒绝，避免启动后静默覆盖。 */
  public void register(
      String app,
      String scene,
      String validatorId,
      EvidenceProvider provider,
      RuleValidator validator) {
    Json.id(app);
    Json.id(scene);
    Json.id(validatorId);
    Objects.requireNonNull(validator, "validator");
    if (bindings.putIfAbsent(
            Arrays.asList(app, scene, validatorId), new Binding(provider, validator))
        != null) throw new IllegalArgumentException("Duplicate validator registration");
  }

  /** 按应用、场景和规则名称查找唯一绑定，不跨场景自动回退。 */
  public Binding find(String app, String scene, String validatorId) {
    return bindings.get(Arrays.asList(app, scene, validatorId));
  }
}
