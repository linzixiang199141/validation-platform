//go:build linux || darwin

package reconcile

import (
	"os"
	"syscall"
)

// lockBufferFile 使用进程级独占非阻塞锁；关闭描述符自动释放。
func lockBufferFile(f *os.File) error {
	return syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB)
}

// bufferFreeBytes 返回当前用户可写空间，不能用包含系统预留的总空闲量。
func bufferFreeBytes(path string) (int64, error) {
	var stat syscall.Statfs_t
	err := syscall.Statfs(path, &stat)
	return int64(stat.Bavail) * int64(stat.Bsize), err
}
