package io.reconcile.monitoring.skywalking;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.reconcile.monitoring.spi.MonitoringBackend;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** 真实 Agent 的独立 JVM 验收入口；不在无 Agent 的常规单测中运行。 */
public final class SkyWalkingAgentProbe {
  /** 工具类不实例化。 */
  private SkyWalkingAgentProbe() {}
  /** 验证官方增强、毫秒计时、关闭后禁止热重建，避免 Agent 进程指标复用。 */
  public static void main(String[] args) {
    {
      try (MonitoringBackend backend = new SkyWalkingBackendFactory().create()) {
        Counter counter =
            backend.registry().counter("reconcile.probe.operations", "operation", "EVIDENCE");
        if (counter.count() != 0) throw new AssertionError("counter was not cleaned");
        counter.increment(3);
        if (counter.count() != 3) throw new AssertionError("Agent did not enhance toolkit Counter");
        Timer timer =
            Timer.builder("reconcile.probe.duration")
                .serviceLevelObjectives(Duration.ofMillis(25))
                .register(backend.registry());
        if (timer.count() != 0) throw new AssertionError("derived timer counters were not cleaned");
        timer.record(25, TimeUnit.MILLISECONDS);
        if (timer.count() != 1 || timer.totalTime(TimeUnit.MILLISECONDS) != 25)
          throw new AssertionError("Timer unit or counter mismatch");
      }
    }
    try {
      new SkyWalkingBackendFactory().create();
      throw new AssertionError("hot rebuild should be rejected");
    } catch (IllegalStateException expected) {
      if (!expected.getMessage().contains("restart JVM")) throw expected;
    }
    System.out.println("SKYWALKING_AGENT_PROBE_OK");
  }
}
