package androidcerts

import (
	"os"
	"path/filepath"
)

// Ensure SSL_CERT_FILE points to the Termux prefix TLS CA bundle so HTTPS calls from Go, curl,
// git, and OpenCode succeed reliably across Android versions.
func init() {
	if os.Getenv("SSL_CERT_FILE") != "" {
		return
	}
	var candidates []string
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		candidates = append(candidates, filepath.Join(prefix, "etc", "tls", "cert.pem"))
	}
	if home := os.Getenv("HOME"); home != "" {
		candidates = append(candidates, filepath.Join(home, ".oc-etc", "cacert.pem"))
	}
	candidates = append(candidates, "/data/data/dev.ocodex/files/usr/etc/tls/cert.pem")
	for _, f := range candidates {
		if fi, err := os.Stat(f); err == nil && fi.Size() > 1024 {
			_ = os.Setenv("SSL_CERT_FILE", f)
			return
		}
	}
}
