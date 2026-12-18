// Package reconcile 提供业务结果采集、共同关联键与有界投递。规则校验始终由平台执行。
// SDK 不建本地消息表；业务在成功计算或提交后调用 Collector.Capture。
package reconcile
