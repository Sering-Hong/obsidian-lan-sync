package main

import (
	"crypto/subtle"
	_ "embed"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

//go:embed web/panel.html
var panelHTML []byte

//go:embed web/sakura.webp
var artImage []byte

//go:embed scripts/firewall.ps1
var firewallScript []byte

// Panel 是只给本机用的控制面板：监听 127.0.0.1 随机端口，网址里带一次性密钥，
// 并校验 Host，其他网页无法冒用。
type Panel struct {
	app  *App
	key  string
	host string
}

func StartPanel(app *App) (*Panel, error) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	p := &Panel{app: app, key: randomHex(16), host: ln.Addr().String()}
	srv := &http.Server{Handler: p.handler(), ReadHeaderTimeout: 5 * time.Second}
	go func() { _ = srv.Serve(ln) }()
	return p, os.WriteFile(filepath.Join(app.dataDir, "panel.url"), []byte(p.URL("")), 0o600)
}

func (p *Panel) URL(fragment string) string {
	return "http://" + p.host + "/?k=" + p.key + fragment
}

func (p *Panel) Open(fragment string) { openPanelWindow(p.URL(fragment)) }

func (p *Panel) handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
		_, _ = w.Write(panelHTML)
	})
	mux.HandleFunc("GET /sakura.webp", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "image/webp")
		_, _ = w.Write(artImage)
	})
	mux.HandleFunc("GET /qr.png", p.qr)
	mux.HandleFunc("GET /state", p.state)
	action := func(name string, fn func(r *http.Request) error) {
		mux.HandleFunc("POST /"+name, func(w http.ResponseWriter, r *http.Request) {
			if err := fn(r); err != nil {
				apiError(w, http.StatusBadRequest, "failed", err.Error())
				return
			}
			p.state(w, r)
		})
	}
	a := p.app
	action("pin", func(*http.Request) error { a.pairing.New(); return nil })
	action("pin/cancel", func(*http.Request) error { a.pairing.Cancel(); return nil })
	action("rescan", func(*http.Request) error { a.index.MarkDirty(); return nil })
	action("firewall", func(*http.Request) error {
		return openFirewall(a.dataDir, strconv.Itoa(a.port), strconv.Itoa(a.cfg.Get().DiscoveryPort))
	})
	action("autostart", func(r *http.Request) error { return setAutostart(r.URL.Query().Get("on") == "1") })
	action("open-config", func(*http.Request) error { return a.openConfig() })
	action("open-vault", func(*http.Request) error { return openWithShell(a.index.Root()) })
	action("revoke", func(*http.Request) error {
		err := a.cfg.Update(func(s *Settings) { s.AuthToken, s.Devices = randomHex(32), nil })
		if err == nil {
			a.events.Add("已解除全部设备的配对")
		}
		return err
	})
	action("vault", func(r *http.Request) error {
		var req struct{ Path string }
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			return err
		}
		return a.setVault(req.Path)
	})
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		k := r.Header.Get("X-Panel-Key")
		if k == "" && r.Method == http.MethodGet {
			k = r.URL.Query().Get("k")
		}
		if r.Host != p.host || subtle.ConstantTimeCompare([]byte(k), []byte(p.key)) != 1 {
			http.Error(w, "请从托盘图标打开面板", http.StatusForbidden)
			return
		}
		mux.ServeHTTP(w, r)
	})
}

func (a *App) openConfig() error {
	c := hidden("notepad.exe", filepath.Join(a.dataDir, "config.json"))
	c.SysProcAttr = nil
	return c.Start()
}

func (a *App) setVault(dir string) error {
	dir = filepath.Clean(strings.Trim(strings.TrimSpace(dir), `"`))
	if !filepath.IsAbs(dir) {
		return fmt.Errorf("请填写完整路径，例如 D:\\Notes")
	}
	if st, err := os.Stat(dir); err != nil || !st.IsDir() {
		return fmt.Errorf("找不到这个文件夹")
	}
	if dir == a.index.Root() {
		return nil
	}
	if err := a.cfg.Update(func(s *Settings) { s.VaultPath = dir }); err != nil {
		return err
	}
	a.index.SetRoot(dir)
	a.restartWatch(dir)
	a.events.Add("笔记库改为 " + dir)
	return nil
}

func (p *Panel) state(w http.ResponseWriter, _ *http.Request) {
	a := p.app
	s := a.cfg.Get()
	st, count, bytes, updated := a.index.Stats()
	done, total := a.index.Progress()
	pin, remain := a.pairing.Current()
	addrs := lanAddrs()
	if addrs == nil {
		addrs = []LanAddr{}
	}
	if s.Devices == nil {
		s.Devices = []Device{}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"state": st, "files": count, "bytes": bytes, "updated": updated.Unix(), "hashDone": done, "hashTotal": total,
		"vault": s.VaultPath, "device": s.DeviceName, "addrs": addrs, "port": a.port, "devices": s.Devices,
		"pin": pin, "pinRemain": int(remain.Seconds()), "pinTotal": int(pinTTL.Seconds()),
		"autostart": autostartEnabled(), "firewall": a.firewallCached(), "events": a.events.Recent(), "now": time.Now().Unix(),
	})
}

// qr 编码一个深链接，平板系统相机扫到后直接带着地址和 PIN 打开 App。
func (p *Panel) qr(w http.ResponseWriter, _ *http.Request) {
	pin, _ := p.app.pairing.Current()
	addrs := lanAddrs()
	if pin == "" || len(addrs) == 0 {
		http.NotFound(w, nil)
		return
	}
	q := url.Values{"host": {addrs[0].IP}, "port": {strconv.Itoa(p.app.port)}, "pin": {pin}, "fp": {p.app.fingerprint}}
	code, err := qrcode.New("modusync://pair?"+q.Encode(), qrcode.Medium)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	code.DisableBorder = true
	png, err := code.PNG(-4)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(png)
}
