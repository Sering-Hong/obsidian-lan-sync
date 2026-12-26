package main

import (
	"net"
	"sort"
	"strings"
	"unsafe"

	"golang.org/x/sys/windows"
)

// LanAddr 是一个可供平板连接的本机地址。
type LanAddr struct {
	IP        string `json:"ip"`
	Name      string `json:"name"`
	broadcast net.IP
	rank      int
}

// 虚拟机、代理和蓝牙网卡不是真正的局域网
var virtualNIC = []string{"vmware", "hyper-v", "virtualbox", "tap-", "tun", "wintun", "wireguard", "bluetooth", "loopback", "clash", "zerotier", "tailscale", "npcap"}

// lanAddrs 列出真实网卡的 IPv4 地址，有默认网关的排前面。
// 电脑自己开的移动热点（Wi-Fi Direct 虚拟网卡）保留，平板可能就连在上面。
func lanAddrs() []LanAddr {
	size := uint32(32 << 10)
	var buf []byte
	for range 3 {
		buf = make([]byte, size)
		err := windows.GetAdaptersAddresses(windows.AF_INET, windows.GAA_FLAG_INCLUDE_GATEWAYS, 0,
			(*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0])), &size)
		if err == nil {
			break
		}
		if err != windows.ERROR_BUFFER_OVERFLOW {
			return nil
		}
	}
	var out []LanAddr
	for a := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buf[0])); a != nil; a = a.Next {
		if a.OperStatus != windows.IfOperStatusUp {
			continue
		}
		name := windows.UTF16PtrToString(a.FriendlyName)
		id := strings.ToLower(name + " " + windows.UTF16PtrToString(a.Description))
		skip := false
		for _, v := range virtualNIC {
			skip = skip || strings.Contains(id, v)
		}
		if skip {
			continue
		}
		rank := 2
		if a.FirstGatewayAddress != nil {
			rank = 0
		} else if strings.Contains(id, "wi-fi direct") {
			rank, name = 1, "电脑热点"
		}
		for u := a.FirstUnicastAddress; u != nil; u = u.Next {
			ip := u.Address.IP().To4()
			if ip == nil || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
				continue
			}
			mask := net.CIDRMask(int(u.OnLinkPrefixLength), 32)
			bc := make(net.IP, 4)
			for i := range bc {
				bc[i] = ip[i] | ^mask[i]
			}
			out = append(out, LanAddr{IP: ip.String(), Name: name, broadcast: bc, rank: rank})
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].rank < out[j].rank })
	return out
}
