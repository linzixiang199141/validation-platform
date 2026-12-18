// 本例显式采集限额限次真实结果；集成时将演示值替换成业务已经产生的结果。
package main

import (
	"context"
	"flag"
	"fmt"
	reconcile "io.reconcile/validation-sdk-go"
	"os"
	"time"
)

// run 展示配置加载、单次采集和关闭顺序；应用通常复用一个 Publisher。
func run() error {
	config := flag.String("config", "docs/examples/reconcile-go.json", "采集配置文件")
	requestID := flag.String("request-id", "", "与另一侧相同的请求号")
	ruleCode := flag.String("rule-code", "daily", "与另一侧相同的限额规则标识")
	denied := flag.Bool("denied", false, "演示实际结果 pass=false")
	flag.Parse()
	if *requestID == "" {
		return fmt.Errorf("request-id required")
	}
	tr, e := reconcile.NewHTTPTransport(os.Getenv("RECONCILE_URL"), os.Getenv("RECONCILE_TOKEN"), 3*time.Second)
	if e != nil {
		return e
	}
	defer tr.CloseIdleConnections()
	options := reconcile.DefaultDeliveryOptions()
	options.Mode = reconcile.Sync // 样例同步便于确认接收；生产可选择 ASYNC。
	publisher, e := reconcile.NewPublisher(tr, options)
	if e != nil {
		return e
	}
	defer func() {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		publisher.Close(ctx)
	}()
	collector, e := reconcile.LoadCollector(*config, publisher)
	if e != nil {
		return e
	}
	accepted := collector.Capture(context.Background(), "limit-candidate", reconcile.Observation{
		Args:   []any{map[string]any{"bizRequestNo": *requestID, "ruleCode": *ruleCode}},
		Result: map[string]any{"pass": !*denied}, Context: map[string]any{"usedCount": 2, "limitCount": 3},
	})
	fmt.Printf("platformAccepted=%t metrics=%+v\n", accepted, publisher.Metrics())
	if !accepted {
		return fmt.Errorf("evidence was not confirmed")
	}
	return nil
}

// main 保留退出状态，便于脚本发现失败；不输出令牌和业务正文。
func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
