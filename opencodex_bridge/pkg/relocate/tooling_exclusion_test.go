package relocate

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// ── P0-1: patch-prefix must never rewrite its own relocation tooling ─────────
//
// The installed hook scripts carry the literal source package string in their
// `--from="com.termux"` flags. One Post-Invoke pass used to rewrite them into
// `--from="dev.ocodex"` no-ops, silently breaking every later fresh install.

func TestPatchDirectoryExcludesOwnTooling(t *testing.T) {
	prefix := t.TempDir()
	// Mirror the production layout under $PREFIX.
	_ = os.MkdirAll(filepath.Join(prefix, "bin"), 0o755)
	_ = os.MkdirAll(filepath.Join(prefix, "libexec", "ocodex"), 0o755)
	_ = os.MkdirAll(filepath.Join(prefix, "etc", "apt", "apt.conf.d"), 0o755)
	_ = os.MkdirAll(filepath.Join(prefix, "lib", "pkgdata"), 0o755)

	hookSrc := "--from=\"com.termux\" --to=\"dev.ocodex\""
	toolFiles := []string{
		filepath.Join(prefix, "bin", "patch-prefix"),
		filepath.Join(prefix, "bin", "dpkg"),
		filepath.Join(prefix, "bin", "dpkg.real"),
		filepath.Join(prefix, "libexec", "ocodex", "relocate-debs"),
		filepath.Join(prefix, "etc", "apt", "apt.conf.d", "99-ocodex-relocate"),
	}
	for _, f := range toolFiles {
		if err := os.WriteFile(f, []byte("#!/bin/sh\nexec bridge "+hookSrc+"\n"), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	// A normal package payload that MUST still be patched.
	pkgFile := filepath.Join(prefix, "lib", "pkgdata", "tool.conf")
	if err := os.WriteFile(pkgFile, []byte("prefix=/data/data/com.termux/files/usr\n"), 0o644); err != nil {
		t.Fatal(err)
	}

	patched, err := PatchDirectory(prefix, []byte("com.termux"), []byte("dev.ocodex"), "")
	if err != nil {
		t.Fatalf("PatchDirectory error: %v", err)
	}
	if patched != 1 {
		t.Fatalf("expected exactly 1 patched item (package payload), got %d", patched)
	}
	for _, f := range toolFiles {
		data, _ := os.ReadFile(f)
		if !strings.Contains(string(data), "com.termux") {
			t.Fatalf("own tooling was self-patched: %s", f)
		}
	}
	got, _ := os.ReadFile(pkgFile)
	if !strings.Contains(string(got), "dev.ocodex") {
		t.Fatalf("package payload not patched: %s", string(got))
	}
}

// TestRelocateDebFileAlreadyRelocatedIsNoOp guards the repeated-install path:
// re-running the relocation on an already-rewritten .deb must not corrupt it.
func TestReplaceBytesNoOpWhenSourceAbsent(t *testing.T) {
	buf := []byte("nothing to see here")
	if ReplaceBytesInPlace(buf, []byte("com.termux"), []byte("dev.ocodex")) {
		t.Fatal("replacement must report changed=false when source absent")
	}
}
