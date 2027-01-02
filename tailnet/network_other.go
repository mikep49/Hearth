//go:build !android

package main

// Elsewhere, as in tests, Tailscale finds the default route itself.
func setDefaultRoute(name, gateway string) {}
