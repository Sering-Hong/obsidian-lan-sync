package main

import (
	"log"
	"path/filepath"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// watchVault 用 ReadDirectoryChangesW 递归监听整个库，只要有未被忽略的变化就调用 onDirty。
// 关闭 stop 后退出。
func watchVault(root string, m *Matcher, onDirty func(), stop <-chan struct{}) {
	for {
		if err := watchOnce(root, m, onDirty, stop); err != nil {
			log.Printf("监听中断，5 秒后重试：%v", err)
		}
		select {
		case <-stop:
			return
		case <-time.After(5 * time.Second):
			onDirty() // 断开期间的变化靠一次重扫补上
		}
	}
}

func watchOnce(root string, m *Matcher, onDirty func(), stop <-chan struct{}) error {
	p, err := windows.UTF16PtrFromString(root)
	if err != nil {
		return err
	}
	h, err := windows.CreateFile(p, windows.FILE_LIST_DIRECTORY,
		windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE|windows.FILE_SHARE_DELETE, nil,
		windows.OPEN_EXISTING, windows.FILE_FLAG_BACKUP_SEMANTICS|windows.FILE_FLAG_OVERLAPPED, 0)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(h)
	ev, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(ev)

	const mask = windows.FILE_NOTIFY_CHANGE_FILE_NAME | windows.FILE_NOTIFY_CHANGE_DIR_NAME |
		windows.FILE_NOTIFY_CHANGE_SIZE | windows.FILE_NOTIFY_CHANGE_LAST_WRITE
	buf := make([]uint32, 16<<10) // 64 KB，uint32 保证对齐
	raw := unsafe.Slice((*byte)(unsafe.Pointer(&buf[0])), len(buf)*4)
	for {
		ov := windows.Overlapped{HEvent: ev}
		if err := windows.ResetEvent(ev); err != nil {
			return err
		}
		if err := windows.ReadDirectoryChanges(h, &raw[0], uint32(len(raw)), true, mask, nil, &ov, 0); err != nil {
			return err
		}
		for {
			r, err := windows.WaitForSingleObject(ev, 500)
			if err != nil {
				return err
			}
			if r == windows.WAIT_OBJECT_0 {
				break
			}
			select {
			case <-stop:
				_ = windows.CancelIoEx(h, &ov)
				var n uint32
				_ = windows.GetOverlappedResult(h, &ov, &n, true) // 等内核不再写缓冲区
				return nil
			default:
			}
		}
		var n uint32
		if err := windows.GetOverlappedResult(h, &ov, &n, false); err != nil {
			return err
		}
		if n == 0 || relevant(raw[:n], m) { // n==0 表示变化太多溢出，直接重扫
			onDirty()
		}
	}
}

// relevant 过滤掉 .git 之类的忽略项，免得每次 Git 操作都触发重扫。
func relevant(raw []byte, m *Matcher) bool {
	for off := 0; off+12 <= len(raw); {
		info := (*windows.FileNotifyInformation)(unsafe.Pointer(&raw[off]))
		name := windows.UTF16ToString(unsafe.Slice(&info.FileName, info.FileNameLength/2))
		if !m.Match(filepath.ToSlash(name), false) && !m.Match(filepath.ToSlash(name), true) {
			return true
		}
		if info.NextEntryOffset == 0 {
			break
		}
		off += int(info.NextEntryOffset)
	}
	return false
}
