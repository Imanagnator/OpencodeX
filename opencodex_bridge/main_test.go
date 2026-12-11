package main

import "testing"

// v4.5.4 (P2-6): the bridge accepts the Bearer header ONLY. The `?token=`
// query-param fallback was removed because tokens in URLs leak via logs,
// shell history and referrers. These tests pin that contract.
func TestBearerTokenMatches(t *testing.T) {
	const token = "s3cret-token"
	positive := []string{
		"Bearer s3cret-token",
		"Bearer  s3cret-token ",
	}
	for _, h := range positive {
		if !bearerTokenMatches(h, token) {
			t.Fatalf("must accept %q", h)
		}
	}
	negative := []string{
		"",                          // no header
		"Bearer",                    // missing value
		"Bearer wrong-token",        // wrong token
		"bearer s3cret-token",       // wrong scheme casing (Go header Get is case-insensitive for the name, but the scheme word is part of the value)
		"Basic s3cret-token",        // wrong scheme
		"Bearer s3cret-token?extra", // appended junk (query-style token must not pass)
	}
	for _, h := range negative {
		if bearerTokenMatches(h, token) {
			t.Fatalf("must reject %q", h)
		}
	}
}
