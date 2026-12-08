package relocate

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestReplaceBytesInPlace(t *testing.T) {
	buf := []byte("prefix=/data/data/com.termux/files/usr and /data/data/com.termux/files/home")
	changed := ReplaceBytesInPlace(buf, []byte("com.termux"), []byte("dev.ocodex"))
	if !changed {
		t.Fatal("expected replacement to report changed=true")
	}
	got := string(buf)
	want := "prefix=/data/data/dev.ocodex/files/usr and /data/data/dev.ocodex/files/home"
	if got != want {
		t.Fatalf("got %q, want %q", got, want)
	}
}

func TestPatchDirectorySkipsHomeAndPatchesSymlinks(t *testing.T) {
	root := t.TempDir()
	usrDir := filepath.Join(root, "usr")
	homeDir := filepath.Join(root, "home")
	_ = os.MkdirAll(filepath.Join(usrDir, "bin"), 0o755)
	_ = os.MkdirAll(homeDir, 0o755)

	script := filepath.Join(usrDir, "bin", "hello")
	_ = os.WriteFile(script, []byte("#!/data/data/com.termux/files/usr/bin/sh\necho hi\n"), 0o755)

	userFile := filepath.Join(homeDir, "notes.txt")
	_ = os.WriteFile(userFile, []byte("do not touch com.termux here\n"), 0o644)

	linkPath := filepath.Join(usrDir, "bin", "sh-link")
	_ = os.Symlink("/data/data/com.termux/files/usr/bin/bash", linkPath)

	patched, err := PatchDirectory(root, []byte("com.termux"), []byte("dev.ocodex"), homeDir)
	if err != nil {
		t.Fatalf("PatchDirectory error: %v", err)
	}
	if patched != 2 {
		t.Fatalf("expected 2 patched items, got %d", patched)
	}

	gotScript, _ := os.ReadFile(script)
	if !strings.Contains(string(gotScript), "/data/data/dev.ocodex/files/usr/bin/sh") {
		t.Fatalf("script not patched: %s", string(gotScript))
	}
	gotLink, _ := os.Readlink(linkPath)
	if gotLink != "/data/data/dev.ocodex/files/usr/bin/bash" {
		t.Fatalf("symlink not patched: %s", gotLink)
	}
	gotHome, _ := os.ReadFile(userFile)
	if !strings.Contains(string(gotHome), "com.termux") {
		t.Fatalf("home file should not be modified: %s", string(gotHome))
	}
}

func TestRelocateDebFileRewritesControlDataAndMd5(t *testing.T) {
	dir := t.TempDir()
	debPath := filepath.Join(dir, "sample.deb")

	dataTarGz := buildTestTarGz(t, map[string][]byte{
		"./data/data/com.termux/files/usr/bin/demo": []byte("#!/data/data/com.termux/files/usr/bin/sh\n"),
	})
	ctrlTarGz := buildTestTarGz(t, map[string][]byte{
		"./postinst": []byte("#!/data/data/com.termux/files/usr/bin/sh\nexit 0\n"),
		"./md5sums":  []byte("00000000000000000000000000000000  data/data/com.termux/files/usr/bin/demo\n"),
	})

	arBytes := buildAr([]arMember{
		{Name: "debian-binary", Data: []byte("2.0\n")},
		{Name: "control.tar.gz", Data: ctrlTarGz},
		{Name: "data.tar.gz", Data: dataTarGz},
	})
	if err := os.WriteFile(debPath, arBytes, 0o644); err != nil {
		t.Fatal(err)
	}

	changed, err := RelocateDebFile(debPath, []byte("com.termux"), []byte("dev.ocodex"))
	if err != nil {
		t.Fatalf("RelocateDebFile failed: %v", err)
	}
	if !changed {
		t.Fatal("expected changed=true")
	}

	updatedRaw, _ := os.ReadFile(debPath)
	members, err := parseAr(updatedRaw)
	if err != nil {
		t.Fatalf("re-parse ar failed: %v", err)
	}
	var sawPatchedData, sawPatchedCtrl bool
	for _, m := range members {
		if m.Name == "data.tar.gz" {
			tarBytes, err := decompressByExt(m.Name, m.Data)
			if err != nil {
				t.Fatal(err)
			}
			if bytes.Contains(tarBytes, []byte("dev.ocodex")) && !bytes.Contains(tarBytes, []byte("com.termux")) {
				sawPatchedData = true
			}
		}
		if m.Name == "control.tar.gz" {
			tarBytes, err := decompressByExt(m.Name, m.Data)
			if err != nil {
				t.Fatal(err)
			}
			if bytes.Contains(tarBytes, []byte("dev.ocodex")) && !bytes.Contains(tarBytes, []byte("com.termux")) {
				sawPatchedCtrl = true
			}
		}
	}
	if !sawPatchedData || !sawPatchedCtrl {
		t.Fatalf("expected both data and control tarballs patched (data=%v ctrl=%v)", sawPatchedData, sawPatchedCtrl)
	}
}

func buildTestTarGz(t *testing.T, files map[string][]byte) []byte {
	t.Helper()
	var tarBuf bytes.Buffer
	tw := tar.NewWriter(&tarBuf)
	for name, body := range files {
		hdr := &tar.Header{
			Name: name,
			Mode: 0o755,
			Size: int64(len(body)),
		}
		if err := tw.WriteHeader(hdr); err != nil {
			t.Fatal(err)
		}
		if _, err := tw.Write(body); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	var gzBuf bytes.Buffer
	gw := gzip.NewWriter(&gzBuf)
	if _, err := gw.Write(tarBuf.Bytes()); err != nil {
		t.Fatal(err)
	}
	if err := gw.Close(); err != nil {
		t.Fatal(err)
	}
	return gzBuf.Bytes()
}
