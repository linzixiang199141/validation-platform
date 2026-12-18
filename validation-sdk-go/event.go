package reconcile

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"regexp"
	"time"
)

// idPattern 对齐平台 Json.id 的标识字符集与长度限制。
var idPattern = regexp.MustCompile(`^[A-Za-z0-9_.:-]{1,128}$`)

// validID 校验协议标识，错误中不输出实际字段。
func validID(s string) bool { return idPattern.MatchString(s) }

// Evidence 是创建不可变事件的输入。业务结果允许显式 null；input/evidence 为 nil 时使用空对象。
type Evidence struct {
	EventID        string // 一次观测的幂等标识；空值只在首次创建时生成，重放传原值。
	AppID          string // 已发布对账计划的归属应用，两侧一致，不是当前发送者身份。
	SceneID        string // 对账场景标识。
	PlanID         string // 平台已发布规则计划标识，客户端不执行计划。
	RunID          string // 两侧共同的运行批次；不能跨批次关联。
	Side           string // 计划授权的数据侧，例如 BASELINE 或 CANDIDATE。
	Stage          string // 采集阶段；空值采用 CALCULATION。
	MatchKey       string // 同业务操作的共同键，与 EventID 独立。
	ObservedAt     int64  // 原始 Unix 毫秒观测时间；零值只在首次创建时补当前时间。
	Input          any    // 必要的 JSON 输入快照。
	Result         any    // 本次真实结果；明确传入，nil 对应 JSON null。
	Evidence       any    // 当时计数、配置等规则依据。
	ExecutionError string // 可选异常类型，不传敏感错误正文或堆栈。
	TenantID       string // 可选租户声明；平台仍根据可信认证身份验证。
}

// Event 内部仅保存冻结 JSON，公开方法不会返回内部可变切片。
type Event struct{ body []byte }

// NewEvent 验证并固定本次观测；重试应重用此对象，避免重建时间和 ID 导致内容冲突。
func NewEvent(v Evidence) (*Event, error) {
	if v.EventID == "" {
		var id [16]byte
		if _, e := rand.Read(id[:]); e != nil {
			return nil, errors.New("event ID unavailable")
		}
		v.EventID = hex.EncodeToString(id[:])
	}
	if v.ObservedAt == 0 {
		v.ObservedAt = time.Now().UnixMilli()
	}
	if v.Stage == "" {
		v.Stage = "CALCULATION"
	}
	for _, id := range []string{v.EventID, v.AppID, v.SceneID, v.PlanID, v.RunID, v.Side, v.Stage} {
		if !validID(id) {
			return nil, errors.New("invalid evidence identifier")
		}
	}
	if !validKey(v.MatchKey) || v.ObservedAt <= 0 {
		return nil, errors.New("invalid evidence key or observed time")
	}
	if v.Input == nil {
		v.Input = map[string]any{}
	}
	if v.Evidence == nil {
		v.Evidence = map[string]any{}
	}
	data := map[string]any{"eventId": v.EventID, "appId": v.AppID, "sceneId": v.SceneID, "planId": v.PlanID, "runId": v.RunID, "side": v.Side, "stage": v.Stage, "matchKey": v.MatchKey, "observedAt": v.ObservedAt, "input": v.Input, "result": v.Result, "evidence": v.Evidence, "executionError": nil}
	if v.ExecutionError != "" {
		data["executionError"] = v.ExecutionError
	}
	if v.TenantID != "" {
		data["tenantId"] = v.TenantID
	}
	raw, e := jsonvalue.Encode(data)
	if e != nil {
		return nil, e
	}
	return &Event{body: raw}, nil
}

// Bytes 返回固定正文的副本；外部修改不会影响后续发送与重试。
func (e *Event) Bytes() []byte {
	if e == nil {
		return nil
	}
	return append([]byte(nil), e.body...)
}

// Snapshot 返回独立 JSON 树用于联调，数字保留 json.Number。
func (e *Event) Snapshot() (map[string]any, error) {
	if e == nil || len(e.body) == 0 {
		return nil, errors.New("empty event")
	}
	v, err := jsonvalue.Decode(e.body)
	if err != nil {
		return nil, err
	}
	return v.(map[string]any), nil
}

// MarshalJSON 使标准 json.Marshal(event) 输出事件正文；不暴露内部字节引用。
func (e *Event) MarshalJSON() ([]byte, error) {
	if e == nil || len(e.body) == 0 {
		return nil, errors.New("empty event")
	}
	return e.Bytes(), nil
}

// Receipt 是平台接收回执；ID 为 caseId，状态不是最终对账结果。
type Receipt struct {
	ID     string `json:"id"`     // 已归组的对账实例标识。
	Status string `json:"status"` // ACCEPTED 或 DUPLICATE，不等于 MATCH/PASS。
}

// validReceipt 拒绝未知状态冒充成功；JSON null 或不完整回执同样不能通过。
func validReceipt(r Receipt) bool {
	return r.ID != "" && (r.Status == "ACCEPTED" || r.Status == "DUPLICATE")
}

// receiptFrom 严格检查响应类型，防止标准解码把未知字段类型静默转换。
func receiptFrom(raw []byte) (Receipt, error) {
	v, e := jsonvalue.Decode(raw)
	if e != nil {
		return Receipt{}, e
	}
	m, ok := v.(map[string]any)
	if !ok {
		return Receipt{}, errors.New("invalid receipt")
	}
	id, _ := m["id"].(string)
	status, _ := m["status"].(string)
	r := Receipt{id, status}
	if !validReceipt(r) {
		return Receipt{}, errors.New("invalid receipt")
	}
	return r, nil
}

// observedTime 仅接受正的整数毫秒，不能从小数截断得到时间。
func observedTime(v any) (int64, error) {
	n, ok := v.(json.Number)
	if !ok {
		return 0, errors.New("integral observedAt required")
	}
	i, e := n.Int64()
	if e != nil || i <= 0 {
		return 0, errors.New("positive int64 observedAt required")
	}
	return i, nil
}
