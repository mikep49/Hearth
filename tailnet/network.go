package main

import (
	"net"
	"net/netip"
	"sync/atomic"

	"tailscale.com/net/netmon"
)

// network is what the phone is connected to. Android 11 and later don't let Go look for itself, so the app
// does it, and says when something changes.
type network struct {
	Interfaces []netInterface `json:"interfaces"`
	// Default is the name of the interface that leads to the internet, or empty without a network.
	Default string `json:"default"`
	// Gateway is the router's address on that interface, if it has one.
	Gateway string `json:"gateway"`
	// Offline says there's no network at all.
	Offline bool `json:"offline"`
}

type netInterface struct {
	Name         string `json:"name"`
	Index        int    `json:"index"`
	MTU          int    `json:"mtu"`
	Up           bool   `json:"up"`
	Loopback     bool   `json:"loopback"`
	PointToPoint bool   `json:"pointToPoint"`
	Multicast    bool   `json:"multicast"`
	// Addresses are written with their prefix length, such as "192.168.1.5/24".
	Addresses []string `json:"addresses"`
}

// interfaces is the phone's network interfaces as the app last reported them.
var interfaces atomic.Pointer[[]netmon.Interface]

// networkChanged takes the app's report, and has the device look at its connections again.
func (n *node) networkChanged(now network) {
	list := now.toNetmon()
	if interfaces.Swap(&list) == nil {
		netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) { return *interfaces.Load(), nil })
	}
	setDefaultRoute(now.Default, now.Gateway)
	n.setOffline(now.Offline)
	if srv, _, err := n.client(); err == nil {
		if mon, ok := srv.Sys().NetMon.GetOK(); ok {
			mon.InjectEvent()
		}
	}
}

func (w network) toNetmon() []netmon.Interface {
	list := make([]netmon.Interface, 0, len(w.Interfaces))
	for _, i := range w.Interfaces {
		var flags net.Flags
		for _, f := range []struct {
			on   bool
			flag net.Flags
		}{
			{i.Up, net.FlagUp | net.FlagRunning},
			{i.Loopback, net.FlagLoopback},
			{i.PointToPoint, net.FlagPointToPoint},
			{i.Multicast, net.FlagMulticast},
		} {
			if f.on {
				flags |= f.flag
			}
		}
		addrs := []net.Addr{} // not nil, or netmon would ask the system after all
		for _, a := range i.Addresses {
			p, err := netip.ParsePrefix(a)
			if err != nil {
				continue
			}
			ip := p.Addr().Unmap()
			addrs = append(addrs, &net.IPNet{IP: ip.AsSlice(), Mask: net.CIDRMask(p.Bits(), ip.BitLen())})
		}
		list = append(list, netmon.Interface{
			Interface: &net.Interface{Index: i.Index, MTU: i.MTU, Name: i.Name, Flags: flags},
			AltAddrs:  addrs,
		})
	}
	return list
}
