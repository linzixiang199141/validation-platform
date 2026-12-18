package reconcile

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"os"
	"path/filepath"
	"regexp"
	"sync"
	"time"
)

// FileOverflowPolicy 只控制不能持久接收的新事件，不覆盖旧积压。
type FileOverflowPolicy string

const (
	FileReject     FileOverflowPolicy = "REJECT"      // 拒绝本次采集并计数。
	FileDirectSend FileOverflowPolicy = "DIRECT_SEND" // 转有界内存队列，不保证重启补传。
)

// FileBufferOptions 是实例部署选项；按租户/应用/场景顺序追加，默认 100 MiB 分段。
// 使用 DefaultFileBufferOptions 获取默认值，不能与其他进程共享目录。
type FileBufferOptions struct {
	SendWorkers         int                // 固定补传工作数，默认 2，范围 1..16，只并行不同文件。
	BatchEnabled        bool               // 默认启用原生批量能力；旧 HTTP 服务端设置 false。
	BatchMaxRecords     int                // 同段每批最多 64 条，范围 1..256，不等待凑满。
	BatchMaxBytes       int                // 正文目标 256 KiB，范围 1 KiB..1 MiB，较大单条独立发送。
	Directory           string             // 本地绝对路径，父目录预先准备，重启复用。
	QueueIdentity       string             // 稳定的环境/目标平台/应用/实例归属，不能含凭据。
	MaxBytes            int64              // 全目录数据段内容额度，含隔离段，不含文件系统块和确认元数据。
	MaxFiles            int                // 保留数据段上限，非事件数，不含管理文件。
	MinFreeBytes        int64              // 追加后可用空间保护阈值，不是空间预分配。
	RetryInterval       time.Duration      // 发送失败延后本段，不自动删除未确认数据。
	Overflow            FileOverflowPolicy // REJECT 或退回有界内存异步队列。
	SegmentMaxBytes     int64              // 单段上限，默认 100 MiB，完整事件不跨段拆分。
	SegmentRollInterval time.Duration      // 从创建起最多 60 秒封口，低流量也回收。
	FlushInterval       time.Duration      // 默认每 10ms 批量 Sync，append 等刷盘后才返回 true。
	MaxUnflushedRecords int                // 最多等待批量刷盘的事件数，默认 1024。
	MaxOpenFiles        int                // 活动段句柄上限，默认 64，超出封口最早活动段。
	MaxSceneBytes       int64              // 每个租户/应用/场景累计配额，默认 256 MiB。
	CheckpointRecords   int                // 每 256 次成功保存连续确认位置，整段删除前强制保存。
	CheckpointInterval  time.Duration      // 持续发送时每秒保存位置，空闲段在封口回收时保存。
}

// DefaultFileBufferOptions 所有额度有限，目录和目标归属必须由部署明确指定。
func DefaultFileBufferOptions(directory, identity string) *FileBufferOptions {
	return &FileBufferOptions{SendWorkers: 2, BatchEnabled: true, BatchMaxRecords: 64, BatchMaxBytes: 256 * 1024, Directory: directory, QueueIdentity: identity, MaxBytes: 256 * 1024 * 1024, MaxFiles: 10000, MinFreeBytes: 512 * 1024 * 1024, RetryInterval: 5 * time.Second, Overflow: FileReject,
		SegmentMaxBytes: 100 * 1024 * 1024, SegmentRollInterval: time.Minute, FlushInterval: 10 * time.Millisecond, MaxUnflushedRecords: 1024, MaxOpenFiles: 64, MaxSceneBytes: 256 * 1024 * 1024, CheckpointRecords: 256, CheckpointInterval: time.Second}
}

// validate 启动验证配置，零值不解释为无限配额。
func (o FileBufferOptions) validate() error {
	if o.SendWorkers < 1 || o.SendWorkers > 16 || o.BatchMaxRecords < 1 || o.BatchMaxRecords > 256 || o.BatchMaxBytes < 1024 || o.BatchMaxBytes > 1024*1024 || !filepath.IsAbs(o.Directory) || !regexp.MustCompile(`^[A-Za-z0-9_.:-]{1,200}$`).MatchString(o.QueueIdentity) || o.MaxBytes < 1024 || o.MaxBytes > 1024*1024*1024*1024 || o.MaxFiles < 1 || o.MaxFiles > 100000 || o.MinFreeBytes < 0 || o.RetryInterval < 100*time.Millisecond || o.RetryInterval > time.Hour || (o.Overflow != FileReject && o.Overflow != FileDirectSend) || o.SegmentMaxBytes < 1024 || o.SegmentMaxBytes > 1024*1024*1024 || o.SegmentRollInterval < 100*time.Millisecond || o.SegmentRollInterval > 24*time.Hour || o.FlushInterval < time.Millisecond || o.FlushInterval > time.Second || o.MaxUnflushedRecords < 1 || o.MaxUnflushedRecords > 100000 || o.MaxOpenFiles < 1 || o.MaxOpenFiles > 1024 || o.MaxSceneBytes < 1024 || o.MaxSceneBytes > 1024*1024*1024*1024 || o.CheckpointRecords < 1 || o.CheckpointRecords > 100000 || o.CheckpointInterval < 100*time.Millisecond || o.CheckpointInterval > time.Minute {
		return errors.New("invalid segment buffer limits, directory or identity")
	}
	return nil
}

// fileSegment 仅维护段状态，常驻内存不保存逐条正文或索引。
type fileSegment struct {
	quarantined     bool      // 隔离后结束未刷盘提交者的等待，不能永久阻塞。
	base            string    // 场景摘要加随机段 ID，封口不改变基名。
	key             string    // 租户/应用/场景组合摘要，不直接用业务标识拼路径。
	path            string    // 当前 active/sealed 路径。
	file            *os.File  // 活动段追加句柄，封口关闭。
	created         time.Time // 创建时刻，用于时间滚动和句柄淘汰。
	size            int64     // 追加字节数。
	committed       int64     // Sync 成功后的可发送边界。
	ack             int64     // 连续确认位置，不能越过失败记录。
	savedAck        int64     // 持久化的确认位置。
	remaining       uint64    // 未确认记录数。
	unsynced        int       // 本段未刷盘事件数。
	checkpointCount int       // 最近确认位置保存后的成功数量。
	checkpointAt    time.Time // 最近确认位置保存时刻。
	due             time.Time // 重试时间，重启立即尝试。
	sealed          bool      // 封口不可追加。
	queued          bool      // 已在调度队列，避免重复入队。
	sending         bool      // 网络在途，避免刷盘线程重复调度。
}

// fileBuffer 固定刷盘/协调 goroutine 与可配置数量发送者；所有场景共用。
// 同段失败保留当前位置，其他分段继续；整段确认并保存位置后才删除，至少一次投递。
type fileBuffer struct {
	batchSender func([]*Event) int      // 可选批量回调，返回连续成功条数；初始化后不可修改。
	options     FileBufferOptions       // 构造时配置快照。
	sender      func(*Event) bool       // 复用传输超时及有效回执校验。
	mu          sync.Mutex              // 保护追加、刷盘、确认位置；网络不持锁。
	condition   *sync.Cond              // 提交等待批量 Sync，等待时释放状态锁。
	active      map[string]*fileSegment // 每场景一个活动段。
	segments    map[*fileSegment]bool   // 全部正常段元数据。
	dirty       map[*fileSegment]bool   // 有未刷盘记录的活动段。
	queue       []*fileSegment          // 待调度段，轮转有界批次保证不同段机会。
	sceneBytes  map[string]int64        // 场景累计配额，包括隔离段。
	unflushed   int                     // 全部等待刷盘事件数量，有上限。
	stats       Metrics                 // 文件指标，事件计数与段占用分别统计。
	lockFile    *os.File                // 全部发送者和刷盘任务退出之前保留目录锁。
	wake        chan struct{}           // 合并发送唤醒，不积压逐条信号。
	stopFlush   chan struct{}           // 通知刷盘任务退出，只关闭一次。
	flushDone   chan struct{}           // 刷盘任务结束。
	done        chan struct{}           // 发送任务和锁释放完毕。
	stopped     bool                    // 关闭后不接收或启动新的发送。
	healthy     bool                    // IO 不确定后停用追加，重启盘点。
}

// newFileBuffer 获取锁并恢复目录；失败不会静默改为内存模式。
func newFileBuffer(o FileBufferOptions, sender func(*Event) bool, batchSenders ...func([]*Event) int) (*fileBuffer, error) {
	if err := o.validate(); err != nil {
		return nil, err
	}
	b := &fileBuffer{options: o, sender: sender, active: make(map[string]*fileSegment), segments: make(map[*fileSegment]bool), dirty: make(map[*fileSegment]bool), sceneBytes: make(map[string]int64), wake: make(chan struct{}, 1), stopFlush: make(chan struct{}), flushDone: make(chan struct{}), done: make(chan struct{}), healthy: true}
	if len(batchSenders) > 0 {
		b.batchSender = batchSenders[0]
	}
	b.condition = sync.NewCond(&b.mu)
	if err := b.initialize(); err != nil {
		if b.lockFile != nil {
			_ = b.lockFile.Close()
		}
		return nil, err
	}
	go b.flushLoop()
	go b.run()
	return b, nil
}

// initialize 校验本地目录、操作系统独占锁和目标归属；旧格式必须先用旧 SDK 排空。
func (b *fileBuffer) initialize() error {
	if _, err := os.Stat(b.options.Directory); os.IsNotExist(err) {
		// 父目录或挂载点由部署准备，避免递归创建后遗漏祖先目录的持久化。
		if err = os.Mkdir(b.options.Directory, 0700); err != nil {
			return err
		}
		parent, e := os.Open(filepath.Dir(b.options.Directory))
		if e != nil {
			return e
		}
		e = parent.Sync()
		_ = parent.Close()
		if e != nil {
			return e
		}
	}
	info, err := os.Lstat(b.options.Directory)
	if err != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return errors.New("invalid buffer directory")
	}
	lockPath := filepath.Join(b.options.Directory, ".lock")
	if info, err = os.Lstat(lockPath); err == nil && info.Mode()&os.ModeSymlink != 0 {
		return errors.New("invalid lock file")
	}
	b.lockFile, err = os.OpenFile(lockPath, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return err
	}
	if err = lockBufferFile(b.lockFile); err != nil {
		return err
	}
	identity := filepath.Join(b.options.Directory, ".identity")
	owner := []byte("reconcile-go-segment-v2\n" + b.options.QueueIdentity)
	info, err = os.Lstat(identity)
	if err == nil {
		if !info.Mode().IsRegular() || info.Size() > 512 {
			return errors.New("invalid buffer identity")
		}
		content, e := os.ReadFile(identity)
		if e != nil || !bytes.Equal(content, owner) {
			return errors.New("buffer identity/format mismatch; drain legacy files with previous SDK before upgrading")
		}
	} else if os.IsNotExist(err) {
		dir, e := os.Open(b.options.Directory)
		if e != nil {
			return e
		}
		defer dir.Close()
		entries, e := dir.Readdirnames(2)
		if e != nil && e != io.EOF {
			return e
		}
		if len(entries) > 1 || len(entries) == 1 && entries[0] != ".lock" {
			return errors.New("nonempty buffer without identity")
		}
		tmp := identity + ".tmp"
		if e = writeBufferFile(tmp, owner); e != nil {
			return e
		}
		if e = os.Rename(tmp, identity); e != nil {
			return e
		}
	} else {
		return err
	}
	if err = b.syncDirectory(); err != nil {
		return err
	}
	return b.recover()
}

// writeBufferFile 创建 0600 权限的新文件并同步全部正文，不覆盖同名文件。
// 失败保留残留确认临时文件；原子替换后仍需同步目录。
func writeBufferFile(path string, data []byte) error {
	f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		return err
	}
	defer f.Close()
	if _, err = f.Write(data); err != nil {
		return err
	}
	return f.Sync()
}

// syncDirectory 同步新增、改名或删除的目录项；原子 rename 本身不代表持久接收。
// 活动段创建及正文批量 Sync 完成，append 才返回 true；封口和删除也同步目录。
func (b *fileBuffer) syncDirectory() error {
	f, err := os.Open(b.options.Directory)
	if err != nil {
		return err
	}
	defer f.Close()
	return f.Sync()
}

// recover 流式校验帧和确认边界；旧活动段封口，损坏段整体保留为 bad。
func (b *fileBuffer) recover() error {
	entries, err := os.ReadDir(b.options.Directory)
	if err != nil {
		return err
	}
	if len(entries) > 300002 {
		return errors.New("recovery entry limit exceeded")
	}
	pattern := regexp.MustCompile(`^[a-f0-9]{64}-[a-f0-9-]{36}\.(active|sealed|bad|ack|acktmp)$`)
	metadata := []string{}
	for _, entry := range entries {
		name := entry.Name()
		if name == ".lock" || name == ".identity" {
			continue
		}
		info, e := entry.Info()
		if e != nil {
			return e
		}
		if !info.Mode().IsRegular() || !pattern.MatchString(name) {
			return errors.New("unrecognized segment entry")
		}
		path := filepath.Join(b.options.Directory, name)
		ext := filepath.Ext(name)
		if ext == ".ack" || ext == ".acktmp" {
			metadata = append(metadata, path)
			continue
		}
		b.stats.FileRetainedFiles++
		if b.stats.FileRetainedFiles > 100000 {
			return errors.New("recovery segment limit exceeded")
		}
		b.stats.FileBufferedBytes += uint64(info.Size())
		base := name[:len(name)-len(ext)]
		s := &fileSegment{base: base, key: base[:64], path: path, size: info.Size(), checkpointAt: time.Now()}
		b.addScene(s.key, s.size)
		if ext == ".bad" {
			b.stats.FileQuarantined++
			continue
		}
		checkpoint := b.readCheckpoint(s)
		offset := int64(0)
		boundary := checkpoint == 0
		f, e := os.Open(path)
		if e == nil {
			for offset < s.size {
				var body []byte
				body, e = readSegmentFrame(f, offset, s.size)
				if e != nil {
					break
				}
				offset += 36 + int64(len(body))
				if offset == checkpoint {
					boundary = true
				}
				if offset > checkpoint {
					s.remaining++
				}
			}
			_ = f.Close()
		}
		if e != nil || !boundary {
			if err = os.Rename(path, filepath.Join(b.options.Directory, base+".bad")); err != nil {
				return err
			}
			b.stats.FileQuarantined++
			b.stats.FileIoErrors++
			continue
		}
		s.ack = checkpoint
		s.savedAck = checkpoint
		s.committed = s.size
		s.sealed = true
		if ext == ".active" {
			s.path = filepath.Join(b.options.Directory, base+".sealed")
			if err = os.Rename(path, s.path); err != nil {
				return err
			}
		}
		b.segments[s] = true
		b.stats.FilePending += s.remaining
		b.stats.FileRecovered += s.remaining
		b.schedule(s)
	}
	for _, path := range metadata {
		base := path[:len(path)-len(filepath.Ext(path))]
		exists := false
		for _, ext := range []string{".active", ".sealed", ".bad"} {
			if _, e := os.Stat(base + ext); e == nil {
				exists = true
			}
		}
		if filepath.Ext(path) == ".acktmp" || !exists {
			if err = os.Remove(path); err != nil && !os.IsNotExist(err) {
				return err
			}
		}
	}
	return b.syncDirectory()
}

// addScene 空场景删除计数条目，避免历史场景常驻内存。
func (b *fileBuffer) addScene(key string, delta int64) {
	b.sceneBytes[key] += delta
	if b.sceneBytes[key] == 0 {
		delete(b.sceneBytes, key)
	}
}

// signal 合并唤醒，容量为一，不建立逐事件无界通知队列。
func (b *fileBuffer) signal() {
	select {
	case b.wake <- struct{}{}:
	default:
	}
}

// schedule 一个段只入队一次，在途不重复调度；活动段只发已刷盘边界内记录。
func (b *fileBuffer) schedule(s *fileSegment) {
	if !s.queued && !s.sending && (s.ack < s.committed || s.sealed) {
		s.queued = true
		b.queue = append(b.queue, s)
	}
}

// append 顺序追加帧，调用方等待所在批次 Sync。等待释放锁，其他请求合并刷盘。
func (b *fileBuffer) append(event *Event) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.stopped {
		return false
	}
	var value map[string]any
	if err := json.Unmarshal(event.body, &value); err != nil {
		b.stats.FileRejected++
		return false
	}
	keyJSON, _ := json.Marshal([]any{value["tenantId"], value["appId"], value["sceneId"]})
	keyHash := sha256.Sum256(keyJSON)
	key := hex.EncodeToString(keyHash[:])
	length := int64(36 + len(event.body))
	free, err := bufferFreeBytes(b.options.Directory)
	if err != nil || !b.healthy || len(event.body) > 1024*1024 || length > b.options.SegmentMaxBytes || b.unflushed >= b.options.MaxUnflushedRecords || length > b.options.MaxBytes-int64(b.stats.FileBufferedBytes) || length > b.options.MaxSceneBytes-b.sceneBytes[key] || free-length-4096 < b.options.MinFreeBytes {
		b.stats.FileRejected++
		return false
	}
	s := b.active[key]
	if s != nil && s.size+length > b.options.SegmentMaxBytes {
		if err = b.seal(s); err != nil {
			return b.writeFailed()
		}
		s = nil
	}
	if s == nil {
		if b.stats.FileRetainedFiles >= uint64(b.options.MaxFiles) {
			b.stats.FileRejected++
			return false
		}
		if len(b.active) >= b.options.MaxOpenFiles {
			var oldest *fileSegment
			for _, v := range b.active {
				if oldest == nil || v.created.Before(oldest.created) {
					oldest = v
				}
			}
			if err = b.seal(oldest); err != nil {
				return b.writeFailed()
			}
		}
		var id [16]byte
		if _, err = rand.Read(id[:]); err != nil {
			return b.writeFailed()
		}
		text := hex.EncodeToString(id[:])
		text = text[:8] + "-" + text[8:12] + "-" + text[12:16] + "-" + text[16:20] + "-" + text[20:]
		base := key + "-" + text
		s = &fileSegment{base: base, key: key, path: filepath.Join(b.options.Directory, base+".active"), created: time.Now(), checkpointAt: time.Now()}
		s.file, err = os.OpenFile(s.path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if err != nil {
			return b.writeFailed()
		}
		b.active[key] = s
		b.segments[s] = true
		b.stats.FileRetainedFiles++
		if err = b.syncDirectory(); err != nil {
			return b.writeFailed()
		}
	}
	data := make([]byte, length)
	binary.BigEndian.PutUint32(data[:4], uint32(len(event.body)))
	sum := sha256.Sum256(event.body)
	copy(data[4:36], sum[:])
	copy(data[36:], event.body)
	if _, err = s.file.Write(data); err != nil {
		return b.writeFailed()
	}
	s.size += length
	b.stats.FileBufferedBytes += uint64(length)
	b.addScene(key, length)
	s.remaining++
	s.unsynced++
	b.unflushed++
	b.stats.FilePending++
	b.dirty[s] = true
	target := s.size
	for s.committed < target && b.healthy && !b.stopped && !s.quarantined {
		b.condition.Wait()
	}
	if s.committed >= target {
		b.stats.FilePersisted++
		return true
	}
	b.stats.FileRejected++
	return false
}

// writeFailed 写入结果不确定时保留原段并停用后续追加；上层决定拒绝或内存直发。
func (b *fileBuffer) writeFailed() bool {
	b.healthy = false
	b.stats.FileIoErrors++
	b.stats.FileRejected++
	b.condition.Broadcast()
	return false
}

// force Sync 成功才更新可发送位置并唤醒等待者。
func (b *fileBuffer) force(s *fileSegment) error {
	if s.unsynced > 0 {
		if err := s.file.Sync(); err != nil {
			return err
		}
		s.committed = s.size
		b.unflushed -= s.unsynced
		s.unsynced = 0
		delete(b.dirty, s)
		b.schedule(s)
		b.condition.Broadcast()
	}
	return nil
}

// seal force 后关闭句柄、改名、同步目录，封口段不可再追加。
func (b *fileBuffer) seal(s *fileSegment) error {
	if s.sealed {
		return nil
	}
	if !b.healthy {
		return errors.New("uncertain storage; preserve original segment")
	}
	if err := b.force(s); err != nil {
		return err
	}
	if err := s.file.Close(); err != nil {
		return err
	}
	s.file = nil
	target := filepath.Join(b.options.Directory, s.base+".sealed")
	if err := os.Rename(s.path, target); err != nil {
		return err
	}
	s.path = target
	s.sealed = true
	delete(b.active, s.key)
	if err := b.syncDirectory(); err != nil {
		return err
	}
	b.schedule(s)
	return nil
}

// flushLoop 固定周期批量 Sync 与时间滚动；网络阻塞不会占用此 goroutine。
func (b *fileBuffer) flushLoop() {
	defer close(b.flushDone)
	ticker := time.NewTicker(b.options.FlushInterval)
	defer ticker.Stop()
	for {
		select {
		case <-b.stopFlush:
			return
		case <-ticker.C:
		}
		b.mu.Lock()
		if b.stopped {
			b.mu.Unlock()
			return
		}
		if b.healthy {
			for s := range b.dirty {
				if err := b.force(s); err != nil {
					b.writeFailed()
					break
				}
			}
			if b.healthy {
				for _, s := range b.active {
					if time.Since(s.created) >= b.options.SegmentRollInterval {
						if err := b.seal(s); err != nil {
							b.writeFailed()
							break
						}
					}
				}
			}
		}
		b.mu.Unlock()
	}
}

// readSegmentFrame 读取长度/摘要/正文，检查长度再分配内存，段偏移就是隐式记录顺序。
func readSegmentFrame(f *os.File, offset, limit int64) ([]byte, error) {
	if limit-offset < 36 {
		return nil, errors.New("incomplete frame")
	}
	header := make([]byte, 36)
	if _, err := f.ReadAt(header, offset); err != nil {
		return nil, err
	}
	size := int64(binary.BigEndian.Uint32(header[:4]))
	if size < 1 || size > 1024*1024 || size > limit-offset-36 {
		return nil, errors.New("invalid frame length")
	}
	body := make([]byte, size)
	if _, err := f.ReadAt(body, offset+36); err != nil {
		return nil, err
	}
	sum := sha256.Sum256(body)
	if !bytes.Equal(sum[:], header[4:]) {
		return nil, errors.New("frame checksum mismatch")
	}
	return body, nil
}

// segmentEvent 校验冻结 JSON 的协议字段，保留原始字节、ID 与观测时间。
func segmentEvent(body []byte) (*Event, error) {
	value, err := jsonvalue.Decode(body)
	if err != nil {
		return nil, err
	}
	data, ok := value.(map[string]any)
	if !ok {
		return nil, errors.New("invalid event")
	}
	for _, key := range []string{"eventId", "appId", "sceneId", "planId", "runId", "side", "stage"} {
		v, ok := data[key].(string)
		if !ok || !validID(v) {
			return nil, errors.New("invalid event identity")
		}
	}
	if _, err = observedTime(data["observedAt"]); err != nil {
		return nil, err
	}
	key, ok := data["matchKey"].(string)
	if !ok || !validKey(key) {
		return nil, errors.New("invalid match key")
	}
	if _, ok = data["result"]; !ok {
		return nil, errors.New("missing result")
	}
	return &Event{body: body}, nil
}

// readCheckpoint 确认位置损坏则从头重投，不猜测跳过数据。
func (b *fileBuffer) readCheckpoint(s *fileSegment) int64 {
	path := filepath.Join(b.options.Directory, s.base+".ack")
	info, err := os.Lstat(path)
	if os.IsNotExist(err) {
		return 0
	}
	if err != nil || !info.Mode().IsRegular() || info.Size() != 40 {
		b.stats.FileIoErrors++
		return 0
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		b.stats.FileIoErrors++
		return 0
	}
	sum := sha256.Sum256(raw[:8])
	pos := binary.BigEndian.Uint64(raw[:8])
	if pos > uint64(s.size) || !bytes.Equal(sum[:], raw[8:]) {
		b.stats.FileIoErrors++
		return 0
	}
	return int64(pos)
}

// checkpoint 原子替换批量确认位置，整段删除之前强制执行。
func (b *fileBuffer) checkpoint(s *fileSegment) error {
	if s.ack == s.savedAck {
		return nil
	}
	raw := make([]byte, 40)
	binary.BigEndian.PutUint64(raw[:8], uint64(s.ack))
	sum := sha256.Sum256(raw[:8])
	copy(raw[8:], sum[:])
	tmp := filepath.Join(b.options.Directory, s.base+".acktmp")
	if err := os.Remove(tmp); err != nil && !os.IsNotExist(err) {
		return err
	}
	if err := writeBufferFile(tmp, raw); err != nil {
		return err
	}
	if err := os.Rename(tmp, filepath.Join(b.options.Directory, s.base+".ack")); err != nil {
		return err
	}
	if err := b.syncDirectory(); err != nil {
		return err
	}
	s.savedAck = s.ack
	s.checkpointCount = 0
	s.checkpointAt = time.Now()
	return nil
}

// reclaim 仅对封口且全确认的段调用：保存位置，删除数据并同步，再删除确认文件。
func (b *fileBuffer) reclaim(s *fileSegment) error {
	if !b.healthy {
		return errors.New("uncertain storage; restart required")
	}
	if err := b.checkpoint(s); err != nil {
		return err
	}
	if err := os.Remove(s.path); err != nil && !os.IsNotExist(err) {
		return err
	}
	if err := b.syncDirectory(); err != nil {
		return err
	}
	if err := os.Remove(filepath.Join(b.options.Directory, s.base+".ack")); err != nil && !os.IsNotExist(err) {
		return err
	}
	if err := b.syncDirectory(); err != nil {
		return err
	}
	delete(b.segments, s)
	b.stats.FileRetainedFiles--
	b.stats.FileBufferedBytes -= uint64(s.size)
	b.addScene(s.key, -s.size)
	return nil
}

// retry 只延后本段，同段不跨过失败事件，其他段继续发送。
func (b *fileBuffer) retry(s *fileSegment) {
	s.due = time.Now().Add(b.options.RetryInterval)
	b.stats.FileRetries++
	b.schedule(s)
}

// quarantine 整段隔离，保留占用和原始数据，不把损坏之后的事件当成成功。
func (b *fileBuffer) quarantine(s *fileSegment) error {
	s.quarantined = true
	if s.file != nil {
		_ = s.file.Close()
		s.file = nil
	}
	if b.active[s.key] == s {
		delete(b.active, s.key)
	}
	delete(b.dirty, s)
	b.unflushed -= s.unsynced
	s.unsynced = 0
	if err := os.Rename(s.path, filepath.Join(b.options.Directory, s.base+".bad")); err != nil {
		return err
	}
	if err := b.syncDirectory(); err != nil {
		return err
	}
	delete(b.segments, s)
	b.stats.FilePending -= s.remaining
	b.stats.FileQuarantined++
	b.condition.Broadcast()
	return nil
}

// run 管理固定发送者，全部退出后才关闭句柄和目录锁。
func (b *fileBuffer) run() {
	defer close(b.done)
	defer func() {
		<-b.flushDone
		b.mu.Lock()
		for s := range b.segments {
			if s.file != nil {
				_ = s.file.Close()
			}
		}
		b.mu.Unlock()
		_ = b.lockFile.Close()
	}()
	var workers sync.WaitGroup
	for i := 0; i < b.options.SendWorkers; i++ {
		workers.Add(1)
		go func() { defer workers.Done(); b.sendLoop() }()
	}
	workers.Wait()
}

// sendBatch 调用原生批量或逐条回退，首条失败即停；无效计数或通道 panic 不确认任何数据。
func (b *fileBuffer) sendBatch(events []*Event) (count int) {
	defer func() {
		if recover() != nil {
			count = 0
		}
	}()
	if b.options.BatchEnabled && b.batchSender != nil {
		count = b.batchSender(events)
		if count < 0 || count > len(events) {
			return 0
		}
		return count
	}
	for _, event := range events {
		if !b.sender(event) {
			break
		}
		count++
	}
	return count
}

// sendLoop 独占一个段的有界批次；网络在锁外执行，各段间公平轮转。
func (b *fileBuffer) sendLoop() {
	for {
		b.mu.Lock()
		if b.stopped {
			b.mu.Unlock()
			return
		}
		if !b.healthy {
			b.mu.Unlock()
			select {
			case <-b.wake:
			case <-time.After(20 * time.Millisecond):
			}
			continue
		}
		var s *fileSegment
		count := len(b.queue)
		for i := 0; i < count; i++ {
			candidate := b.queue[0]
			b.queue[0] = nil
			b.queue = b.queue[1:]
			candidate.queued = false
			if time.Now().Before(candidate.due) {
				b.schedule(candidate)
				continue
			}
			s = candidate
			break
		}
		if s == nil {
			b.mu.Unlock()
			timer := time.NewTimer(20 * time.Millisecond)
			select {
			case <-timer.C:
			case <-b.wake:
			}
			timer.Stop()
			continue
		}
		if s.sealed && s.ack == s.committed {
			if err := b.reclaim(s); err != nil {
				b.stats.FileIoErrors++
				b.retry(s)
			}
			b.mu.Unlock()
			continue
		}
		var events []*Event
		var lengths []int64
		f, err := os.Open(s.path)
		if err == nil {
			offset, bodyBytes := s.ack, 0
			limit := 1
			if b.options.BatchEnabled {
				limit = b.options.BatchMaxRecords
			}
			for offset < s.committed && len(events) < limit {
				var body []byte
				body, err = readSegmentFrame(f, offset, s.committed)
				if err != nil {
					break
				}
				if len(events) > 0 && bodyBytes+len(body) > b.options.BatchMaxBytes {
					break
				}
				var event *Event
				event, err = segmentEvent(body)
				if err != nil {
					break
				}
				events = append(events, event)
				lengths = append(lengths, 36+int64(len(body)))
				offset += 36 + int64(len(body))
				bodyBytes += len(body)
			}
			_ = f.Close()
		}
		if err != nil {
			b.stats.FileIoErrors++
			if b.quarantine(s) != nil {
				b.healthy = false
				b.condition.Broadcast()
			}
			b.mu.Unlock()
			continue
		}
		s.sending = true
		b.mu.Unlock()
		confirmed := b.sendBatch(events)
		b.mu.Lock()
		s.sending = false
		if !b.healthy {
			b.mu.Unlock()
			continue
		} // 不确定尾部不能被回收。
		if confirmed > 0 {
			for _, length := range lengths[:confirmed] {
				s.ack += length
			}
			s.remaining -= uint64(confirmed)
			s.checkpointCount += confirmed
			b.stats.FilePending -= uint64(confirmed)
			b.stats.FileAcknowledged += uint64(confirmed)
			if s.sealed && s.ack == s.committed {
				if err = b.reclaim(s); err != nil {
					b.stats.FileIoErrors++
					b.retry(s)
				}
			} else {
				if s.checkpointCount >= b.options.CheckpointRecords || time.Since(s.checkpointAt) >= b.options.CheckpointInterval {
					err = b.checkpoint(s)
				}
				if err != nil {
					b.stats.FileIoErrors++
					b.retry(s)
				} else {
					if confirmed < len(events) {
						b.retry(s)
					} else {
						s.due = time.Time{}
						b.schedule(s)
					}
				}
			}
		} else {
			b.retry(s)
		}
		b.mu.Unlock()
	}
}

// snapshot 返回线程安全指标副本：事件计数与当前段占用分别解释。
func (b *fileBuffer) snapshot() Metrics { b.mu.Lock(); defer b.mu.Unlock(); return b.stats }

// flush 主动封口并等待全部段回收，bad 不能当成成功；预算由 context 控制。
func (b *fileBuffer) flush(ctx context.Context) bool {
	b.mu.Lock()
	for _, s := range b.active {
		if err := b.seal(s); err != nil {
			b.stats.FileIoErrors++
			b.mu.Unlock()
			return false
		}
	}
	b.mu.Unlock()
	ticker := time.NewTicker(20 * time.Millisecond)
	defer ticker.Stop()
	for {
		if b.snapshot().FileRetainedFiles == 0 {
			return true
		}
		select {
		case <-ctx.Done():
			return false
		case <-b.done:
			return false
		case <-ticker.C:
		}
	}
}

// close 先刷盘封口再停止；未确认段保留，后台任务结束后才交出目录锁。
func (b *fileBuffer) close(ctx context.Context) bool {
	b.mu.Lock()
	if !b.stopped {
		for _, s := range b.active {
			if err := b.seal(s); err != nil {
				b.healthy = false
				b.stats.FileIoErrors++
				break
			}
		}
		b.stopped = true
		close(b.stopFlush)
		b.condition.Broadcast()
	}
	b.mu.Unlock()
	b.signal()
	select {
	case <-b.done:
		return b.snapshot().FileRetainedFiles == 0
	case <-ctx.Done():
		return false
	}
}
