package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// FileEntry 是清单里的一行。path 一律用 / 分隔，mtime 为秒。
type FileEntry struct {
	Path    string `json:"path"`
	Size    int64  `json:"size"`
	Mtime   int64  `json:"mtime"`
	Sha256  string `json:"sha256"`
	MtimeNs int64  `json:"-"`
}

type cacheEntry struct {
	Size    int64  `json:"s"`
	MtimeNs int64  `json:"m"`
	Sha256  string `json:"h"`
}

type cacheFile struct {
	Root  string                `json:"root"`
	Files map[string]cacheEntry `json:"files"`
}

const (
	StateScanning = "scanning"
	StateReady    = "ready"
	StateMissing  = "vault_missing"
)

type Snapshot struct {
	State      string
	Files      []FileEntry
	Unreadable []string
	Bytes      int64
	UpdatedAt  time.Time
}

// Index 在内存里维护整个库的清单。平板来取清单时只读内存，不碰硬盘。
type Index struct {
	cachePath string

	scanMu sync.Mutex // 同一时间只跑一次扫描

	mu         sync.RWMutex
	root       string
	matcher    *Matcher
	state      string
	files      map[string]FileEntry
	unreadable []string // 存在但暂时读不了的文件，或以 / 结尾的文件夹；平板不得删除
	bytes      int64
	updatedAt  time.Time

	hashDone, hashTotal atomic.Int64
	dirty               chan struct{}
	onChange            func(added, changed, removed int)
}

func NewIndex(root string, m *Matcher, cachePath string) *Index {
	return &Index{root: root, matcher: m, cachePath: cachePath, state: StateScanning,
		files: map[string]FileEntry{}, dirty: make(chan struct{}, 1)}
}

func (ix *Index) MarkDirty() {
	select {
	case ix.dirty <- struct{}{}:
	default:
	}
}

func (ix *Index) SetRoot(root string) {
	ix.mu.Lock()
	ix.root, ix.state, ix.files, ix.unreadable = root, StateScanning, map[string]FileEntry{}, nil
	ix.mu.Unlock()
	ix.MarkDirty()
}

func (ix *Index) Root() string { ix.mu.RLock(); defer ix.mu.RUnlock(); return ix.root }

func (ix *Index) Matcher() *Matcher { return ix.matcher }

func (ix *Index) Progress() (done, total int64) { return ix.hashDone.Load(), ix.hashTotal.Load() }

func (ix *Index) Lookup(rel string) (FileEntry, bool) {
	ix.mu.RLock()
	defer ix.mu.RUnlock()
	e, ok := ix.files[rel]
	return e, ok && ix.state == StateReady
}

func (ix *Index) Stats() (state string, count int, bytes int64, updated time.Time) {
	ix.mu.RLock()
	defer ix.mu.RUnlock()
	return ix.state, len(ix.files), ix.bytes, ix.updatedAt
}

func (ix *Index) Snapshot() Snapshot {
	ix.mu.RLock()
	defer ix.mu.RUnlock()
	s := Snapshot{State: ix.state, Bytes: ix.bytes, UpdatedAt: ix.updatedAt,
		Files: make([]FileEntry, 0, len(ix.files)), Unreadable: append([]string{}, ix.unreadable...)}
	for _, e := range ix.files {
		s.Files = append(s.Files, e)
	}
	sort.Slice(s.Files, func(i, j int) bool { return s.Files[i].Path < s.Files[j].Path })
	return s
}

// Run 等待“有变化”的信号，合并短时间内的连续变化后重扫。
// 重扫只比对大小和修改时间，只有变了的文件才重新算哈希。
func (ix *Index) Run(stop <-chan struct{}) {
	periodic := time.NewTicker(10 * time.Minute) // 兜底：防止系统漏报变化
	defer periodic.Stop()
	for {
		select {
		case <-stop:
			return
		case <-periodic.C:
		case <-ix.dirty:
			deadline := time.After(3 * time.Second)
		settle:
			for {
				select {
				case <-ix.dirty:
				case <-time.After(600 * time.Millisecond):
					break settle
				case <-deadline:
					break settle
				}
			}
		}
		if err := ix.Scan(); err != nil {
			log.Printf("扫描失败：%v", err)
			time.AfterFunc(5*time.Second, ix.MarkDirty)
		}
	}
}

func (ix *Index) setState(root, st string) {
	ix.mu.Lock()
	if ix.root == root {
		ix.state = st
	}
	ix.mu.Unlock()
}

// Scan 重新对照硬盘，更新内存清单。
func (ix *Index) Scan() error {
	ix.scanMu.Lock()
	defer ix.scanMu.Unlock()

	ix.mu.RLock()
	root, old, first := ix.root, ix.files, ix.state != StateReady
	ix.mu.RUnlock()

	if root == "" { // 首次运行，还没选笔记库
		ix.setState(root, StateMissing)
		return nil
	}
	st, err := os.Stat(root)
	if err != nil || !st.IsDir() {
		ix.setState(root, StateMissing)
		return errors.New("找不到笔记库文件夹 " + root)
	}
	vault, err := os.OpenRoot(root)
	if err != nil {
		ix.setState(root, StateMissing)
		return err
	}
	defer vault.Close()

	known := make(map[string]cacheEntry, len(old))
	if first {
		known = ix.loadCache(root)
	}
	for p, e := range old {
		known[p] = cacheEntry{e.Size, e.MtimeNs, e.Sha256}
	}

	next := map[string]FileEntry{}
	var unreadable []string
	var todo []FileEntry
	keepOld := func(rel string) {
		if e, ok := old[rel]; ok {
			next[rel] = e
		}
		unreadable = append(unreadable, rel)
	}

	var walk func(rel string) error
	walk = func(rel string) error {
		entries, err := os.ReadDir(filepath.Join(root, filepath.FromSlash(rel)))
		if err != nil {
			if rel == "" {
				return err
			}
			if errors.Is(err, os.ErrNotExist) {
				return nil // 扫描途中被删掉，下一次变化通知会再扫
			}
			unreadable = append(unreadable, rel+"/")
			for p, e := range old {
				if strings.HasPrefix(p, rel+"/") {
					next[p] = e
				}
			}
			return nil
		}
		for _, d := range entries {
			child := d.Name()
			if rel != "" {
				child = rel + "/" + child
			}
			// 符号链接、目录联接等一律不跟随，避免读到库外面
			if d.Type()&(os.ModeSymlink|os.ModeIrregular|os.ModeDevice|os.ModeNamedPipe) != 0 {
				continue
			}
			if ix.matcher.Match(child, d.IsDir()) {
				continue
			}
			if d.IsDir() {
				if err := walk(child); err != nil {
					return err
				}
				continue
			}
			info, err := os.Lstat(filepath.Join(root, filepath.FromSlash(child)))
			if err != nil {
				if !errors.Is(err, os.ErrNotExist) {
					keepOld(child)
				}
				continue
			}
			e := FileEntry{Path: child, Size: info.Size(), Mtime: info.ModTime().Unix(), MtimeNs: info.ModTime().UnixNano()}
			if k, ok := known[child]; ok && k.Size == e.Size && k.MtimeNs == e.MtimeNs {
				e.Sha256 = k.Sha256
				next[child] = e
			} else {
				todo = append(todo, e)
			}
		}
		return nil
	}
	if err := walk(""); err != nil {
		ix.setState(root, StateMissing)
		return err
	}

	ix.hashDone.Store(0)
	ix.hashTotal.Store(int64(len(todo)))
	results := make([]FileEntry, len(todo))
	errs := make([]error, len(todo))
	var nextJob atomic.Int64
	var wg sync.WaitGroup
	for range min(4, runtime.NumCPU()) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			buf := make([]byte, 256<<10)
			for {
				i := int(nextJob.Add(1)) - 1
				if i >= len(todo) {
					return
				}
				results[i], errs[i] = hashFile(vault, todo[i].Path, buf)
				ix.hashDone.Add(1)
			}
		}()
	}
	wg.Wait()

	retry := false
	for i, e := range results {
		switch {
		case errs[i] == nil:
			next[e.Path] = e
		case errors.Is(errs[i], os.ErrNotExist):
		default:
			// 被别的程序独占或正在写入：保留旧条目，稍后再试
			keepOld(todo[i].Path)
			retry = true
		}
	}
	if retry {
		time.AfterFunc(5*time.Second, ix.MarkDirty)
	}

	var added, changed, removed int
	var total int64
	for p, e := range next {
		total += e.Size
		if o, ok := old[p]; !ok {
			added++
		} else if o.Sha256 != e.Sha256 {
			changed++
		}
	}
	for p := range old {
		if _, ok := next[p]; !ok {
			removed++
		}
	}

	ix.mu.Lock()
	if ix.root != root { // 扫描期间换了库
		ix.mu.Unlock()
		return nil
	}
	ix.files, ix.unreadable, ix.bytes, ix.state, ix.updatedAt = next, unreadable, total, StateReady, time.Now()
	ix.mu.Unlock()

	if first || added+changed+removed > 0 || len(todo) > 0 {
		ix.saveCache(root, next)
	}
	if ix.onChange != nil && (first || added+changed+removed > 0) {
		if first {
			added, changed, removed = -1, 0, 0
		}
		ix.onChange(added, changed, removed)
	}
	return nil
}

var errUnstable = errors.New("文件正在被修改")

// hashFile 算哈希前后各取一次文件信息，读取途中被改动则作废重来。
func hashFile(vault *os.Root, rel string, buf []byte) (FileEntry, error) {
	for range 2 {
		e, err := hashOnce(vault, rel, buf)
		if err == nil || !errors.Is(err, errUnstable) {
			return e, err
		}
		time.Sleep(200 * time.Millisecond)
	}
	return FileEntry{}, errUnstable
}

func hashOnce(vault *os.Root, rel string, buf []byte) (FileEntry, error) {
	f, err := vault.Open(filepath.FromSlash(rel))
	if err != nil {
		return FileEntry{}, err
	}
	defer f.Close()
	before, err := f.Stat()
	if err != nil {
		return FileEntry{}, err
	}
	h := sha256.New()
	n, err := io.CopyBuffer(struct{ io.Writer }{h}, struct{ io.Reader }{f}, buf)
	if err != nil {
		return FileEntry{}, err
	}
	after, err := f.Stat()
	if err != nil {
		return FileEntry{}, err
	}
	if n != before.Size() || after.Size() != before.Size() || !after.ModTime().Equal(before.ModTime()) {
		return FileEntry{}, errUnstable
	}
	return FileEntry{Path: rel, Size: n, Mtime: after.ModTime().Unix(), MtimeNs: after.ModTime().UnixNano(),
		Sha256: hex.EncodeToString(h.Sum(nil))}, nil
}

func (ix *Index) loadCache(root string) map[string]cacheEntry {
	raw, err := os.ReadFile(ix.cachePath)
	if err != nil {
		return map[string]cacheEntry{}
	}
	var c cacheFile
	if json.Unmarshal(raw, &c) != nil || c.Root != root || c.Files == nil {
		return map[string]cacheEntry{}
	}
	return c.Files
}

func (ix *Index) saveCache(root string, files map[string]FileEntry) {
	c := cacheFile{Root: root, Files: make(map[string]cacheEntry, len(files))}
	for p, e := range files {
		c.Files[p] = cacheEntry{e.Size, e.MtimeNs, e.Sha256}
	}
	raw, err := json.Marshal(c)
	if err == nil {
		err = writeFileAtomic(ix.cachePath, raw)
	}
	if err != nil {
		log.Printf("保存索引缓存失败：%v", err)
	}
}
