package io.reconcile.rocketmq.server.config;

import java.util.*;

/** 服务端 RocketMQ 部署参数；普通 Spring 显式提供 Bean，Boot 从外部配置绑定。 */
public class RocketMqServerOptions {
  /** NameServer 地址，多个地址用分号隔开。 */
  private String namesrvAddr = "127.0.0.1:9876";
  /** 平台调度生产组，可按部署/租户隔离。 */
  private String producerGroup = "reconcile-platform-producer";
  /** 平台执行与到期消息消费组。 */
  private String scheduleGroup = "reconcile-platform-schedule";
  /** 数据证据消费组。 */
  private String evidenceGroup = "reconcile-platform-evidence";
  /** 普通规则执行 Topic。 */
  private String dispatchTopic = "reconcile-dispatch";
  /** 到期检查 Topic，Broker 必须启用定时消息。 */
  private String deadlineTopic = "reconcile-deadline";
  /** 数据采集 Topic。 */
  private String evidenceTopic = "reconcile-evidence";
  /** 平台内部消息签名密钥；必须通过私有配置注入。 */
  private String platformSecret;
  /** 应用主体到消息签名密钥的映射；不复用浏览器管理员令牌。 */
  private Map<String, String> producerSecrets = new LinkedHashMap<String, String>();
  /** 发送确认超时，毫秒。 */
  private int sendTimeoutMs = 3000;
  /** 消费线程数下限。 */
  private int consumeThreadMin = 2;
  /** 消费线程数上限。 */
  private int consumeThreadMax = 8;
  /** 超过此消费重试次数后由 Broker 投递死信，需监控死信积压。 */
  private int maxReconsumeTimes = 16;
  /** 最大延迟跨度，默认一天，必须与 Broker timerMaxDelaySec 一致。 */
  private long maxDelayMs = 86400000L;
  /** 读取NameServer 地址。 */
  public String getNamesrvAddr() {
    return namesrvAddr;
  }
  /** 配置NameServer 地址。 */
  public void setNamesrvAddr(String value) {
    this.namesrvAddr = value;
  }
  /** 读取生产组。 */
  public String getProducerGroup() {
    return producerGroup;
  }
  /** 配置生产组。 */
  public void setProducerGroup(String value) {
    this.producerGroup = value;
  }
  /** 读取调度消费组。 */
  public String getScheduleGroup() {
    return scheduleGroup;
  }
  /** 配置调度消费组。 */
  public void setScheduleGroup(String value) {
    this.scheduleGroup = value;
  }
  /** 读取证据消费组。 */
  public String getEvidenceGroup() {
    return evidenceGroup;
  }
  /** 配置证据消费组。 */
  public void setEvidenceGroup(String value) {
    this.evidenceGroup = value;
  }
  /** 读取执行主题。 */
  public String getDispatchTopic() {
    return dispatchTopic;
  }
  /** 配置执行主题。 */
  public void setDispatchTopic(String value) {
    this.dispatchTopic = value;
  }
  /** 读取延迟主题。 */
  public String getDeadlineTopic() {
    return deadlineTopic;
  }
  /** 配置延迟主题。 */
  public void setDeadlineTopic(String value) {
    this.deadlineTopic = value;
  }
  /** 读取证据主题。 */
  public String getEvidenceTopic() {
    return evidenceTopic;
  }
  /** 配置证据主题。 */
  public void setEvidenceTopic(String value) {
    this.evidenceTopic = value;
  }
  /** 读取平台签名密钥。 */
  public String getPlatformSecret() {
    return platformSecret;
  }
  /** 配置平台签名密钥。 */
  public void setPlatformSecret(String value) {
    this.platformSecret = value;
  }
  /** 读取应用签名密钥映射。 */
  public Map<String, String> getProducerSecrets() {
    return producerSecrets;
  }
  /** 配置应用签名密钥映射。 */
  public void setProducerSecrets(Map<String, String> value) {
    this.producerSecrets = value;
  }
  /** 读取发送预算。 */
  public int getSendTimeoutMs() {
    return sendTimeoutMs;
  }
  /** 配置发送预算。 */
  public void setSendTimeoutMs(int value) {
    this.sendTimeoutMs = value;
  }
  /** 读取最少消费线程数。 */
  public int getConsumeThreadMin() {
    return consumeThreadMin;
  }
  /** 配置最少消费线程数。 */
  public void setConsumeThreadMin(int value) {
    this.consumeThreadMin = value;
  }
  /** 读取最多消费线程数。 */
  public int getConsumeThreadMax() {
    return consumeThreadMax;
  }
  /** 配置最多消费线程数。 */
  public void setConsumeThreadMax(int value) {
    this.consumeThreadMax = value;
  }
  /** 读取最大消费重试次数。 */
  public int getMaxReconsumeTimes() {
    return maxReconsumeTimes;
  }
  /** 配置最大消费重试次数。 */
  public void setMaxReconsumeTimes(int value) {
    this.maxReconsumeTimes = value;
  }
  /** 读取最大延迟时间。 */
  public long getMaxDelayMs() {
    return maxDelayMs;
  }
  /** 配置最大延迟时间。 */
  public void setMaxDelayMs(long value) {
    this.maxDelayMs = value;
  }

  /** 启动前验证结构，拒绝重复主题和消费组，避免不同协议被同组竞争消费。 */
  public void validate() {
    for (String value :
        Arrays.asList(
            namesrvAddr,
            producerGroup,
            scheduleGroup,
            evidenceGroup,
            dispatchTopic,
            deadlineTopic,
            evidenceTopic))
      if (value == null || value.trim().isEmpty())
        throw new IllegalArgumentException("RocketMQ address/groups/topics required");
    if (new HashSet<String>(Arrays.asList(dispatchTopic, deadlineTopic, evidenceTopic)).size() != 3
        || scheduleGroup.equals(evidenceGroup))
      throw new IllegalArgumentException("RocketMQ topics and consumer groups must be distinct");
    if (platformSecret == null
        || platformSecret.length() < 16
        || producerSecrets == null
        || producerSecrets.isEmpty())
      throw new IllegalArgumentException("RocketMQ signing secrets required");
    for (String secret : producerSecrets.values())
      if (secret == null || secret.length() < 16)
        throw new IllegalArgumentException("Application signing key too short");
    if (sendTimeoutMs <= 0
        || sendTimeoutMs > 60000
        || consumeThreadMin < 1
        || consumeThreadMax < consumeThreadMin
        || maxReconsumeTimes < 0
        || maxDelayMs < 1)
      throw new IllegalArgumentException("Invalid RocketMQ timeout/thread/retry settings");
  }
}
