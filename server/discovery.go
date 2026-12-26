package main

import (
	"context"
	"encoding/json"
	"log"
	"net"
	"strconv"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
)

const probeText = "obsidian-lan-sync?"

func allowBroadcast(_, _ string, c syscall.RawConn) error {
	var inner error
	err := c.Control(func(fd uintptr) {
		inner = windows.SetsockoptInt(windows.Handle(fd), windows.SOL_SOCKET, windows.SO_BROADCAST, 1)
	})
	if err != nil {
		return err
	}
	return inner
}

func (a *App) beacon() []byte {
	s := a.cfg.Get()
	raw, _ := json.Marshal(map[string]any{
		"app": appID, "id": s.ServerID, "device": s.DeviceName, "version": appVersion, "port": a.port, "fp": a.fingerprint,
	})
	return raw
}

// Discovery 两条路并行：每 2 秒在各真实网卡上广播一次；收到平板的询问时立即单播应答。
func (a *App) Discovery(stop <-chan struct{}) {
	port := a.cfg.Get().DiscoveryPort
	go a.answerProbes(port, stop)
	t := time.NewTicker(2 * time.Second)
	defer t.Stop()
	for {
		msg := a.beacon()
		for _, addr := range lanAddrs() {
			// 绑定到具体网卡的 IP 再发，否则广播可能从虚拟网卡出去
			lc := net.ListenConfig{Control: allowBroadcast}
			c, err := lc.ListenPacket(context.Background(), "udp4", net.JoinHostPort(addr.IP, "0"))
			if err != nil {
				continue
			}
			_, _ = c.WriteTo(msg, &net.UDPAddr{IP: addr.broadcast, Port: port})
			c.Close()
		}
		select {
		case <-stop:
			return
		case <-t.C:
		}
	}
}

func (a *App) answerProbes(port int, stop <-chan struct{}) {
	c, err := net.ListenPacket("udp4", net.JoinHostPort(a.cfg.Get().Listen, strconv.Itoa(port)))
	if err != nil {
		log.Printf("发现端口 %d 被占用，只能靠定时广播：%v", port, err)
		return
	}
	go func() { <-stop; c.Close() }()
	buf := make([]byte, 256)
	for {
		n, from, err := c.ReadFrom(buf)
		if err != nil {
			select {
			case <-stop:
				return
			case <-time.After(50 * time.Millisecond): // Windows 会把 ICMP 不可达报成读错误
				continue
			}
		}
		if string(buf[:n]) == probeText {
			_, _ = c.WriteTo(a.beacon(), from)
		}
	}
}
