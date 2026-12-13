package main

import (
	"archive/tar"
	"compress/bzip2"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// runExtractTbz2 extracts a .tar.bz2 archive safely into a destination
// directory using only Go stdlib (compress/bzip2 + archive/tar), with strict
// zip-slip path traversal protection. Used by OfflineNeuralTtsManager to
// unpack the official Sherpa-ONNX ARM64 engine and Piper VITS neural voice
// packs without depending on external Termux tar/bzip2 binaries.
func runExtractTbz2(args []string) int {
	fs := flag.NewFlagSet("extract-tbz2", flag.ContinueOnError)
	srcPath := fs.String("src", "", "path to source .tar.bz2 archive")
	dstDir := fs.String("dst", "", "destination directory")
	if err := fs.Parse(args); err != nil {
		return 2
	}
	src := strings.TrimSpace(*srcPath)
	dst := strings.TrimSpace(*dstDir)
	if src == "" || dst == "" {
		fmt.Fprintln(os.Stderr, "extract-tbz2: --src and --dst are required")
		return 2
	}
	if err := extractTarBz2Safe(src, dst); err != nil {
		fmt.Fprintf(os.Stderr, "extract-tbz2: %v\n", err)
		return 1
	}
	return 0
}

func extractTarBz2Safe(srcPath, dstDir string) error {
	cleanDst, err := filepath.Abs(dstDir)
	if err != nil {
		return fmt.Errorf("resolve destination: %w", err)
	}
	if err := os.MkdirAll(cleanDst, 0o755); err != nil {
		return fmt.Errorf("mkdir %s: %w", cleanDst, err)
	}

	f, err := os.Open(srcPath)
	if err != nil {
		return fmt.Errorf("open archive: %w", err)
	}
	defer f.Close()

	tr := tar.NewReader(bzip2.NewReader(f))
	dstPrefix := cleanDst + string(os.PathSeparator)

	const maxSingleFileBytes int64 = 256 * 1024 * 1024 // 256 MB safety bound

	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return fmt.Errorf("read tar header: %w", err)
		}

		cleanName := filepath.Clean(hdr.Name)
		if cleanName == "." || cleanName == "" || strings.HasPrefix(cleanName, "..") || filepath.IsAbs(cleanName) {
			continue
		}
		targetPath := filepath.Join(cleanDst, cleanName)
		if targetPath != cleanDst && !strings.HasPrefix(targetPath, dstPrefix) {
			return fmt.Errorf("archive entry escapes destination: %q", hdr.Name)
		}

		switch hdr.Typeflag {
		case tar.TypeDir:
			if err := os.MkdirAll(targetPath, 0o755); err != nil {
				return fmt.Errorf("mkdir %s: %w", targetPath, err)
			}
		case tar.TypeReg, tar.TypeRegA:
			if err := os.MkdirAll(filepath.Dir(targetPath), 0o755); err != nil {
				return fmt.Errorf("mkdir parent %s: %w", targetPath, err)
			}
			mode := os.FileMode(hdr.Mode) & 0o777
			if mode == 0 {
				mode = 0o644
			}
			out, err := os.OpenFile(targetPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, mode)
			if err != nil {
				return fmt.Errorf("create %s: %w", targetPath, err)
			}
			limited := io.LimitReader(tr, maxSingleFileBytes+1)
			written, copyErr := io.Copy(out, limited)
			closeErr := out.Close()
			if copyErr != nil {
				return fmt.Errorf("extract %s: %w", targetPath, copyErr)
			}
			if closeErr != nil {
				return fmt.Errorf("close %s: %w", targetPath, closeErr)
			}
			if written > maxSingleFileBytes {
				_ = os.Remove(targetPath)
				return fmt.Errorf("archive entry %q exceeds size limit", hdr.Name)
			}
			_ = os.Chmod(targetPath, mode)
		case tar.TypeSymlink:
			// Validate symlink target stays inside destination directory.
			linkTarget := hdr.Linkname
			if filepath.IsAbs(linkTarget) {
				return fmt.Errorf("absolute symlink disallowed: %q -> %q", hdr.Name, linkTarget)
			}
			resolved := filepath.Clean(filepath.Join(filepath.Dir(targetPath), linkTarget))
			if resolved != cleanDst && !strings.HasPrefix(resolved, dstPrefix) {
				return fmt.Errorf("symlink escapes destination: %q -> %q", hdr.Name, linkTarget)
			}
			if err := os.MkdirAll(filepath.Dir(targetPath), 0o755); err != nil {
				return fmt.Errorf("mkdir parent %s: %w", targetPath, err)
			}
			_ = os.Remove(targetPath)
			if err := os.Symlink(linkTarget, targetPath); err != nil {
				return fmt.Errorf("symlink %s: %w", targetPath, err)
			}
		}
	}
	return nil
}
