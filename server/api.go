package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// App 把各模块串起来。
type App struct {
	cfg         *Config
	index       *Index
	pairing     *Pairing
	fingerprint string
	dataDir     string
	port        int
	events      *EventLog
}

// EventLog 保存最近的事件，供面板显示。
type EventLog struct {
	mu   sync.Mutex
	list []Event
}

type Event struct {
	Time int64  `json:"time"`
	Text string `json:"text"`
}

func (l *EventLog) Add(text string) {
	log.Print(text)
	l.mu.Lock()
	defer l.mu.Unlock()
	l.list = append(l.list, Event{time.Now().Unix(), text})
	if len(l.list) > 30 {
		l.list = l.list[len(l.list)-30:]
	}
}

func (l *EventLog) Recent() []Event {
	l.mu.Lock()
	defer l.mu.Unlock()
	out := make([]Event, 0, len(l.list))
	for i := len(l.list) - 1; i >= 0; i-- {
		out = append(out, l.list[i])
	}
	return out
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func apiError(w http.ResponseWriter, code int, id, msg string) {
	writeJSON(w, code, map[string]any{"error": id, "message": msg})
}

func (a *App) APIHandler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/ping", a.handlePing)
	mux.HandleFunc("POST /api/pair", a.handlePair)
	mux.HandleFunc("GET /api/manifest", a.auth(a.handleManifest))
	mux.HandleFunc("GET /api/file", a.auth(a.handleFile))
	return mux
}

func (a *App) auth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		got, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if !ok || subtle.ConstantTimeCompare([]byte(got), []byte(a.cfg.Get().AuthToken)) != 1 {
			apiError(w, http.StatusUnauthorized, "unauthorized", "令牌无效，请重新配对")
			return
		}
		next(w, r)
	}
}

func (a *App) handlePing(w http.ResponseWriter, _ *http.Request) {
	s := a.cfg.Get()
	state, _, _, _ := a.index.Stats()
	writeJSON(w, http.StatusOK, map[string]any{
		"app": appID, "device": s.DeviceName, "version": appVersion, "id": s.ServerID, "state": state,
	})
}

func (a *App) handlePair(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Pin        string `json:"pin"`
		DeviceName string `json:"device_name"`
		DeviceID   string `json:"device_id"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&req); err != nil {
		apiError(w, http.StatusBadRequest, "bad_request", "请求格式有误")
		return
	}
	res, left := a.pairing.Try(strings.TrimSpace(req.Pin))
	switch res {
	case PairNoPin:
		apiError(w, http.StatusForbidden, string(res), "电脑上没有有效的 PIN 码，请重新生成")
		return
	case PairBlocked:
		a.events.Add("PIN 码输错次数过多，已作废")
		apiError(w, http.StatusForbidden, string(res), "输错次数过多，请在电脑上重新生成 PIN 码")
		return
	case PairWrong:
		writeJSON(w, http.StatusForbidden, map[string]any{"error": string(res), "message": "PIN 码不对", "attempts_left": left})
		return
	}
	name := clip(strings.TrimSpace(req.DeviceName), 40)
	if name == "" {
		name = "Android 平板"
	}
	id := clip(req.DeviceID, 64)
	if id == "" {
		id = name
	}
	if err := a.cfg.AddDevice(id, name); err != nil {
		log.Printf("保存配置失败：%v", err)
		apiError(w, http.StatusInternalServerError, "save_failed", "电脑端无法保存配置")
		return
	}
	a.events.Add("已与「" + name + "」配对")
	s := a.cfg.Get()
	writeJSON(w, http.StatusOK, map[string]any{"token": s.AuthToken, "id": s.ServerID, "device": s.DeviceName})
}

func clip(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n])
	}
	return s
}

func (a *App) handleManifest(w http.ResponseWriter, r *http.Request) {
	snap := a.index.Snapshot()
	switch snap.State {
	case StateMissing:
		apiError(w, http.StatusServiceUnavailable, StateMissing, "电脑上找不到笔记库文件夹")
		return
	case StateScanning:
		apiError(w, http.StatusServiceUnavailable, StateScanning, "电脑正在建立索引，请稍后再试")
		return
	}
	a.cfg.TouchDevice(r.Header.Get("X-Device-Id"))
	s := a.cfg.Get()
	writeJSON(w, http.StatusOK, map[string]any{
		"id": s.ServerID, "vault": filepath.Base(a.index.Root()),
		"ignore": append(append([]string{}, builtinIgnore...), s.Ignore...),
		// 电脑上还在、但此刻读不了的文件：平板不得据此删除
		"unreadable": snap.Unreadable,
		"files":      snap.Files,
	})
}

// cleanRel 拒绝一切不是“库内规范相对路径”的输入。
func cleanRel(p string) (string, bool) {
	if p == "" || !utf8.ValidString(p) || strings.ContainsAny(p, "\\\x00:") || strings.HasPrefix(p, "/") {
		return "", false
	}
	if path.Clean(p) != p || p == ".." || strings.HasPrefix(p, "../") {
		return "", false
	}
	return p, true
}

// handleFile 三道防线：路径必须规范、必须在清单里、只能通过 os.Root 打开（系统层面禁止越界）。
func (a *App) handleFile(w http.ResponseWriter, r *http.Request) {
	rel, ok := cleanRel(r.URL.Query().Get("path"))
	if !ok {
		apiError(w, http.StatusBadRequest, "bad_path", "路径不合法")
		return
	}
	e, ok := a.index.Lookup(rel)
	if !ok {
		apiError(w, http.StatusNotFound, "not_found", "清单里没有这个文件")
		return
	}
	root, err := os.OpenRoot(a.index.Root())
	if err != nil {
		apiError(w, http.StatusServiceUnavailable, StateMissing, "电脑上找不到笔记库文件夹")
		return
	}
	defer root.Close()
	f, err := root.Open(filepath.FromSlash(rel))
	if err != nil {
		a.index.MarkDirty()
		if errors.Is(err, os.ErrNotExist) {
			apiError(w, http.StatusNotFound, "not_found", "文件刚刚被删除")
		} else {
			apiError(w, http.StatusConflict, "busy", "文件正被占用")
		}
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil || st.IsDir() || st.Size() != e.Size || st.ModTime().UnixNano() != e.MtimeNs {
		// 清单生成后文件又变了：让平板稍后按新清单重取
		a.index.MarkDirty()
		apiError(w, http.StatusConflict, "changed", "文件刚刚被修改")
		return
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("ETag", `"`+e.Sha256+`"`)
	http.ServeContent(w, r, "", st.ModTime(), f)
}
