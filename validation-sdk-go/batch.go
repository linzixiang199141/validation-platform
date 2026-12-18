package reconcile

import (
	"context"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
)

// BatchEvidenceTransport 是可选能力，未实现的 RPC/MQ/自定义通道逐条发送并共享分段并发。
type BatchEvidenceTransport interface {
	EvidenceTransport
	// SendBatch 必须顺序处理，首条失败即停，返回等长逐条回执；不得伪造整体成功。
	SendBatch(context.Context, []*Event) (*BatchResponse, error)
}

// BatchResponse 保留每个原请求下标，不按 eventId 建 map，允许重复事件记录。
type BatchResponse struct {
	Items []BatchItem `json:"items"` // 等长且顺序与请求一致的逐条回执。
}

// BatchItem 失败时不携带业务正文或内部异常消息。
type BatchItem struct {
	Index     *int     `json:"index"`     // 原下标，从零开始；指针区分缺失与 0。
	EventID   string   `json:"eventId"`   // 原事件 ID，不能替换为 caseId。
	Receipt   *Receipt `json:"receipt"`   // 成功为 ACCEPTED/DUPLICATE，失败为 nil。
	ErrorCode *int     `json:"errorCode"` // 0 成功，4xx/5xx 失败，424 前项失败后未尝试。
	Retryable bool     `json:"retryable"` // 是否属于限流、暂时故障或未尝试；永久错误也不删文件。
}

// confirmedPrefix 先验证整个响应，再返回连续成功条数；缺失、错序或坏回执均不能推进。
func confirmedPrefix(events []*Event, response *BatchResponse) (int, error) {
	invalid := &TransportError{Reason: "invalid batch receipt"}
	if response == nil || len(response.Items) != len(events) {
		return 0, invalid
	}
	count, failed := 0, false
	for i, item := range response.Items {
		data, err := jsonvalue.Decode(events[i].body)
		if err != nil {
			return 0, invalid
		}
		value, ok := data.(map[string]any)
		if !ok || item.Index == nil || *item.Index != i || item.EventID != value["eventId"] || item.ErrorCode == nil {
			return 0, invalid
		}
		code := *item.ErrorCode
		if !failed && code == 0 {
			if item.Receipt == nil || !validReceipt(*item.Receipt) {
				return 0, invalid
			}
			count++
		} else {
			if item.Receipt != nil || (failed && code != 424) || (!failed && (code < 400 || code > 599)) {
				return 0, invalid
			}
			failed = true
		}
	}
	return count, nil
}
