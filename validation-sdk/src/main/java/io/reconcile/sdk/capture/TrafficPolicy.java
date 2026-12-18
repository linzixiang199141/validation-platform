package io.reconcile.sdk.capture;

import io.reconcile.api.support.Json;
import java.util.Arrays;

/** 可复用的灰度/旁路确定性采样决策工具。实际业务切换和写副作用隔离由使用方负责。 */
public final class TrafficPolicy {
  /** 流量执行模式，区分关闭、旁路、灰度和全量。 */
  public enum Mode {
    /** 关闭旁路/灰度验证。 */
    OFF,
    /** 老逻辑生效，新逻辑只读旁路采样验证。 */
    BYPASS,
    /** 按稳定键选择生效逻辑，验证采样独立配置。 */
    GRAY,
    /** 全量采用新逻辑，是否继续采样由配置决定。 */
    FULL
  }

  /** 一次流量决策，分别描述采用新结果、是否采样和是否执行旁路。 */
  public static class Decision {
    /** 本次请求是否采用新逻辑的业务结果；与是否采样分开决策。 */
    public boolean useCandidate;
    /** 本次请求是否采集用于验证；灰度命中并不自动意味着写入影子结果。 */
    public boolean sample;
    /** 本次请求是否执行只读旁路流程；写操作必须自行隔离副作用。 */
    public boolean runShadow;
  }

  /** 基于稳定业务键分别计算灰度采用和验证采样，避免同一请求双边采样不一致。 */
  public Decision decide(
      String scene, String stableKey, Mode mode, int grayBasisPoints, int sampleBasisPoints) {
    Json.require(
        grayBasisPoints >= 0
            && grayBasisPoints <= 10000
            && sampleBasisPoints >= 0
            && sampleBasisPoints <= 10000,
        "Invalid percentage");
    Decision d = new Decision();
    d.useCandidate =
        mode == Mode.FULL
            || (mode == Mode.GRAY && bucket(scene, stableKey, "gray") < grayBasisPoints);
    d.sample = mode != Mode.OFF && bucket(scene, stableKey, "sample") < sampleBasisPoints;
    d.runShadow = mode == Mode.BYPASS && d.sample;
    return d;
  }

  /** 对稳定业务键计算确定性采样桶，保证相同键路由结果一致。 */
  private int bucket(String scene, String key, String salt) {
    return (int)
        (Long.parseLong(Json.digest(Arrays.asList(scene, key, salt)).substring(0, 8), 16) % 10000);
  }
}
