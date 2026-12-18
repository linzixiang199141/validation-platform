//go:build !linux && !darwin

package reconcile

import (
	"errors"
	"os"
)

// lockBufferFile 非受支持平台显式拒绝文件模式；默认内存模式不受影响。
func lockBufferFile(f *os.File) error { return errors.New("file buffering requires Linux or macOS") }

// bufferFreeBytes 非受支持平台不伪造磁盘可用空间。
func bufferFreeBytes(path string) (int64, error) {
	return 0, errors.New("file buffering requires Linux or macOS")
}
