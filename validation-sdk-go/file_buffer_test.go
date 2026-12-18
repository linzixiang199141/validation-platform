package reconcile

import (
	"bytes"
	"context"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// fileOptions 给出测试目录与可控重试预算。
func fileOptions(dir string) DeliveryOptions {
	o := DefaultDeliveryOptions()
	o.Attempts = 1
	o.AttemptTimeout = 100 * time.Millisecond
	o.FileBuffer = DefaultFileBufferOptions(dir, "local.platform.trade.instance1")
	o.FileBuffer.MinFreeBytes = 0
	o.FileBuffer.RetryInterval = 100 * time.Millisecond
	o.FileBuffer.SegmentRollInterval = 100 * time.Millisecond
	return o
}

// offlineFile 模拟暂时无法联网，保留本地文件。
func offlineFile(context.Context, *Event) (Receipt, error) {
	return Receipt{}, &TransportError{Reason: "offline", Retryable: true}
}

// waitFile 等待后台指标达到条件，失败不会永久阻塞。
func waitFile(t *testing.T, check func() bool) {
	t.Helper()
	end := time.Now().Add(3 * time.Second)
	for !check() && time.Now().Before(end) {
		time.Sleep(10 * time.Millisecond)
	}
	if !check() {
		t.Fatal("file state timeout")
	}
}

// closeFile 给出明确生命周期预算，不依赖测试进程退出。
func closeFile(p *Publisher) bool {
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	return p.Close(ctx)
}

// TestFileRecovery 验证故障后重启，原始 ID、时间和字节完全保留。
func TestFileRecovery(t *testing.T) {
	o := fileOptions(t.TempDir())
	p := publisherFor(t, transportFunc(offlineFile), o)
	original := eventFor(t)
	if !p.Publish(context.Background(), original) {
		t.Fatal("append failed")
	}
	waitFile(t, func() bool { return p.Metrics().FileRetries > 0 })
	if closeFile(p) {
		t.Fatal("undelivered files must remain")
	}
	received := make(chan []byte, 1)
	p = publisherFor(t, transportFunc(func(_ context.Context, e *Event) (Receipt, error) {
		received <- e.Bytes()
		return Receipt{"case", "DUPLICATE"}, nil
	}), o)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if !p.Flush(ctx) {
		t.Fatal("did not drain")
	}
	if !bytes.Equal(<-received, original.Bytes()) || p.Metrics().FileRecovered != 1 || p.Metrics().FileBufferedBytes != 0 {
		t.Fatal("recovery mismatch")
	}
}

// TestFileQuotaAndDirectFallback 满配额拒绝或有界直发，不覆盖已有记录。
func TestFileQuotaAndDirectFallback(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.MaxFiles = 1
	p := publisherFor(t, transportFunc(offlineFile), o)
	if !p.Publish(context.Background(), eventFor(t)) {
		t.Fatal("first append failed")
	}
	time.Sleep(150 * time.Millisecond)
	if p.Publish(context.Background(), eventFor(t)) {
		t.Fatal("quota not enforced")
	}
	if p.Metrics().FileRetainedFiles != 1 {
		t.Fatal("lost record")
	}
	closeFile(p)
	o.FileBuffer.Overflow = FileDirectSend
	var calls atomic.Int32
	p = publisherFor(t, transportFunc(func(context.Context, *Event) (Receipt, error) { calls.Add(1); return Receipt{}, errors.New("offline") }), o)
	if !p.Publish(context.Background(), eventFor(t)) {
		t.Fatal("direct queue rejected")
	}
	waitFile(t, func() bool { return calls.Load() > 0 })
	if p.Metrics().FileDirectQueued != 1 || p.Metrics().CallerRuns != 0 {
		t.Fatal("fallback wrong")
	}
}

// TestFileOwnership 同目录并发实例与身份变化均在启动阻止。
func TestFileOwnership(t *testing.T) {
	o := fileOptions(t.TempDir())
	p := publisherFor(t, transportFunc(offlineFile), o)
	if other, err := NewPublisher(transportFunc(offlineFile), o); err == nil {
		closeFile(other)
		t.Fatal("lock not enforced")
	}
	closeFile(p)
	o.FileBuffer.QueueIdentity = "different"
	if other, err := NewPublisher(transportFunc(offlineFile), o); err == nil {
		closeFile(other)
		t.Fatal("identity not enforced")
	}
}

// TestFileCorruption 损坏和临时文件保留占用，健康数据不会被阻塞。
func TestFileCorruption(t *testing.T) {
	dir := t.TempDir()
	o := fileOptions(dir)
	p := publisherFor(t, transportFunc(offlineFile), o)
	p.Publish(context.Background(), eventFor(t))
	closeFile(p)
	files, _ := filepath.Glob(filepath.Join(dir, "*.sealed"))
	for _, name := range files {
		if err := os.WriteFile(name, []byte("bad"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(dir, "0000000000000000000000000000000000000000000000000000000000000000-00000000-0000-0000-0000-000000000001.bad"), []byte("x"), 0600); err != nil {
		t.Fatal(err)
	}
	p = publisherFor(t, transportFunc(okTransport), o)
	waitFile(t, func() bool { return p.Metrics().FileQuarantined == 2 })
	p.Publish(context.Background(), eventFor(t))
	waitFile(t, func() bool { return p.Metrics().FileAcknowledged == 1 && p.Metrics().FileRetainedFiles == 2 })
	if m := p.Metrics(); m.FileRetainedFiles != 2 || m.FileBufferedBytes != 4 || m.FilePending != 0 {
		t.Fatalf("wrong retained metrics: %+v", m)
	}
}

// TestFileReserveAndMode 最小空闲阈值提前拒绝，SYNC 与文件模式不混用。
func TestFileReserveAndMode(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.MinFreeBytes = 1 << 62
	p := publisherFor(t, transportFunc(okTransport), o)
	if p.Publish(context.Background(), eventFor(t)) || p.Metrics().FileRejected != 1 {
		t.Fatal("reserve ignored")
	}
	closeFile(p)
	o.Mode = Sync
	if other, err := NewPublisher(transportFunc(okTransport), o); err == nil {
		closeFile(other)
		t.Fatal("sync accepted")
	}
}

// TestFileInvalidReceipt 未确认数据重试，另一条合法回执可以回收。
func TestFileInvalidReceipt(t *testing.T) {
	o := fileOptions(t.TempDir())
	var n atomic.Int32
	p := publisherFor(t, transportFunc(func(context.Context, *Event) (Receipt, error) {
		if n.Add(1) == 1 {
			return Receipt{}, nil
		}
		return Receipt{"case", "ACCEPTED"}, nil
	}), o)
	p.Publish(context.Background(), eventFor(t))
	waitFile(t, func() bool { return p.Metrics().FileAcknowledged == 1 })
	if p.Metrics().FileRetries < 1 {
		t.Fatal("invalid receipt accepted")
	}
}

// TestFileCrashHelper 仅子进程执行，落盘后直接退出，不执行 defer。
func TestFileCrashHelper(t *testing.T) {
	dir := os.Getenv("RECONCILE_FILE_CRASH_DIR")
	if dir == "" {
		return
	}
	p, err := NewPublisher(transportFunc(offlineFile), fileOptions(dir))
	if err != nil {
		os.Exit(2)
	}
	if !p.Publish(context.Background(), eventFor(t)) {
		os.Exit(3)
	}
	os.Exit(0)
}

// TestFileProcessCrash 在独立进程中硬退出，验证恢复不依赖优雅 Close。
func TestFileProcessCrash(t *testing.T) {
	dir := t.TempDir()
	cmd := exec.Command(os.Args[0], "-test.run=^TestFileCrashHelper$")
	cmd.Env = append(os.Environ(), "RECONCILE_FILE_CRASH_DIR="+dir)
	if output, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("child failed %v %s", err, output)
	}
	p := publisherFor(t, transportFunc(okTransport), fileOptions(dir))
	waitFile(t, func() bool { return p.Metrics().FileAcknowledged == 1 })
	if p.Metrics().FileRecovered != 1 {
		t.Fatal("crash record missing")
	}
}

// TestFileConcurrentQuota 并发采集不能突破文件配额，关闭后接受数与恢复数一致。
func TestFileConcurrentQuota(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.MaxFiles = 10
	o.FileBuffer.MaxBytes = 4096
	p := publisherFor(t, transportFunc(offlineFile), o)
	original := eventFor(t)
	var accepted atomic.Int32
	var group sync.WaitGroup
	for i := 0; i < 50; i++ {
		group.Add(1)
		go func() {
			defer group.Done()
			if p.Publish(context.Background(), original) {
				accepted.Add(1)
			}
		}()
	}
	group.Wait()
	if accepted.Load() <= 1 || accepted.Load() >= 50 || p.Metrics().FileBufferedBytes > 4096 || p.Metrics().FileRejected != uint64(50-accepted.Load()) {
		t.Fatal("concurrent quota violated")
	}
	closeFile(p)
	p = publisherFor(t, transportFunc(okTransport), o)
	waitFile(t, func() bool { return p.Metrics().FileAcknowledged == uint64(accepted.Load()) })
}

// TestSegmentRotation 验证百条事件共用少量段，切割不超过上限，恢复后清理段与确认文件。
func TestSegmentRotation(t *testing.T) {
	dir := t.TempDir()
	o := fileOptions(dir)
	o.FileBuffer.SegmentMaxBytes = 4096
	p := publisherFor(t, transportFunc(offlineFile), o)
	original := eventFor(t)
	var group sync.WaitGroup
	var accepted atomic.Int32
	for i := 0; i < 100; i++ {
		group.Add(1)
		go func() {
			defer group.Done()
			if p.Publish(context.Background(), original) {
				accepted.Add(1)
			}
		}()
	}
	group.Wait()
	if accepted.Load() != 100 || p.Metrics().FileRetainedFiles <= 1 || p.Metrics().FileRetainedFiles >= 30 {
		t.Fatalf("unexpected segment stats: %+v", p.Metrics())
	}
	closeFile(p)
	files, _ := filepath.Glob(filepath.Join(dir, "*.sealed"))
	for _, name := range files {
		info, _ := os.Stat(name)
		if info.Size() > 4096 {
			t.Fatal("segment overflow")
		}
	}
	p = publisherFor(t, transportFunc(okTransport), o)
	waitFile(t, func() bool { return p.Metrics().FileRetainedFiles == 0 })
	if p.Metrics().FileAcknowledged != 100 {
		t.Fatal("missing recovered events")
	}
	acks, _ := filepath.Glob(filepath.Join(dir, "*.ack"))
	if len(acks) != 0 {
		t.Fatal("checkpoint files not removed")
	}
}

// TestSegmentCheckpoint 失败不能跳过同段后续记录，重启从已持久确认位置继续。
func TestSegmentCheckpoint(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.SegmentRollInterval = time.Minute
	o.FileBuffer.CheckpointRecords = 1
	original := eventFor(t)
	var calls atomic.Int32
	p := publisherFor(t, transportFunc(func(context.Context, *Event) (Receipt, error) {
		if calls.Add(1) > 1 {
			return Receipt{}, errors.New("offline")
		}
		return Receipt{"case", "ACCEPTED"}, nil
	}), o)
	for i := 0; i < 3; i++ {
		if !p.Publish(context.Background(), original) {
			t.Fatal("append failed")
		}
	}
	waitFile(t, func() bool { return p.Metrics().FileRetries > 0 })
	if p.Metrics().FileAcknowledged != 1 {
		t.Fatal("advanced over failure")
	}
	closeFile(p)
	p = publisherFor(t, transportFunc(okTransport), o)
	waitFile(t, func() bool { return p.Metrics().FileRetainedFiles == 0 })
	if p.Metrics().FileRecovered != 2 || p.Metrics().FileAcknowledged != 2 {
		t.Fatalf("checkpoint mismatch: %+v", p.Metrics())
	}
}

// TestSegmentLegacyReject 格式不兼容时拒绝接管且保留原文件。
func TestSegmentLegacyReject(t *testing.T) {
	dir := t.TempDir()
	o := fileOptions(dir)
	if err := os.WriteFile(filepath.Join(dir, ".identity"), []byte("reconcile-go-file-v1\n"+o.FileBuffer.QueueIdentity), 0600); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "00000000-0000-0000-0000-000000000001.pending")
	_ = os.WriteFile(path, []byte("original"), 0600)
	if p, err := NewPublisher(transportFunc(okTransport), o); err == nil {
		closeFile(p)
		t.Fatal("accepted incompatible directory")
	}
	raw, _ := os.ReadFile(path)
	if string(raw) != "original" {
		t.Fatal("legacy data altered")
	}
}
