// 墨渡：把电脑上的 Obsidian 库单向镜像到局域网内的安卓平板。
package main

import (
	"crypto/tls"
	_ "embed"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"fyne.io/systray"
)

//go:embed assets/icon.ico
var iconICO []byte

var watchCtl struct {
	sync.Mutex
	stop chan struct{}
}

// restartWatch 停掉旧库的监听，改为监听新库。
func (a *App) restartWatch(root string) {
	watchCtl.Lock()
	defer watchCtl.Unlock()
	if watchCtl.stop != nil {
		close(watchCtl.stop)
	}
	watchCtl.stop = nil
	if root == "" {
		return
	}
	watchCtl.stop = make(chan struct{})
	go watchVault(root, a.index.Matcher(), a.index.MarkDirty, watchCtl.stop)
}

var fwCache struct {
	sync.Mutex
	open bool
	at   time.Time
}

// firewallCached 面板每秒轮询一次，netsh 没必要跟着每秒跑。
func (a *App) firewallCached() bool {
	fwCache.Lock()
	defer fwCache.Unlock()
	if time.Since(fwCache.at) > 5*time.Second {
		fwCache.open, fwCache.at = firewallOpen(), time.Now()
	}
	return fwCache.open
}

func main() {
	exe, _ := os.Executable()
	dataDir := flag.String("data", filepath.Join(filepath.Dir(exe), "data"), "配置与缓存所在文件夹")
	silent := flag.Bool("silent", false, "启动时不打开面板（开机自启用）")
	headless := flag.Bool("headless", false, "不显示托盘图标，日志输出到控制台（调试用）")
	flag.Parse()

	if err := run(*dataDir, *silent, *headless); err != nil {
		log.Print(err)
		if !*headless {
			messageBox(err.Error())
		}
		os.Exit(1)
	}
}

func run(dataDir string, silent, headless bool) error {
	dataDir, err := filepath.Abs(dataDir)
	if err != nil {
		return err
	}
	cfg, err := LoadConfig(dataDir)
	if err != nil {
		return err
	}
	if !singleInstance(strings.NewReplacer(`\`, "/", ":", "").Replace(strings.ToLower(dataDir))) {
		if u, err := os.ReadFile(filepath.Join(dataDir, "panel.url")); err == nil && !silent {
			openPanelWindow(string(u))
		}
		return nil
	}
	closeLog := setupLog(dataDir, headless)
	defer closeLog()

	s := cfg.Get()
	cert, fp, err := loadOrCreateCert(dataDir)
	if err != nil {
		return fmt.Errorf("证书加载失败：%w", err)
	}
	app := &App{cfg: cfg, pairing: NewPairing(), fingerprint: fp, dataDir: dataDir, port: s.Port, events: &EventLog{}}
	app.index = NewIndex(s.VaultPath, NewMatcher(s.Ignore), filepath.Join(dataDir, "index.json"))
	app.index.onChange = func(added, changed, removed int) {
		if added < 0 {
			_, n, _, _ := app.index.Stats()
			app.events.Add(fmt.Sprintf("索引完成，共 %d 个文件", n))
			return
		}
		app.events.Add(fmt.Sprintf("笔记有更新：新增 %d，修改 %d，删除 %d", added, changed, removed))
	}

	ln, err := net.Listen("tcp4", net.JoinHostPort(s.Listen, strconv.Itoa(s.Port)))
	if err != nil {
		return fmt.Errorf("端口 %d 被占用，请在 %s 里换一个 port 后重试\n\n%w", s.Port, filepath.Join(dataDir, "config.json"), err)
	}
	srv := &http.Server{
		Handler:           app.APIHandler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       90 * time.Second,
		ErrorLog:          log.New(io.Discard, "", 0), // 平板中途断网属于正常情况
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		TLSNextProto:      map[string]func(*http.Server, *tls.Conn, http.Handler){}, // 只用 HTTP/1.1，大文件更直接
	}
	go func() {
		if err := srv.ServeTLS(ln, "", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Printf("服务退出：%v", err)
		}
	}()

	stop := make(chan struct{})
	go app.index.Run(stop)
	app.index.MarkDirty()
	app.restartWatch(s.VaultPath)
	go app.Discovery(stop)

	panel, err := StartPanel(app)
	if err != nil {
		return fmt.Errorf("控制面板启动失败：%w", err)
	}
	defer os.Remove(filepath.Join(dataDir, "panel.url"))
	log.Printf("%s %s 已启动，端口 %d，笔记库 %s", appName, appVersion, s.Port, s.VaultPath)

	if headless {
		fmt.Println("panel:", panel.URL(""))
		c := make(chan os.Signal, 1)
		signal.Notify(c, os.Interrupt)
		<-c
	} else {
		if !silent {
			panel.Open("")
		}
		runTray(app, panel)
	}
	close(stop)
	return srv.Close()
}

func setupLog(dataDir string, headless bool) func() {
	p := filepath.Join(dataDir, "log.txt")
	if st, err := os.Stat(p); err == nil && st.Size() > 1<<20 {
		_ = os.Rename(p, p+".old")
	}
	f, err := os.OpenFile(p, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		return func() {}
	}
	if headless {
		log.SetOutput(io.MultiWriter(f, os.Stderr))
	} else {
		log.SetOutput(f)
	}
	return func() { f.Close() }
}

func runTray(app *App, panel *Panel) {
	systray.Run(func() {
		systray.SetIcon(iconICO)
		systray.SetTooltip(appName)
		systray.SetOnTapped(func() { panel.Open("") })

		status := systray.AddMenuItem("正在启动…", "")
		status.Disable()
		addr := systray.AddMenuItem("", "")
		addr.Disable()
		systray.AddSeparator()
		pair := systray.AddMenuItem("配对新设备…", "生成 4 位 PIN 码")
		open := systray.AddMenuItem("打开面板", "")
		conf := systray.AddMenuItem("打开配置文件", "改完重启生效")
		systray.AddSeparator()
		auto := systray.AddMenuItemCheckbox("开机自启", "", autostartEnabled())
		quit := systray.AddMenuItem("退出", "")

		go func() {
			t := time.NewTicker(2 * time.Second)
			defer t.Stop()
			for {
				st, n, _, _ := app.index.Stats()
				text := map[string]string{StateScanning: "正在建立索引…", StateMissing: "还没有可用的笔记库"}[st]
				if st == StateReady {
					text = fmt.Sprintf("运行中 · %d 个文件", n)
				}
				status.SetTitle(text)
				systray.SetTooltip(appName + "：" + text)
				ip := "没有连接局域网"
				if l := lanAddrs(); len(l) > 0 {
					ip = fmt.Sprintf("%s:%d", l[0].IP, app.port)
				}
				addr.SetTitle(ip)
				if autostartEnabled() != auto.Checked() {
					if auto.Checked() {
						auto.Uncheck()
					} else {
						auto.Check()
					}
				}
				select {
				case <-t.C:
				case <-pair.ClickedCh:
					app.pairing.New()
					panel.Open("")
				case <-open.ClickedCh:
					panel.Open("")
				case <-conf.ClickedCh:
					_ = app.openConfig()
				case <-auto.ClickedCh:
					if err := setAutostart(!auto.Checked()); err != nil {
						messageBox("设置开机自启失败：" + err.Error())
					}
				case <-quit.ClickedCh:
					systray.Quit()
					return
				}
			}
		}()
	}, nil)
}
