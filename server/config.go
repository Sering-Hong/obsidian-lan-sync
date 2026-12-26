package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const (
	appID      = "obsidian-lan-sync"
	appVersion = "1.0"
	appName    = "墨渡"
)

// Device 是一台配对过的平板。
type Device struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	PairedAt int64  `json:"paired_at"`
	LastSeen int64  `json:"last_seen"`
}

// Settings 对应 data/config.json，可以手工编辑（改完重启程序生效）。
type Settings struct {
	VaultPath     string   `json:"vault_path"`
	DeviceName    string   `json:"device_name"`
	Listen        string   `json:"listen"`
	Port          int      `json:"port"`
	DiscoveryPort int      `json:"discovery_port"`
	Ignore        []string `json:"ignore"`
	ServerID      string   `json:"server_id"`
	AuthToken     string   `json:"auth_token"`
	Devices       []Device `json:"devices"`
}

type Config struct {
	mu   sync.RWMutex
	path string
	s    Settings
}

// DefaultIgnore 是首次生成配置时写入的忽略规则，语法见 ignore.go。
var DefaultIgnore = []string{
	".git/",
	".obsidian/workspace.json",
	".obsidian/workspace-mobile.json",
	".obsidian/plugins/obsidian-git/",
	".obsidian-mobile/workspace*.json",
	".obsidian-mobile/plugins/obsidian-git/",
	"*.tmp",
	"~$*",
	".DS_Store",
	"Thumbs.db",
	"desktop.ini",
	".stfolder",
	".stversions/",
}

func randomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

func LoadConfig(dir string) (*Config, error) {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	c := &Config{path: filepath.Join(dir, "config.json")}
	raw, err := os.ReadFile(c.path)
	switch {
	case err == nil:
		// 记事本可能存成带 BOM 的 UTF-8
		raw = []byte(strings.TrimPrefix(string(raw), "\uFEFF"))
		if err := json.Unmarshal(raw, &c.s); err != nil {
			return nil, errors.New("config.json 格式有误：" + err.Error())
		}
	case !errors.Is(err, os.ErrNotExist):
		return nil, err
	}
	s := &c.s
	if s.DeviceName == "" {
		s.DeviceName, _ = os.Hostname()
	}
	if s.Listen == "" {
		s.Listen = "0.0.0.0"
	}
	if s.Port == 0 {
		s.Port = 27125
	}
	if s.DiscoveryPort == 0 {
		s.DiscoveryPort = 27126
	}
	if s.Ignore == nil {
		s.Ignore = append([]string(nil), DefaultIgnore...)
	}
	if s.ServerID == "" {
		s.ServerID = randomHex(8)
	}
	if s.AuthToken == "" {
		s.AuthToken = randomHex(32)
	}
	return c, c.save()
}

// save 调用者须持有写锁（或尚未共享）。先写临时文件再替换，避免断电留下半个配置。
func (c *Config) save() error {
	raw, err := json.MarshalIndent(&c.s, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(c.path, raw)
}

func writeFileAtomic(path string, raw []byte) error {
	tmp := path + ".new"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func (c *Config) Get() Settings {
	c.mu.RLock()
	defer c.mu.RUnlock()
	s := c.s
	s.Ignore = append([]string(nil), c.s.Ignore...)
	s.Devices = append([]Device(nil), c.s.Devices...)
	return s
}

func (c *Config) Update(fn func(*Settings)) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	fn(&c.s)
	return c.save()
}

func (c *Config) AddDevice(id, name string) error {
	now := time.Now().Unix()
	return c.Update(func(s *Settings) {
		for i := range s.Devices {
			if s.Devices[i].ID == id {
				s.Devices[i].Name, s.Devices[i].PairedAt, s.Devices[i].LastSeen = name, now, now
				return
			}
		}
		s.Devices = append(s.Devices, Device{ID: id, Name: name, PairedAt: now, LastSeen: now})
	})
}

func (c *Config) TouchDevice(id string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for i := range c.s.Devices {
		if c.s.Devices[i].ID == id {
			c.s.Devices[i].LastSeen = time.Now().Unix()
			_ = c.save()
			return
		}
	}
}
