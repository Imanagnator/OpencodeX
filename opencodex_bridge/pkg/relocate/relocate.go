package relocate

import (
	"archive/tar"
	"bufio"
	"bytes"
	"compress/gzip"
	"crypto/md5"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
)

const Capability = "opencodex-relocate-debs/1"

// protectedToolRelPaths (relative to the walked prefix root) are OpencodeX's
// own relocation tooling. patch-prefix used to walk the ENTIRE $PREFIX —
// including these scripts, whose contents carry the literal source package
// string ("com.termux") in their --from flags. One apt run rewrote them into
// `--from="dev.ocodex"` no-ops and every later fresh install failed (P0-1).
// These paths are never byte-patched, whatever root is walked.
var protectedToolRelPaths = []string{
	"libexec/ocodex",
	"bin/patch-prefix",
	"bin/dpkg",
	"bin/dpkg.real",
	"etc/apt/apt.conf.d/99-ocodex-relocate",
}

// isProtectedToolPath reports whether path (already cleaned, absolute) is one
// of the relocation tooling files, relative to root.
func isProtectedToolPath(root, path string) bool {
	rel, err := filepath.Rel(filepath.Clean(root), filepath.Clean(path))
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(os.PathSeparator)) {
		return false
	}
	rel = filepath.ToSlash(rel)
	for _, p := range protectedToolRelPaths {
		if rel == p {
			return true
		}
	}
	return false
}

var defaultSkipExts = map[string]bool{
	".apk": true, ".jar": true, ".zip": true, ".aar": true,
	".whl": true, ".dex": true, ".jmod": true, ".png": true,
	".jpg": true, ".jpeg": true, ".webp": true, ".ogg": true,
}

// ReplaceBytesInPlace swaps every occurrence of oldPkg with newPkg (equal length) in data.
// Returns true if at least one replacement occurred.
func ReplaceBytesInPlace(data, oldPkg, newPkg []byte) bool {
	if len(oldPkg) == 0 || len(oldPkg) != len(newPkg) || len(data) < len(oldPkg) {
		return false
	}
	changed := false
	idx := 0
	for {
		pos := bytes.Index(data[idx:], oldPkg)
		if pos < 0 {
			break
		}
		copy(data[idx+pos:], newPkg)
		idx += pos + len(newPkg)
		changed = true
	}
	return changed
}

// MainDebs implements `libbridge.so relocate-debs --from=com.termux --to=dev.ocodex [--apt] [paths...]`.
func MainDebs(args []string, stdin io.Reader, stdout, stderr io.Writer) int {
	fs := flag.NewFlagSet("relocate-debs", flag.ContinueOnError)
	fs.SetOutput(stderr)
	from := fs.String("from", "com.termux", "source 10-char package name")
	to := fs.String("to", "dev.ocodex", "target 10-char package name (same length)")
	aptMode := fs.Bool("apt", false, "APT Pre-Install-Pkgs hook mode (only rewrite archives in cache/apt/archives)")
	jobs := fs.Int("jobs", runtime.NumCPU(), "parallel worker count")
	check := fs.Bool("check", false, "print capability marker and exit")

	if err := fs.Parse(args); err != nil {
		return 2
	}
	if *check {
		_, _ = fmt.Fprintln(stdout, Capability)
		return 0
	}
	if len(*from) == 0 || len(*from) != len(*to) {
		_, _ = fmt.Fprintf(stderr, "relocate-debs: --from (%d) and --to (%d) must be equal non-zero length\n", len(*from), len(*to))
		return 2
	}

	paths := append([]string(nil), fs.Args()...)
	if len(paths) == 0 {
		sc := bufio.NewScanner(stdin)
		sc.Buffer(make([]byte, 64*1024), 1024*1024)
		for sc.Scan() {
			line := strings.TrimSpace(sc.Text())
			if line != "" {
				paths = append(paths, line)
			}
		}
	}

	var debs []string
	for _, p := range paths {
		if !strings.HasSuffix(p, ".deb") {
			continue
		}
		if st, err := os.Stat(p); err != nil || !st.Mode().IsRegular() {
			continue
		}
		if *aptMode && !strings.Contains(p, "/cache/apt/archives/") {
			continue
		}
		debs = append(debs, p)
	}
	if len(debs) == 0 {
		return 0
	}
	if *jobs < 1 {
		*jobs = 1
	}

	oldB := []byte(*from)
	newB := []byte(*to)
	work := make(chan string)
	var mu sync.Mutex
	failed := false
	var wg sync.WaitGroup
	for i := 0; i < *jobs; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for p := range work {
				changed, err := RelocateDebFile(p, oldB, newB)
				mu.Lock()
				if err != nil {
					_, _ = fmt.Fprintf(stderr, "OpencodeX relocate-debs: failed on %s: %v\n", filepath.Base(p), err)
					failed = true
				} else if changed {
					_, _ = fmt.Fprintf(stdout, "OpencodeX relocate-debs: adapted %s -> %s\n", filepath.Base(p), *to)
				}
				mu.Unlock()
			}
		}()
	}
	for _, p := range debs {
		work <- p
	}
	close(work)
	wg.Wait()
	if failed {
		return 1
	}
	return 0
}

// MainPatchPrefix implements `libbridge.so patch-prefix --from=com.termux --to=dev.ocodex [--skip-home=<dir>] <dir>`.
func MainPatchPrefix(args []string, stdout, stderr io.Writer) int {
	fs := flag.NewFlagSet("patch-prefix", flag.ContinueOnError)
	fs.SetOutput(stderr)
	from := fs.String("from", "com.termux", "source 10-char package name")
	to := fs.String("to", "dev.ocodex", "target 10-char package name")
	skipHome := fs.String("skip-home", os.Getenv("HOME"), "directory prefix to never modify")
	if err := fs.Parse(args); err != nil {
		return 2
	}
	if len(*from) == 0 || len(*from) != len(*to) {
		_, _ = fmt.Fprintf(stderr, "patch-prefix: --from and --to must be equal length\n")
		return 2
	}
	targets := fs.Args()
	if len(targets) == 0 {
		if prefix := os.Getenv("PREFIX"); prefix != "" {
			targets = []string{prefix}
		} else {
			_, _ = fmt.Fprintln(stderr, "patch-prefix: missing target directory")
			return 2
		}
	}
	oldB := []byte(*from)
	newB := []byte(*to)
	totalPatched := 0
	for _, root := range targets {
		// v4.5.4 (P2-5): log EVERY patched file so silent mass-rewrites of
		// $PREFIX contents become auditable.
		n, err := PatchDirectoryLogged(root, oldB, newB, *skipHome, func(path string) {
			_, _ = fmt.Fprintf(stdout, "OpencodeX patch-prefix: patched %s\n", path)
		})
		if err != nil {
			_, _ = fmt.Fprintf(stderr, "patch-prefix: %s: %v\n", root, err)
			return 1
		}
		totalPatched += n
	}
	if totalPatched > 0 {
		_, _ = fmt.Fprintf(stdout, "OpencodeX patch-prefix: patched %d items for %s\n", totalPatched, *to)
	}
	return 0
}

// ownedFileSet reads the dpkg database under <root>/var/lib/dpkg/info/*.list
// and returns the set of package-owned paths relative to root (v4.5.4 P2-5).
// List lines carry absolute pre-relocation paths (`/data/data/com.termux/files/usr/bin/ls`)
// or post-relocation ones (`/data/data/dev.ocodex/files/usr/bin/ls`); the
// mapping keeps everything after the first `/files/usr/` marker so both forms
// resolve to the same root-relative path. foundAny is false when the info
// directory has no *.list files at all (fresh bootstrap edge) — callers fall
// back to the full walk in that case so the post-update self-heal keeps working.
func ownedFileSet(root string) (set map[string]bool, foundAny bool) {
	set = make(map[string]bool)
	infoDir := filepath.Join(root, "var", "lib", "dpkg", "info")
	entries, err := os.ReadDir(infoDir)
	if err != nil {
		return set, false
	}
	const marker = "/files/usr/"
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".list") {
			continue
		}
		foundAny = true
		data, err := os.ReadFile(filepath.Join(infoDir, e.Name()))
		if err != nil {
			continue
		}
		for _, line := range strings.Split(string(data), "\n") {
			line = strings.TrimRight(strings.TrimSpace(line), "/")
			if line == "" {
				continue
			}
			idx := strings.Index(line, marker)
			if idx < 0 {
				continue // $HOME file, /system path, etc. — nothing to map
			}
			rel := filepath.ToSlash(filepath.Clean(line[idx+len(marker):]))
			if rel == "." || rel == ".." || strings.HasPrefix(rel, "../") {
				continue
			}
			set[rel] = true
		}
	}
	return set, foundAny && len(set) > 0
}

// PatchDirectory walks root and replaces oldPkg->newPkg in file contents and symlink targets,
// skipping skipPrefix (e.g. $HOME) and zip-based extensions.
func PatchDirectory(root string, oldPkg, newPkg []byte, skipPrefix string) (int, error) {
	return PatchDirectoryLogged(root, oldPkg, newPkg, skipPrefix, nil)
}

// PatchDirectoryLogged is PatchDirectory with an optional per-path logger and
// the v4.5.4 (P2-5) dpkg-ownership filter: when the prefix has a dpkg info
// database, ONLY package-owned files are rewritten — a user file under $PREFIX
// that happens to contain the source package string is no longer silently
// modified. When the database has no *.list files at all (fresh bootstrap),
// the walk falls back to the historical full-prefix behavior so the post-app-
// update self-heal still relocates the base system.
func PatchDirectoryLogged(root string, oldPkg, newPkg []byte, skipPrefix string, onPatch func(path string)) (int, error) {
	if len(oldPkg) == 0 || len(oldPkg) != len(newPkg) {
		return 0, errors.New("oldPkg and newPkg must have equal non-zero length")
	}
	cleanSkip := ""
	if strings.TrimSpace(skipPrefix) != "" {
		cleanSkip = filepath.Clean(skipPrefix)
	}
	oldStr := string(oldPkg)
	newStr := string(newPkg)

	owned, haveOwned := ownedFileSet(root)

	var patched int
	err := filepath.WalkDir(root, func(path string, d os.DirEntry, walkErr error) error {
		if walkErr != nil {
			return nil
		}
		clean := filepath.Clean(path)
		if cleanSkip != "" && (clean == cleanSkip || strings.HasPrefix(clean, cleanSkip+string(os.PathSeparator))) {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		// Never patch our own relocation tooling (P0-1).
		if isProtectedToolPath(root, path) {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		// v4.5.4 (P2-5): package-ownership filter. Only dpkg-owned paths are
		// candidates for rewriting when the database is available.
		if haveOwned {
			rel, relErr := filepath.Rel(filepath.Clean(root), clean)
			if relErr != nil {
				return nil
			}
			if !owned[filepath.ToSlash(rel)] {
				return nil
			}
		}
		info, err := os.Lstat(path)
		if err != nil {
			return nil
		}
		mode := info.Mode()
		if mode&os.ModeSymlink != 0 {
			target, err := os.Readlink(path)
			if err == nil && strings.Contains(target, oldStr) {
				nextTarget := strings.ReplaceAll(target, oldStr, newStr)
				_ = os.Remove(path)
				if err := os.Symlink(nextTarget, path); err == nil {
					patched++
					if onPatch != nil {
						onPatch(path + " (symlink -> " + nextTarget + ")")
					}
				}
			}
			return nil
		}
		if !mode.IsRegular() {
			return nil
		}
		ext := strings.ToLower(filepath.Ext(path))
		if defaultSkipExts[ext] {
			return nil
		}
		// Skip huge files (> 260 MB) defensively
		if info.Size() <= 0 || info.Size() > 260*1024*1024 {
			return nil
		}
		data, err := os.ReadFile(path)
		if err != nil {
			return nil
		}
		if !ReplaceBytesInPlace(data, oldPkg, newPkg) {
			return nil
		}
		// Write atomically in same dir so running executables aren't corrupted (ETXTBSY safe!)
		tmpPath := path + ".ocxpatch"
		if err := os.WriteFile(tmpPath, data, mode.Perm()); err != nil {
			return nil
		}
		if err := os.Rename(tmpPath, path); err != nil {
			_ = os.Remove(tmpPath)
			return nil
		}
		patched++
		if onPatch != nil {
			onPatch(path)
		}
		return nil
	})
	return patched, err
}

// arMember represents one member of a Debian .deb `ar` archive.
type arMember struct {
	Name string
	Data []byte
}

// RelocateDebFile parses a .deb ar archive, rewrites com.termux->dev.ocodex inside
// data.tar.* and control.tar.* (recomputing md5sums), and atomically replaces the .deb.
func RelocateDebFile(debPath string, oldPkg, newPkg []byte) (bool, error) {
	raw, err := os.ReadFile(debPath)
	if err != nil {
		return false, err
	}
	members, err := parseAr(raw)
	if err != nil {
		return false, err
	}

	anyChanged := false
	newMd5s := make(map[string]string)

	// Pass 1: rewrite data.tar.* first so we collect updated md5sums for control.tar.*
	for i := range members {
		name := members[i].Name
		if !strings.HasPrefix(name, "data.tar") {
			continue
		}
		rewritten, changed, md5Map, err := rewriteTarMember(name, members[i].Data, oldPkg, newPkg, nil)
		if err != nil {
			return false, fmt.Errorf("data member %s: %w", name, err)
		}
		if changed {
			members[i].Data = rewritten
			anyChanged = true
			newMd5s = md5Map
		}
	}

	// Pass 2: rewrite control.tar.* (maintainer scripts + md5sums)
	for i := range members {
		name := members[i].Name
		if !strings.HasPrefix(name, "control.tar") {
			continue
		}
		rewritten, changed, _, err := rewriteTarMember(name, members[i].Data, oldPkg, newPkg, newMd5s)
		if err != nil {
			return false, fmt.Errorf("control member %s: %w", name, err)
		}
		if changed {
			members[i].Data = rewritten
			anyChanged = true
		}
	}

	if !anyChanged {
		return false, nil
	}

	rebuilt := buildAr(members)
	tmpPath := debPath + ".reloc.tmp"
	if err := os.WriteFile(tmpPath, rebuilt, 0o644); err != nil {
		return false, err
	}
	if err := os.Rename(tmpPath, debPath); err != nil {
		_ = os.Remove(tmpPath)
		return false, err
	}
	return true, nil
}

func parseAr(data []byte) ([]arMember, error) {
	const magic = "!<arch>\n"
	if len(data) < len(magic) || string(data[:len(magic)]) != magic {
		return nil, errors.New("invalid ar archive magic")
	}
	off := len(magic)
	var members []arMember
	for off < len(data) {
		if off+60 > len(data) {
			return nil, errors.New("truncated ar header")
		}
		hdr := data[off : off+60]
		off += 60
		if hdr[58] != '`' || hdr[59] != '\n' {
			return nil, errors.New("invalid ar header trailer")
		}
		name := strings.TrimRight(strings.TrimSpace(string(hdr[0:16])), "/")
		sizeStr := strings.TrimSpace(string(hdr[48:58]))
		size, err := strconv.Atoi(sizeStr)
		if err != nil || size < 0 || off+size > len(data) {
			return nil, fmt.Errorf("invalid ar member size %q", sizeStr)
		}
		payload := make([]byte, size)
		copy(payload, data[off:off+size])
		members = append(members, arMember{Name: name, Data: payload})
		off += size
		if off%2 == 1 && off < len(data) {
			off++ // ar aligns members on even offsets
		}
	}
	return members, nil
}

func buildAr(members []arMember) []byte {
	var buf bytes.Buffer
	buf.WriteString("!<arch>\n")
	for _, m := range members {
		hdr := fmt.Sprintf("%-16s%-12d%-6d%-6d%-8s%-10d`\n",
			m.Name, 0, 0, 0, "100644", len(m.Data))
		buf.WriteString(hdr)
		buf.Write(m.Data)
		if len(m.Data)%2 == 1 {
			buf.WriteByte('\n')
		}
	}
	return buf.Bytes()
}

func rewriteTarMember(
	memberName string,
	compressed []byte,
	oldPkg, newPkg []byte,
	updatedMd5s map[string]string,
) ([]byte, bool, map[string]string, error) {
	rawTar, err := decompressByExt(memberName, compressed)
	if err != nil {
		return nil, false, nil, err
	}

	tr := tar.NewReader(bytes.NewReader(rawTar))
	var outTar bytes.Buffer
	tw := tar.NewWriter(&outTar)

	oldStr := string(oldPkg)
	newStr := string(newPkg)
	changed := false
	md5Map := make(map[string]string)

	for {
		hdr, err := tr.Next()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			return nil, false, nil, err
		}

		newHdr := *hdr
		if strings.Contains(newHdr.Name, oldStr) {
			newHdr.Name = strings.ReplaceAll(newHdr.Name, oldStr, newStr)
			changed = true
		}
		if strings.Contains(newHdr.Linkname, oldStr) {
			newHdr.Linkname = strings.ReplaceAll(newHdr.Linkname, oldStr, newStr)
			changed = true
		}

		var body []byte
		if hdr.Typeflag == tar.TypeReg || hdr.Typeflag == tar.TypeRegA {
			body, err = io.ReadAll(tr)
			if err != nil {
				return nil, false, nil, err
			}
			ext := strings.ToLower(filepath.Ext(newHdr.Name))
			if updatedMd5s != nil && (newHdr.Name == "./md5sums" || newHdr.Name == "md5sums") {
				rebuiltMd5 := rewriteMd5Sums(body, oldStr, newStr, updatedMd5s)
				if !bytes.Equal(rebuiltMd5, body) {
					body = rebuiltMd5
					newHdr.Size = int64(len(body))
					changed = true
				}
			} else if !defaultSkipExts[ext] {
				if ReplaceBytesInPlace(body, oldPkg, newPkg) {
					changed = true
				}
			}
			if updatedMd5s == nil {
				sum := md5.Sum(body)
				cleanRel := strings.TrimPrefix(newHdr.Name, "./")
				md5Map[cleanRel] = hex.EncodeToString(sum[:])
			}
		}

		if err := tw.WriteHeader(&newHdr); err != nil {
			return nil, false, nil, err
		}
		if len(body) > 0 {
			if _, err := tw.Write(body); err != nil {
				return nil, false, nil, err
			}
		}
	}
	if err := tw.Close(); err != nil {
		return nil, false, nil, err
	}
	if !changed {
		return compressed, false, md5Map, nil
	}

	recompressed, err := compressByExt(memberName, outTar.Bytes())
	if err != nil {
		return nil, false, nil, err
	}
	return recompressed, true, md5Map, nil
}

func rewriteMd5Sums(body []byte, oldStr, newStr string, updatedMd5s map[string]string) []byte {
	var out bytes.Buffer
	sc := bufio.NewScanner(bytes.NewReader(body))
	for sc.Scan() {
		line := sc.Text()
		parts := strings.SplitN(line, "  ", 2)
		if len(parts) == 2 {
			sum := parts[0]
			rel := strings.ReplaceAll(parts[1], oldStr, newStr)
			if nextSum, ok := updatedMd5s[rel]; ok {
				sum = nextSum
			}
			out.WriteString(sum + "  " + rel + "\n")
		} else {
			out.WriteString(strings.ReplaceAll(line, oldStr, newStr) + "\n")
		}
	}
	return out.Bytes()
}

func decompressByExt(name string, data []byte) ([]byte, error) {
	switch {
	case strings.HasSuffix(name, ".tar"):
		return data, nil
	case strings.HasSuffix(name, ".tar.gz"):
		gr, err := gzip.NewReader(bytes.NewReader(data))
		if err != nil {
			return nil, err
		}
		defer gr.Close()
		return io.ReadAll(gr)
	case strings.HasSuffix(name, ".tar.xz"):
		return runPipeTool("xz", []string{"-dc"}, data)
	case strings.HasSuffix(name, ".tar.zst"):
		return runPipeTool("zstd", []string{"-dc", "-q"}, data)
	case strings.HasSuffix(name, ".tar.bz2"):
		return runPipeTool("bzip2", []string{"-dc"}, data)
	default:
		return nil, fmt.Errorf("unsupported tar compression: %s", name)
	}
}

func compressByExt(name string, data []byte) ([]byte, error) {
	switch {
	case strings.HasSuffix(name, ".tar"):
		return data, nil
	case strings.HasSuffix(name, ".tar.gz"):
		var buf bytes.Buffer
		gw, err := gzip.NewWriterLevel(&buf, gzip.BestSpeed)
		if err != nil {
			return nil, err
		}
		if _, err := gw.Write(data); err != nil {
			_ = gw.Close()
			return nil, err
		}
		if err := gw.Close(); err != nil {
			return nil, err
		}
		return buf.Bytes(), nil
	case strings.HasSuffix(name, ".tar.xz"):
		return runPipeTool("xz", []string{"-1", "-c"}, data)
	case strings.HasSuffix(name, ".tar.zst"):
		return runPipeTool("zstd", []string{"-1", "-c", "-q"}, data)
	case strings.HasSuffix(name, ".tar.bz2"):
		return runPipeTool("bzip2", []string{"-1", "-c"}, data)
	default:
		return nil, fmt.Errorf("unsupported tar compression: %s", name)
	}
}

func runPipeTool(bin string, args []string, input []byte) ([]byte, error) {
	resolved, err := exec.LookPath(bin)
	if err != nil {
		if prefix := os.Getenv("PREFIX"); prefix != "" {
			cand := filepath.Join(prefix, "bin", bin)
			if _, statErr := os.Stat(cand); statErr == nil {
				resolved = cand
				err = nil
			}
		}
	}
	if err != nil {
		return nil, fmt.Errorf("required compression tool %q not found in PATH or $PREFIX/bin", bin)
	}
	cmd := exec.Command(resolved, args...)
	cmd.Stdin = bytes.NewReader(input)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return nil, fmt.Errorf("%s %v failed: %v (%s)", bin, args, err, strings.TrimSpace(stderr.String()))
	}
	return stdout.Bytes(), nil
}
