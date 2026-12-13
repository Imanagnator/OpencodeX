package workspace

import (
        "archive/zip"
        "bytes"
        "encoding/base64"
        "encoding/json"
        "errors"
        "fmt"
        "io"
        "net/http"
        "os"
        "path/filepath"
        "sort"
        "strings"
        "time"
        "unicode/utf8"
)

// maxEditorFileBytes caps what the file editor may read/write through the bridge.
const maxEditorFileBytes = 4 << 20 // 4 MiB

// maxUploadFileBytes caps the attachment ingest endpoint.
const maxUploadFileBytes = 20 << 20 // 20 MiB

// maxDownloadFileBytes caps single-file workspace downloads (/api/bridge/fs/raw).
const maxDownloadFileBytes = 100 << 20 // 100 MiB

// Limits for streaming folder/workspace ZIP exports (/api/bridge/fs/zip).
const (
        maxZipFiles      = 2500
        maxZipTotalBytes = 150 << 20 // 150 MiB uncompressed
)

// skippedDirNames are never walked during search.
var skippedDirNames = map[string]bool{
        ".git":         true,
        "node_modules": true,
        "__pycache__":  true,
        ".gradle":      true,
        "build":        true,
        "dist":         true,
        ".cache":       true,
        ".venv":        true,
        "venv":         true,
        ".mypy_cache":  true,
}

// SkippedDir reports whether a directory name is excluded from workspace
// walks (shared by the search endpoint and the agent-harness glob/grep tools).
func SkippedDir(name string) bool {
        return skippedDirNames[name]
}

// ReadRequest / WriteRequest payloads.
type WriteRequest struct {
        Path    string `json:"path"`
        Content string `json:"content"`
}

type MkdirRequest struct {
        Path string `json:"path"`
}

type DeleteRequest struct {
        Path string `json:"path"`
}

type RenameRequest struct {
        From string `json:"from"`
        To   string `json:"to"`
}

type UploadRequest struct {
        Path   string `json:"path"`
        Base64 string `json:"base64"`
}

type SearchRequest struct {
        Query      string `json:"query"`
        Dir        string `json:"dir,omitempty"`
        MaxResults int    `json:"maxResults,omitempty"`
        // v4.6.0: hidden directories (dot-prefixed, except always-junk
        // skippedDirNames like .git) are now searched BY DEFAULT — .github,
        // .vscode and .devcontainer were invisible before, which hid real
        // project files from every caller. Callers that want the old
        // hidden-free behavior send `"includeHidden": false` explicitly.
        IncludeHidden *bool `json:"includeHidden,omitempty"`
}

// maxHitsPerFile bounds content matches returned per file so one hot file
// cannot eat the whole result budget (report 3.6: exactly ONE hit per file
// used to be returned, hiding repeated occurrences).
const maxHitsPerFile = 3

type SearchHit struct {
        Path    string `json:"path"`
        IsDir   bool   `json:"isDir"`
        Match   string `json:"match"`
        Snippet string `json:"snippet,omitempty"`
}

type ReadResult struct {
        Path      string `json:"path"`
        Content   string `json:"content"`
        Encoding  string `json:"encoding"` // "utf8" or "base64"
        SizeBytes int64  `json:"sizeBytes"`
        Truncated bool   `json:"truncated"`
        Editable  bool   `json:"editable"`
}

// JailResolve is the exported form of jailResolve: it maps a user-supplied
// path onto the app-private jail (HomeDir) and refuses symlink escapes.
// The agent-harness native tools use the identical jail as the Files panel.
func (s *Service) JailResolve(requested string) (string, error) {
        return s.jailResolve(requested)
}

// ShellEnv is the exported form of shellEnv: the relocated-Termux environment
// used for every shell execution inside the jail.
func (s *Service) ShellEnv(dir string) []string {
        return s.shellEnv(dir)
}

// ShellPath returns the shell binary used for exec inside the jail
// ($PREFIX/bin/bash, then sh, then the system shells).
func (s *Service) ShellPath() string {
        shell := filepath.Join(s.PrefixDir, "bin", "bash")
        if _, err := os.Stat(shell); err == nil {
                return shell
        }
        shell = filepath.Join(s.PrefixDir, "bin", "sh")
        if _, err := os.Stat(shell); err == nil {
                return shell
        }
        // Android always ships /system/bin/sh; dev hosts (go test) have /bin/sh.
        for _, candidate := range []string{"/system/bin/sh", "/bin/sh"} {
                if fi, err := os.Stat(candidate); err == nil && !fi.IsDir() {
                        return candidate
                }
        }
        return "/system/bin/sh"
}

// jailResolve maps a user-supplied path onto the app-private jail (HomeDir).
// Empty paths resolve to the active workspace. Symlink escapes are refused.
func (s *Service) jailResolve(requested string) (string, error) {
        root := s.HomeDir
        if root == "" {
                return "", errors.New("home jail not configured")
        }
        requested = strings.TrimSpace(requested)
        target := ""
        if requested == "" {
                target = s.WorkspaceDir
                if target == "" {
                        target = root
                }
        } else if filepath.IsAbs(requested) {
                target = requested
        } else {
                target = filepath.Join(s.WorkspaceDir, requested)
        }
        clean := filepath.Clean(target)

        // Defeat symlink escape attempts: evaluate the real path when possible.
        if resolved, err := filepath.EvalSymlinks(clean); err == nil {
                clean = filepath.Clean(resolved)
        } else {
                // Target may not exist yet (write/mkdir); evaluate the deepest existing parent.
                parent := filepath.Dir(clean)
                if resolvedParent, err := filepath.EvalSymlinks(parent); err == nil {
                        clean = filepath.Clean(filepath.Join(resolvedParent, filepath.Base(clean)))
                }
        }

        rootClean := filepath.Clean(root)
        if resolvedRoot, err := filepath.EvalSymlinks(rootClean); err == nil {
                rootClean = filepath.Clean(resolvedRoot)
        }
        if clean != rootClean && !strings.HasPrefix(clean, rootClean+string(filepath.Separator)) {
                return "", fmt.Errorf("path %s is outside the private app directory", requested)
        }
        return clean, nil
}

func (s *Service) HandleReadFile(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        path, err := s.jailResolve(r.URL.Query().Get("path"))
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        fi, err := os.Stat(path)
        if err != nil {
                writeJSON(w, http.StatusNotFound, map[string]string{"error": "file not found"})
                return
        }
        if fi.IsDir() {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "path is a directory"})
                return
        }
        if fi.Size() > maxEditorFileBytes {
                writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{
                        "error": fmt.Sprintf("file is %.1f MB; editor supports up to %.0f MB",
                                float64(fi.Size())/(1024*1024), float64(maxEditorFileBytes)/(1024*1024)),
                })
                return
        }
        raw, err := os.ReadFile(path)
        if err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        editable := utf8.Valid(raw) && !bytes.ContainsRune(raw, 0)
        res := ReadResult{
                Path:      path,
                SizeBytes: fi.Size(),
                Editable:  editable,
        }
        content := string(raw)
        truncated := false
        if len(content) > maxEditorFileBytes {
                content = content[:maxEditorFileBytes]
                truncated = true
        }
        if editable {
                res.Encoding = "utf8"
                res.Content = content
        } else {
                res.Encoding = "base64"
                res.Content = base64.StdEncoding.EncodeToString(raw)
        }
        res.Truncated = truncated
        writeJSON(w, http.StatusOK, res)
}

func (s *Service) HandleWriteFile(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        r.Body = http.MaxBytesReader(w, r.Body, maxEditorFileBytes+(64<<10))
        var req WriteRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                // P2-10: a MaxBytesReader abort is NOT "invalid json" — say what
                // actually happened and include the limit.
                var maxErr *http.MaxBytesError
                if errors.As(err, &maxErr) {
                        writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{
                                "error": fmt.Sprintf("request body exceeds the editor limit (%.0f MB) — save a smaller file",
                                        float64(maxEditorFileBytes)/(1024*1024)),
                        })
                        return
                }
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Path)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if len(req.Content) > maxEditorFileBytes {
                writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "content exceeds editor limit"})
                return
        }
        if fi, err := os.Stat(path); err == nil && fi.IsDir() {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "path is a directory"})
                return
        }
        dir := filepath.Dir(path)
        if err := os.MkdirAll(dir, 0o755); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        // P2-3: CreateTemp creates 0600 files; a plain rename silently downgraded
        // existing 0644 files. Preserve the target's mode, defaulting to 0644.
        fileMode := os.FileMode(0o644)
        if fi, err := os.Stat(path); err == nil {
                fileMode = fi.Mode().Perm()
        }
        tmp, err := os.CreateTemp(dir, ".ocodex-write-*")
        if err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        tmpPath := tmp.Name()
        _, writeErr := tmp.WriteString(req.Content)
        closeErr := tmp.Close()
        if writeErr == nil && closeErr == nil {
                writeErr = os.Chmod(tmpPath, fileMode)
        }
        if writeErr == nil && closeErr == nil {
                writeErr = os.Rename(tmpPath, path)
        }
        if writeErr != nil || closeErr != nil {
                _ = os.Remove(tmpPath)
                msg := writeErr
                if msg == nil {
                        msg = closeErr
                }
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": msg.Error()})
                return
        }
        fi, _ := os.Stat(path)
        writeJSON(w, http.StatusOK, map[string]interface{}{
                "ok":        true,
                "path":      path,
                "sizeBytes": sizeOf(fi),
        })
}

func sizeOf(fi os.FileInfo) int64 {
        if fi == nil {
                return 0
        }
        return fi.Size()
}

func (s *Service) HandleMkdir(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req MkdirRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Path)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if err := os.MkdirAll(path, 0o755); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{"ok": true, "path": path})
}

func (s *Service) HandleDeletePath(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req DeleteRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        path, err := s.jailResolve(req.Path)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if s.isProtectedRoot(path) {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "refusing to delete the workspace or home root"})
                return
        }
        if _, err := os.Stat(path); err != nil {
                writeJSON(w, http.StatusNotFound, map[string]string{"error": "path not found"})
                return
        }
        if err := os.RemoveAll(path); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{"ok": true, "path": path})
}

func (s *Service) isProtectedRoot(path string) bool {
        clean := filepath.Clean(path)
        wsClean := filepath.Clean(s.WorkspaceDir)
        homeClean := filepath.Clean(s.HomeDir)
        return clean == wsClean || clean == homeClean || clean == filepath.Clean(filepath.Dir(s.WorkspaceDir))
}

func (s *Service) HandleRenamePath(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        var req RenameRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                return
        }
        from, err := s.jailResolve(req.From)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        to, err := s.jailResolve(req.To)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if _, err := os.Stat(from); err != nil {
                writeJSON(w, http.StatusNotFound, map[string]string{"error": "source not found"})
                return
        }
        if _, err := os.Lstat(to); err == nil {
                writeJSON(w, http.StatusConflict, map[string]string{"error": "target already exists"})
                return
        }
        if err := os.MkdirAll(filepath.Dir(to), 0o755); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        if err := os.Rename(from, to); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{"ok": true, "path": to})
}

func (s *Service) HandleUploadFile(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST required"})
                return
        }
        r.Body = http.MaxBytesReader(w, r.Body, maxUploadFileBytes+(64<<10))
        var req UploadRequest
        if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json or body too large"})
                return
        }
        path, err := s.jailResolve(req.Path)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        raw, err := base64.StdEncoding.DecodeString(req.Base64)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid base64 payload"})
                return
        }
        if len(raw) > maxUploadFileBytes {
                writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "file exceeds 20 MB ingest limit"})
                return
        }
        if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        if err := os.WriteFile(path, raw, 0o644); err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{"ok": true, "path": path, "sizeBytes": len(raw)})
}

func (s *Service) HandleRawFile(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        path, err := s.jailResolve(r.URL.Query().Get("path"))
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        fi, err := os.Stat(path)
        if err != nil || fi.IsDir() {
                writeJSON(w, http.StatusNotFound, map[string]string{"error": "file not found"})
                return
        }
        if fi.Size() > maxDownloadFileBytes {
                writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "file exceeds 100 MB export limit"})
                return
        }
        f, err := os.Open(path)
        if err != nil {
                writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
                return
        }
        defer f.Close()
        w.Header().Set("Content-Type", mimeFor(path))
        w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", filepath.Base(path)))
        http.ServeContent(w, r, filepath.Base(path), fi.ModTime(), f)
}

// HandleZipDownload streams a directory (or the active workspace when path is
// empty) as a standard ZIP archive. Symlinks are skipped to guarantee nothing
// outside the jail can ever be exported. By default build/VCS junk directories
// (.git, node_modules, build, ...) are skipped unless includeJunk=1|true.
func (s *Service) HandleZipDownload(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET required"})
                return
        }
        root, err := s.jailResolve(r.URL.Query().Get("path"))
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        fi, err := os.Stat(root)
        if err != nil || !fi.IsDir() {
                writeJSON(w, http.StatusNotFound, map[string]string{"error": "directory not found"})
                return
        }
        inc := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("includeJunk")))
        includeJunk := inc == "1" || inc == "true"

        type zipEntry struct {
                abs string
                rel string
                fi  os.FileInfo
        }
        entries := make([]zipEntry, 0, 64)
        var totalBytes int64
        walkErr := filepath.WalkDir(root, func(p string, d os.DirEntry, err error) error {
                if err != nil {
                        return nil
                }
                if p == root {
                        return nil
                }
                if IsSymlinkEntry(d) {
                        if d.IsDir() {
                                return filepath.SkipDir
                        }
                        return nil
                }
                if d.IsDir() {
                        if !includeJunk && skippedDirNames[d.Name()] {
                                return filepath.SkipDir
                        }
                        return nil
                }
                if !d.Type().IsRegular() {
                        return nil
                }
                info, infoErr := d.Info()
                if infoErr != nil {
                        return nil
                }
                if len(entries) >= maxZipFiles {
                        return fmt.Errorf("directory exceeds %d-file archive limit", maxZipFiles)
                }
                totalBytes += info.Size()
                if totalBytes > maxZipTotalBytes {
                        return fmt.Errorf("directory exceeds %d MB uncompressed archive limit", maxZipTotalBytes/(1<<20))
                }
                rel, relErr := filepath.Rel(root, p)
                if relErr != nil {
                        return nil
                }
                entries = append(entries, zipEntry{abs: p, rel: filepath.ToSlash(rel), fi: info})
                return nil
        })
        if walkErr != nil {
                writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": walkErr.Error()})
                return
        }

        zipName := filepath.Base(root)
        if zipName == "" || zipName == "." || zipName == "/" {
                zipName = "workspace"
        }
        w.Header().Set("Content-Type", "application/zip")
        w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", zipName+".zip"))
        zw := zip.NewWriter(w)
        defer zw.Close()

        for _, item := range entries {
                hdr, err := zip.FileInfoHeader(item.fi)
                if err != nil {
                        continue
                }
                hdr.Name = item.rel
                hdr.Method = zip.Deflate
                entryWriter, err := zw.CreateHeader(hdr)
                if err != nil {
                        return
                }
                f, err := os.Open(item.abs)
                if err != nil {
                        continue
                }
                _, _ = io.Copy(entryWriter, f)
                _ = f.Close()
        }
}

func mimeFor(path string) string {
        switch strings.ToLower(filepath.Ext(path)) {
        case ".png":
                return "image/png"
        case ".jpg", ".jpeg":
                return "image/jpeg"
        case ".gif":
                return "image/gif"
        case ".webp":
                return "image/webp"
        case ".svg":
                return "image/svg+xml"
        case ".pdf":
                return "application/pdf"
        case ".json":
                return "application/json"
        case ".md", ".markdown":
                return "text/markdown; charset=utf-8"
        case ".html":
                return "text/html; charset=utf-8"
        case ".css":
                return "text/css; charset=utf-8"
        case ".js", ".mjs", ".ts", ".tsx", ".jsx":
                return "text/plain; charset=utf-8"
        default:
                return "application/octet-stream"
        }
}

// HandleSearchFiles walks the jail and matches file names and text contents.
func (s *Service) HandleSearchFiles(w http.ResponseWriter, r *http.Request) {
        if r.Method != http.MethodGet && r.Method != http.MethodPost {
                writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "GET or POST required"})
                return
        }
        var req SearchRequest
        if r.Method == http.MethodPost {
                if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
                        writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
                        return
                }
        } else {
                req.Query = r.URL.Query().Get("query")
                req.Dir = r.URL.Query().Get("dir")
                req.MaxResults = atoiDefault(r.URL.Query().Get("maxResults"), 60)
                // v4.6.0: absent param = include hidden dirs (new default); only an
                // explicit 0/false opts out. 1/true keeps working for old callers.
                switch r.URL.Query().Get("includeHidden") {
                case "0", "false":
                        req.IncludeHidden = new(bool) // explicit false
                default:
                        req.IncludeHidden = nil // absent/1/true → default (include hidden)
                }
        }
        query := strings.TrimSpace(req.Query)
        if len(query) < 2 {
                writeJSON(w, http.StatusOK, map[string]interface{}{"hits": []SearchHit{}, "query": query})
                return
        }
        root, err := s.jailResolve(req.Dir)
        if err != nil {
                writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
                return
        }
        if req.MaxResults <= 0 || req.MaxResults > 200 {
                req.MaxResults = 60
        }
        lowerQuery := strings.ToLower(query)
        hits := make([]SearchHit, 0, req.MaxResults)
        deadline := time.Now().Add(8 * time.Second)

        var walkErr error
        walkErr = filepath.WalkDir(root, func(p string, d os.DirEntry, err error) error {
                if err != nil {
                        return nil
                }
                if time.Now().After(deadline) {
                        return filepath.SkipAll
                }
                name := d.Name()
                if d.IsDir() {
                        // v4.6.0: hidden dirs are searched unless the caller
                        // explicitly sent includeHidden=false; skippedDirNames
                        // (node_modules, .git, build) always stay excluded —
                        // they are junk for every caller.
                        if p != root && (skippedDirNames[name] || (req.IncludeHidden != nil && !*req.IncludeHidden && strings.HasPrefix(name, "."))) {
                                return filepath.SkipDir
                        }
                        if p != root && strings.Contains(strings.ToLower(name), lowerQuery) {
                                hits = append(hits, SearchHit{Path: p, IsDir: true, Match: name})
                                if len(hits) >= req.MaxResults {
                                        return filepath.SkipAll
                                }
                        }
                        return nil
                }
                if strings.Contains(strings.ToLower(name), lowerQuery) {
                        hits = append(hits, SearchHit{Path: p, Match: name})
                        if len(hits) >= req.MaxResults {
                                return filepath.SkipAll
                        }
                        return nil
                }
                // P1-1: never READ a symlinked entry — os.ReadFile follows the
                // link and would surface file contents from outside the jail.
                // (Name matches above are jail-local metadata and stay allowed.)
                if IsSymlinkEntry(d) {
                        return nil
                }
                if fi, statErr := d.Info(); statErr == nil && fi.Size() <= (512<<10) && isTextExt(name) {
                        if raw, readErr := os.ReadFile(p); readErr == nil && utf8.Valid(raw) && !bytes.ContainsRune(raw, 0) {
                                // v4.5.4 (P2-4): return EVERY occurrence (up to maxHitsPerFile)
                                // with its line number, not just the first one.
                                content := string(raw)
                                searchFrom := 0
                                perFile := 0
                                for perFile < maxHitsPerFile {
                                        idx := indexFold(content[searchFrom:], query)
                                        if idx < 0 {
                                                break
                                        }
                                        idx += searchFrom
                                        start := idx
                                        if start > 60 {
                                                start = idx - 60
                                        }
                                        end := idx + len(query) + 120
                                        if end > len(content) {
                                                end = len(content)
                                        }
                                        snippet := strings.ReplaceAll(content[start:end], "\n", " ")
                                        line := 1 + strings.Count(content[:idx], "\n")
                                        hits = append(hits, SearchHit{
                                                Path:    p,
                                                Match:   fmt.Sprintf("line %d", line),
                                                Snippet: snippet,
                                        })
                                        perFile++
                                        searchFrom = idx + len(query)
                                        if searchFrom >= len(content) {
                                                break
                                        }
                                        if len(hits) >= req.MaxResults {
                                                return filepath.SkipAll
                                        }
                                }
                        }
                }
                return nil
        })
        _ = walkErr
        sort.Slice(hits, func(i, j int) bool { return strings.ToLower(hits[i].Path) < strings.ToLower(hits[j].Path) })
        if len(hits) > req.MaxResults {
                hits = hits[:req.MaxResults]
        }
        writeJSON(w, http.StatusOK, map[string]interface{}{"query": query, "root": root, "hits": hits})
}

func indexFold(s, sub string) int {
        return strings.Index(strings.ToLower(s), strings.ToLower(sub))
}

func atoiDefault(v string, def int) int {
        if v == "" {
                return def
        }
        n := 0
        for _, c := range v {
                if c < '0' || c > '9' {
                        return def
                }
                n = n*10 + int(c-'0')
                if n > 1_000_000 {
                        return def
                }
        }
        return n
}

func isTextExt(name string) bool {
        // P2-4: extensionless files (README, LICENSE, Makefile, Dockerfile,
        // AGENTS.md, ...) are common workspace files and were never searched.
        // The UTF-8 + no-NUL sniff below guards against binary payloads.
        if filepath.Ext(name) == "" {
                return true
        }
        switch strings.ToLower(filepath.Ext(name)) {
        case ".md", ".txt", ".json", ".yaml", ".yml", ".toml", ".kt", ".kts", ".java", ".py",
                ".go", ".rs", ".c", ".h", ".cpp", ".hpp", ".cs", ".rb", ".php", ".sh", ".bash",
                ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".html", ".css", ".scss", ".xml",
                ".gradle", ".properties", ".conf", ".ini", ".sql", ".dart", ".swift", ".lock",
                ".gitignore", ".env", ".csv", ".log":
                return true
        }
        return false
}

var _ = io.Discard // keep io import if future streaming uploads land
