package workspace

import (
	"archive/zip"
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestHandleZipDownloadCreatesValidArchiveAndSkipsSymlinksAndJunk(t *testing.T) {
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	if err := os.MkdirAll(filepath.Join(ws, "src"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Join(ws, ".git"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(ws, "README.md"), []byte("# OpencodeX\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(ws, "src", "hello.txt"), []byte("hello world"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(ws, ".git", "HEAD"), []byte("ref: refs/heads/main"), 0o644); err != nil {
		t.Fatal(err)
	}
	// Symlink pointing outside the jail must be skipped
	outside := filepath.Join(t.TempDir(), "secret.txt")
	_ = os.WriteFile(outside, []byte("TOP_SECRET"), 0o644)
	_ = os.Symlink(outside, filepath.Join(ws, "leak.txt"))

	svc := &Service{HomeDir: home, WorkspaceDir: ws}
	req := httptest.NewRequest(http.MethodGet, "/api/bridge/fs/zip?path="+ws, nil)
	rec := httptest.NewRecorder()
	svc.HandleZipDownload(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d: %s", rec.Code, rec.Body.String())
	}
	if ct := rec.Header().Get("Content-Type"); ct != "application/zip" {
		t.Fatalf("expected application/zip, got %q", ct)
	}
	zr, err := zip.NewReader(bytes.NewReader(rec.Body.Bytes()), int64(rec.Body.Len()))
	if err != nil {
		t.Fatalf("invalid zip returned: %v", err)
	}
	names := map[string]bool{}
	for _, f := range zr.File {
		names[f.Name] = true
	}
	if !names["README.md"] || !names["src/hello.txt"] {
		t.Fatalf("expected README.md and src/hello.txt in zip, got %v", names)
	}
	if names[".git/HEAD"] {
		t.Fatalf("expected .git junk to be skipped by default, got %v", names)
	}
	if names["leak.txt"] {
		t.Fatalf("expected symlink leak.txt to be skipped for jail safety")
	}
}

func TestHandleZipDownloadRejectsOutsideJail(t *testing.T) {
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	_ = os.MkdirAll(ws, 0o755)
	svc := &Service{HomeDir: home, WorkspaceDir: ws}

	req := httptest.NewRequest(http.MethodGet, "/api/bridge/fs/zip?path=/etc", nil)
	rec := httptest.NewRecorder()
	svc.HandleZipDownload(rec, req)
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for outside-jail zip, got %d", rec.Code)
	}
}

func TestControlHubBackgroundJobEmitsCompletionEvent(t *testing.T) {
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	_ = os.MkdirAll(ws, 0o755)
	svc := &Service{HomeDir: home, WorkspaceDir: ws}
	hub := NewControlHub(svc)
	defer hub.StopAll()

	ch := hub.subscribe()
	defer hub.unsubscribe(ch)

	job, err := hub.StartJob("echo done-marker-470", ws, "Check the test output", "Echo job", 1)
	if err != nil {
		t.Fatalf("StartJob failed: %v", err)
	}
	if job.ID == "" {
		t.Fatalf("expected non-empty job ID")
	}

	select {
	case ev := <-ch:
		if ev.Action != "job_completed" {
			t.Fatalf("expected job_completed event, got %q", ev.Action)
		}
		if ev.JobID != job.ID {
			t.Fatalf("expected jobId %q, got %q", job.ID, ev.JobID)
		}
		if ev.ExitCode != 0 {
			t.Fatalf("expected exit 0, got %d", ev.ExitCode)
		}
		if !strings.Contains(ev.OutputTail, "done-marker-470") {
			t.Fatalf("expected output tail to contain marker, got %q", ev.OutputTail)
		}
		if ev.Prompt != "Check the test output" {
			t.Fatalf("expected preserved wake prompt, got %q", ev.Prompt)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for job_completed event")
	}
}

func TestControlHubValidationAndPendingDrain(t *testing.T) {
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	_ = os.MkdirAll(ws, 0o755)
	hub := NewControlHub(&Service{HomeDir: home, WorkspaceDir: ws})

	// Reject empty prompt on schedule_clock
	reqBad := httptest.NewRequest(http.MethodPost, "/api/bridge/control/request", strings.NewReader(`{"action":"schedule_clock","delayMinutes":5}`))
	recBad := httptest.NewRecorder()
	hub.HandleControlRequest(recBad, reqBad)
	if recBad.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for missing prompt, got %d", recBad.Code)
	}

	// Accept valid close_app and drain via /pending
	reqOk := httptest.NewRequest(http.MethodPost, "/api/bridge/control/request", strings.NewReader(`{"action":"close_app","reason":"All done","mode":"full"}`))
	recOk := httptest.NewRecorder()
	hub.HandleControlRequest(recOk, reqOk)
	if recOk.Code != http.StatusOK {
		t.Fatalf("expected 200 for valid close_app, got %d: %s", recOk.Code, recOk.Body.String())
	}

	recDrain := httptest.NewRecorder()
	hub.HandleControlPending(recDrain, httptest.NewRequest(http.MethodGet, "/api/bridge/control/pending", nil))
	var out struct {
		Events []ControlEvent `json:"events"`
	}
	if err := json.Unmarshal(recDrain.Body.Bytes(), &out); err != nil {
		t.Fatalf("decode pending failed: %v", err)
	}
	if len(out.Events) != 1 || out.Events[0].Action != "close_app" || out.Events[0].Reason != "All done" {
		t.Fatalf("unexpected drained events: %+v", out.Events)
	}
}

func TestControlHubScheduleClockSessionTarget(t *testing.T) {
	home := t.TempDir()
	ws := filepath.Join(home, "workspace")
	_ = os.MkdirAll(ws, 0o755)
	hub := NewControlHub(&Service{HomeDir: home, WorkspaceDir: ws})

	// Default sessionTarget should normalize to same_session
	reqSame := httptest.NewRequest(http.MethodPost, "/api/bridge/control/request",
		strings.NewReader(`{"action":"schedule_clock","delayMinutes":10,"prompt":"Continue work"}`))
	recSame := httptest.NewRecorder()
	hub.HandleControlRequest(recSame, reqSame)
	if recSame.Code != http.StatusOK {
		t.Fatalf("expected 200 for same_session default, got %d: %s", recSame.Code, recSame.Body.String())
	}

	// Explicit new_session + custom title
	reqNew := httptest.NewRequest(http.MethodPost, "/api/bridge/control/request",
		strings.NewReader(`{"action":"schedule_clock","delayMinutes":15,"prompt":"Audit repo","sessionTarget":"new_session","sessionTitle":"Nightly Audit"}`))
	recNew := httptest.NewRecorder()
	hub.HandleControlRequest(recNew, reqNew)
	if recNew.Code != http.StatusOK {
		t.Fatalf("expected 200 for new_session, got %d: %s", recNew.Code, recNew.Body.String())
	}

	// Invalid sessionTarget rejected with 400
	reqBad := httptest.NewRequest(http.MethodPost, "/api/bridge/control/request",
		strings.NewReader(`{"action":"schedule_clock","delayMinutes":5,"prompt":"X","sessionTarget":"bogus"}`))
	recBad := httptest.NewRecorder()
	hub.HandleControlRequest(recBad, reqBad)
	if recBad.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for invalid sessionTarget, got %d", recBad.Code)
	}

	events := hub.DrainPending()
	if len(events) != 2 {
		t.Fatalf("expected 2 events, got %d", len(events))
	}
	if events[0].SessionTarget != "same_session" {
		t.Fatalf("expected default same_session, got %q", events[0].SessionTarget)
	}
	if events[1].SessionTarget != "new_session" || events[1].SessionTitle != "Nightly Audit" {
		t.Fatalf("unexpected new_session event: %+v", events[1])
	}
}

