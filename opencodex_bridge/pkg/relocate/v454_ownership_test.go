package relocate

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// v4.5.4 (P2-5): when the dpkg database is present, patch-prefix must rewrite
// ONLY package-owned files — a user file under $PREFIX that contains the
// source package string must survive untouched. With no database at all the
// historical full walk stays in force (fresh-bootstrap self-heal).

func newOwnedPrefixFixture(t *testing.T) (root, ownedFile, userFile string) {
	t.Helper()
	root = t.TempDir()
	bin := filepath.Join(root, "bin")
	listDir := filepath.Join(root, "var", "lib", "dpkg", "info")
	if err := os.MkdirAll(bin, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(listDir, 0o755); err != nil {
		t.Fatal(err)
	}

	// Package-owned script (as recorded in the dpkg .list database).
	ownedFile = filepath.Join(bin, "hello")
	if err := os.WriteFile(ownedFile, []byte("#!/data/data/com.termux/files/usr/bin/sh\necho hi\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	list := "/data/data/com.termux/files/usr/bin/hello\n/data/data/com.termux/files/usr/bin/missing-from-disk\n"
	if err := os.WriteFile(filepath.Join(listDir, "base.list"), []byte(list), 0o644); err != nil {
		t.Fatal(err)
	}

	// A user file under $PREFIX with the same marker string.
	userFile = filepath.Join(root, "my-notes.txt")
	if err := os.WriteFile(userFile, []byte("my old termux path: /data/data/com.termux/files/usr\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	return root, ownedFile, userFile
}

func TestPatchDirectoryOwnershipFiltersUserFiles(t *testing.T) {
	root, ownedFile, userFile := newOwnedPrefixFixture(t)

	var logged []string
	patched, err := PatchDirectoryLogged(root, []byte("com.termux"), []byte("dev.ocodex"), "", func(p string) {
		logged = append(logged, p)
	})
	if err != nil {
		t.Fatalf("PatchDirectoryLogged error: %v", err)
	}
	if patched != 1 {
		t.Fatalf("expected exactly the owned file patched, got %d (%v)", patched, logged)
	}
	got, _ := os.ReadFile(ownedFile)
	if !strings.Contains(string(got), "dev.ocodex") {
		t.Fatalf("owned file must be patched: %s", string(got))
	}
	gotUser, _ := os.ReadFile(userFile)
	if !strings.Contains(string(gotUser), "com.termux") {
		t.Fatalf("user file under $PREFIX must NOT be rewritten: %s", string(gotUser))
	}
	if len(logged) != 1 || !strings.Contains(logged[0], "bin/hello") {
		t.Fatalf("every patch must be logged: %v", logged)
	}
}

func TestPatchDirectoryFallsBackWithoutDpkgDatabase(t *testing.T) {
	root := t.TempDir()
	bin := filepath.Join(root, "bin")
	if err := os.MkdirAll(bin, 0o755); err != nil {
		t.Fatal(err)
	}
	script := filepath.Join(bin, "hello")
	if err := os.WriteFile(script, []byte("#!/data/data/com.termux/files/usr/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	// No var/lib/dpkg/info at all -> full walk (bootstrap self-heal path).
	patched, err := PatchDirectory(root, []byte("com.termux"), []byte("dev.ocodex"), "")
	if err != nil {
		t.Fatalf("PatchDirectory error: %v", err)
	}
	if patched != 1 {
		t.Fatalf("fallback walk must patch the script, got %d", patched)
	}
	got, _ := os.ReadFile(script)
	if !strings.Contains(string(got), "dev.ocodex") {
		t.Fatalf("fallback walk must relocate the script: %s", string(got))
	}
}

func TestOwnedFileSetMapsBothPrefixForms(t *testing.T) {
	root := t.TempDir()
	listDir := filepath.Join(root, "var", "lib", "dpkg", "info")
	if err := os.MkdirAll(listDir, 0o755); err != nil {
		t.Fatal(err)
	}
	list := strings.Join([]string{
		"/data/data/com.termux/files/usr/bin/old-form",
		"/data/data/dev.ocodex/files/usr/bin/new-form",
		"/data/data/com.termux/files/home/not-in-usr",
		"/system/bin/not-ours",
		"",
	}, "\n")
	if err := os.WriteFile(filepath.Join(listDir, "base.list"), []byte(list), 0o644); err != nil {
		t.Fatal(err)
	}
	set, found := ownedFileSet(root)
	if !found {
		t.Fatal("database with .list files must report foundAny")
	}
	if !set["bin/old-form"] || !set["bin/new-form"] {
		t.Fatalf("both com.termux and dev.ocodex list forms must map under root: %v", set)
	}
	if set["not-in-usr"] || set["not-ours"] {
		t.Fatalf("non-$PREFIX entries must be ignored: %v", set)
	}
}
