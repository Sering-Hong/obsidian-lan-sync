package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestIgnoreVectors(t *testing.T) {
	raw, err := os.ReadFile("../shared/ignore_vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v struct {
		Patterns []string
		Cases    []struct {
			Path         string
			Dir, Ignored bool
		}
	}
	if err := json.Unmarshal(raw, &v); err != nil {
		t.Fatal(err)
	}
	m := NewMatcher(v.Patterns)
	for _, c := range v.Cases {
		if got := m.Match(c.Path, c.Dir); got != c.Ignored {
			t.Errorf("%s dir=%v: got %v want %v", c.Path, c.Dir, got, c.Ignored)
		}
	}
}

func write(t *testing.T, root, rel, body string) {
	t.Helper()
	p := filepath.Join(root, filepath.FromSlash(rel))
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
		t.Fatal(err)
	}
}

func newApp(t *testing.T) (*App, *httptest.Server, string) {
	t.Helper()
	base := t.TempDir()
	root := filepath.Join(base, "库")
	write(t, root, "笔记/线性代数 #1 & 100%+.md", "内容一")
	write(t, root, "空.md", "")
	write(t, root, "图/大图.bin", strings.Repeat("x", 3<<20))
	write(t, root, ".git/HEAD", "ref")
	write(t, root, ".obsidian/workspace.json", "{}")
	write(t, base, "库外秘密.txt", "secret")
	cfg, err := LoadConfig(filepath.Join(base, "data"))
	if err != nil {
		t.Fatal(err)
	}
	_ = cfg.Update(func(s *Settings) { s.VaultPath = root })
	a := &App{cfg: cfg, pairing: NewPairing(), dataDir: filepath.Join(base, "data"), events: &EventLog{}, port: 1}
	a.index = NewIndex(root, NewMatcher(cfg.Get().Ignore), filepath.Join(base, "data", "index.json"))
	srv := httptest.NewServer(a.APIHandler())
	t.Cleanup(srv.Close)
	return a, srv, root
}

func get(t *testing.T, u, token string) (int, []byte) {
	t.Helper()
	r, _ := http.NewRequest("GET", u, nil)
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, b
}

type manifest struct {
	Files      []FileEntry
	Ignore     []string
	Unreadable []string
}

func TestManifestAndFile(t *testing.T) {
	a, srv, _ := newApp(t)
	tok := a.cfg.Get().AuthToken
	if c, _ := get(t, srv.URL+"/api/manifest", tok); c != 503 {
		t.Fatalf("索引未完成应返回 503，实际 %d", c)
	}
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{"", "错的"} {
		if c, _ := get(t, srv.URL+"/api/manifest", bad); c != 401 {
			t.Fatalf("无效令牌应 401，实际 %d", c)
		}
	}
	c, b := get(t, srv.URL+"/api/manifest", tok)
	var m manifest
	if err := json.Unmarshal(b, &m); c != 200 || err != nil {
		t.Fatal(c, err)
	}
	if len(m.Files) != 3 || len(m.Ignore) == 0 {
		t.Fatalf("清单不对：%s", b)
	}
	for _, f := range m.Files {
		c, body := get(t, srv.URL+"/api/file?path="+url.QueryEscape(f.Path), tok)
		h := sha256.Sum256(body)
		if c != 200 || int64(len(body)) != f.Size || hex.EncodeToString(h[:]) != f.Sha256 {
			t.Errorf("%s 下载不一致，状态 %d", f.Path, c)
		}
	}
}

func TestTraversalBlocked(t *testing.T) {
	a, srv, root := newApp(t)
	// 指向库外的目录联接（不需要管理员权限）
	_ = exec.Command("cmd", "/c", "mklink", "/J", filepath.Join(root, "联接"), filepath.Dir(root)).Run()
	if _, err := os.Lstat(filepath.Join(root, "联接")); err != nil {
		t.Fatal("没能建立目录联接，测试无效")
	}
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	for _, e := range a.index.Snapshot().Files {
		if strings.HasPrefix(e.Path, "联接") {
			t.Fatalf("跟随了目录联接：%s", e.Path)
		}
	}
	for _, p := range []string{"", "..", "../库外秘密.txt", "笔记/../../库外秘密.txt", "..\\库外秘密.txt", "/etc/passwd", "C:/Windows/win.ini", "C:\\Windows\\win.ini",
		"联接/库外秘密.txt", ".git/HEAD", ".obsidian/workspace.json", "空.md::$DATA", "./空.md", "空.md/", "空.md\x00", "//server/share"} {
		if c, b := get(t, srv.URL+"/api/file?path="+url.QueryEscape(p), a.cfg.Get().AuthToken); c == 200 || bytes.Contains(b, []byte("secret")) {
			t.Errorf("%q 不应该能下载，状态 %d", p, c)
		}
	}
}

func TestIncrementalScan(t *testing.T) {
	a, srv, root := newApp(t)
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	write(t, root, "空.md", "不空了")
	// 清单过期时服务端要拒绝，而不是发一份对不上的内容
	if c, _ := get(t, srv.URL+"/api/file?path="+url.QueryEscape("空.md"), a.cfg.Get().AuthToken); c != 409 {
		t.Fatalf("应返回 409，实际 %d", c)
	}
	write(t, root, "新 文件.md", "新")
	_ = os.RemoveAll(filepath.Join(root, "图"))
	var got [3]int
	a.index.onChange = func(x, y, z int) { got = [3]int{x, y, z} }
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	if got != [3]int{1, 1, 1} {
		t.Fatalf("变化统计 %v", got)
	}
	// 库消失后绝不能给出一份空清单
	if err := os.Rename(root, root+"2"); err != nil {
		t.Fatal(err)
	}
	if a.index.Scan() == nil {
		t.Fatal("应当报错")
	}
	if c, _ := get(t, srv.URL+"/api/manifest", a.cfg.Get().AuthToken); c != 503 {
		t.Fatalf("库不存在应 503，实际 %d", c)
	}
}

func TestLockedFileIsProtected(t *testing.T) {
	a, _, root := newApp(t)
	release := lockExclusive(t, filepath.Join(root, "空.md"))
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	s := a.index.Snapshot()
	if len(s.Unreadable) != 1 || s.Unreadable[0] != "空.md" {
		t.Fatalf("被占用的文件应列入 unreadable：%v", s.Unreadable)
	}
	release()
	if err := a.index.Scan(); err != nil {
		t.Fatal(err)
	}
	if s := a.index.Snapshot(); len(s.Unreadable) != 0 || len(s.Files) != 3 {
		t.Fatalf("释放后应恢复：%v", s.Unreadable)
	}
}

func TestWatcher(t *testing.T) {
	a, _, root := newApp(t)
	stop := make(chan struct{})
	defer close(stop)
	hits := make(chan struct{}, 100)
	go watchVault(root, a.index.Matcher(), func() { hits <- struct{}{} }, stop)
	time.Sleep(300 * time.Millisecond)
	write(t, root, ".git/index", "x")
	write(t, root, ".obsidian/workspace.json", "{1}")
	select {
	case <-hits:
		// 目录自身的修改时间变化也会上报，属于允许的多扫一次，不算错
	case <-time.After(700 * time.Millisecond):
	}
	for len(hits) > 0 {
		<-hits
	}
	write(t, root, "深/一/层/新.md", "x")
	select {
	case <-hits:
	case <-time.After(3 * time.Second):
		t.Fatal("没有收到变化通知")
	}
}

func TestPairing(t *testing.T) {
	a, srv, _ := newApp(t)
	pair := func(pin string) (int, map[string]any) {
		b, _ := json.Marshal(map[string]string{"pin": pin, "device_name": "平板", "device_id": "d1"})
		res, err := http.Post(srv.URL+"/api/pair", "application/json", bytes.NewReader(b))
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		var m map[string]any
		_ = json.NewDecoder(res.Body).Decode(&m)
		return res.StatusCode, m
	}
	if c, m := pair("0000"); c != 403 || m["error"] != "no_active_pin" {
		t.Fatal(c, m)
	}
	pin, _ := a.pairing.New()
	wrong := "0000"
	if pin == wrong {
		wrong = "0001"
	}
	if c, m := pair(wrong); c != 403 || m["attempts_left"] != 4.0 {
		t.Fatal(c, m)
	}
	c, m := pair(pin)
	if c != 200 || m["token"] != a.cfg.Get().AuthToken {
		t.Fatal(c, m)
	}
	if c, _ := pair(pin); c != 403 {
		t.Fatal("PIN 只能用一次")
	}
	pin, _ = a.pairing.New()
	wrong = "0000"
	if pin == wrong {
		wrong = "0001"
	}
	for range 5 {
		pair(wrong)
	}
	if c, _ := pair(pin); c != 403 {
		t.Fatal("输错 5 次后应作废")
	}
	pin, _ = a.pairing.New()
	a.pairing.now = func() time.Time { return time.Now().Add(pinTTL) }
	if r, _ := a.pairing.Try(pin); r != PairNoPin {
		t.Fatal("过期后应作废")
	}
}

func TestPanelRejectsOthers(t *testing.T) {
	a, _, _ := newApp(t)
	p := &Panel{app: a, key: "k", host: "127.0.0.1:9"}
	try := func(host, key string) int {
		r := httptest.NewRequest("GET", "http://"+host+"/sakura.webp", nil)
		r.Header.Set("X-Panel-Key", key)
		w := httptest.NewRecorder()
		p.handler().ServeHTTP(w, r)
		return w.Code
	}
	if try("127.0.0.1:9", "k") != 200 || try("127.0.0.1:9", "") != 403 || try("evil.example:9", "k") != 403 {
		t.Fatal("面板鉴权不对")
	}
}
