package main

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const (
	runKey       = `Software\Microsoft\Windows\CurrentVersion\Run`
	runValue     = "ModuLanSync"
	firewallRule = "ModuLanSync"
)

func autostartEnabled() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetStringValue(runValue)
	exe, _ := os.Executable()
	return err == nil && strings.Contains(strings.ToLower(v), strings.ToLower(exe))
}

func setAutostart(on bool) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !on {
		if err := k.DeleteValue(runValue); err != nil && !errors.Is(err, registry.ErrNotExist) {
			return err
		}
		return nil
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	return k.SetStringValue(runValue, `"`+exe+`" --silent`)
}

func hidden(name string, args ...string) *exec.Cmd {
	c := exec.Command(name, args...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	return c
}

// firewallOpen 只看规则在不在，不需要管理员权限。
func firewallOpen() bool {
	return hidden("netsh", "advfirewall", "firewall", "show", "rule", "name="+firewallRule+"-TCP").Run() == nil
}

// openFirewall 以管理员身份运行随程序附带的脚本，会弹出 UAC 确认框。
func openFirewall(dataDir string, port, discovery string) error {
	script := filepath.Join(dataDir, "firewall.ps1")
	if err := os.WriteFile(script, firewallScript, 0o644); err != nil {
		return err
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	verb, _ := windows.UTF16PtrFromString("runas")
	file, _ := windows.UTF16PtrFromString("powershell.exe")
	args, err := windows.UTF16PtrFromString(`-NoProfile -ExecutionPolicy Bypass -File "` + script + `" -Port ` + port + ` -DiscoveryPort ` + discovery + ` -Exe "` + exe + `"`)
	if err != nil {
		return err
	}
	return windows.ShellExecute(0, verb, file, args, nil, windows.SW_SHOWNORMAL)
}

func openWithShell(target string) error {
	verb, _ := windows.UTF16PtrFromString("open")
	file, err := windows.UTF16PtrFromString(target)
	if err != nil {
		return err
	}
	return windows.ShellExecute(0, verb, file, nil, nil, windows.SW_SHOWNORMAL)
}

// openPanelWindow 优先用 Edge 的应用窗口模式打开（没有地址栏），找不到再用默认浏览器。
func openPanelWindow(url string) {
	for _, base := range []registry.Key{registry.CURRENT_USER, registry.LOCAL_MACHINE} {
		k, err := registry.OpenKey(base, `SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\msedge.exe`, registry.QUERY_VALUE)
		if err != nil {
			continue
		}
		edge, _, err := k.GetStringValue("")
		k.Close()
		if err == nil && exec.Command(edge, "--app="+url, "--window-size=1000,680").Start() == nil {
			return
		}
	}
	_ = openWithShell(url)
}

func messageBox(text string) {
	t, _ := windows.UTF16PtrFromString(text)
	c, _ := windows.UTF16PtrFromString(appName)
	_, _ = windows.MessageBox(0, t, c, windows.MB_OK|windows.MB_ICONWARNING)
}

// singleInstance 返回 false 表示已经有一个在运行。句柄随进程存活。
func singleInstance(key string) bool {
	name, _ := windows.UTF16PtrFromString(`Local\` + appID + "-" + key)
	_, err := windows.CreateMutex(nil, false, name)
	return !errors.Is(err, windows.ERROR_ALREADY_EXISTS)
}
