package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Auto-update from GitHub Releases. A release must contain:
//
//	TanawPC.exe      the new program
//	SHA256SUMS.txt   "<sha256>  TanawPC.exe"
const exeAsset = "TanawPC.exe"
const sumsAsset = "SHA256SUMS.txt"

type ghRelease struct {
	TagName string `json:"tag_name"`
	Assets  []struct {
		Name string `json:"name"`
		URL  string `json:"browser_download_url"`
	} `json:"assets"`
}

// newerVersion reports whether tag (e.g. "v1.2.3") is newer than cur.
func newerVersion(tag, cur string) bool {
	a, b := parseVer(tag), parseVer(cur)
	for i := 0; i < 3; i++ {
		if a[i] != b[i] {
			return a[i] > b[i]
		}
	}
	return false
}

func parseVer(s string) [3]int {
	s = strings.TrimPrefix(strings.TrimSpace(s), "v")
	if i := strings.IndexAny(s, "-+"); i >= 0 {
		s = s[:i]
	}
	var out [3]int
	for i, p := range strings.SplitN(s, ".", 3) {
		out[i], _ = strconv.Atoi(p)
	}
	return out
}

var httpClient = &http.Client{Timeout: 5 * time.Minute}

func latestRelease(ctx context.Context) (*ghRelease, error) {
	if updateRepo == "" {
		return nil, errors.New("no update repo configured")
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://api.github.com/repos/"+updateRepo+"/releases/latest", nil)
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "TanawPC/"+version)
	resp, err := httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("GitHub releases: HTTP %d", resp.StatusCode)
	}
	var r ghRelease
	return &r, json.NewDecoder(resp.Body).Decode(&r)
}

func download(ctx context.Context, url string, w io.Writer) error {
	req, _ := http.NewRequestWithContext(ctx, "GET", url, nil)
	req.Header.Set("User-Agent", "TanawPC/"+version)
	resp, err := httpClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("download: HTTP %d", resp.StatusCode)
	}
	_, err = io.Copy(w, io.LimitReader(resp.Body, 200<<20))
	return err
}

// CheckForUpdate downloads and verifies a newer release. It returns the path of
// the verified new exe, or "" when already up to date.
func CheckForUpdate(ctx context.Context) (string, string, error) {
	rel, err := latestRelease(ctx)
	if err != nil {
		return "", "", err
	}
	if !newerVersion(rel.TagName, version) {
		return "", rel.TagName, nil
	}
	var exeURL, sumsURL string
	for _, a := range rel.Assets {
		switch a.Name {
		case exeAsset:
			exeURL = a.URL
		case sumsAsset:
			sumsURL = a.URL
		}
	}
	if exeURL == "" || sumsURL == "" {
		return "", rel.TagName, fmt.Errorf("release %s is missing %s or %s", rel.TagName, exeAsset, sumsAsset)
	}

	var sums strings.Builder
	if err := download(ctx, sumsURL, &sums); err != nil {
		return "", rel.TagName, err
	}
	want := ""
	sc := bufio.NewScanner(strings.NewReader(sums.String()))
	for sc.Scan() {
		f := strings.Fields(sc.Text())
		if len(f) == 2 && strings.TrimPrefix(f[1], "*") == exeAsset {
			want = strings.ToLower(f[0])
		}
	}
	if want == "" {
		return "", rel.TagName, errors.New("no checksum for " + exeAsset)
	}

	dir := filepath.Dir(currentExe())
	newPath := filepath.Join(dir, "TanawPC.new.exe")
	f, err := os.Create(newPath)
	if err != nil {
		return "", rel.TagName, err
	}
	hsh := sha256.New()
	err = download(ctx, exeURL, io.MultiWriter(f, hsh))
	f.Close()
	if err != nil {
		os.Remove(newPath)
		return "", rel.TagName, err
	}
	if got := hex.EncodeToString(hsh.Sum(nil)); got != want {
		os.Remove(newPath)
		return "", rel.TagName, fmt.Errorf("checksum mismatch for %s", rel.TagName)
	}
	return newPath, rel.TagName, nil
}

func currentExe() string {
	p, err := os.Executable()
	if err != nil {
		return os.Args[0]
	}
	if r, err := filepath.EvalSymlinks(p); err == nil {
		return r
	}
	return p
}

// swapInNewExe replaces the running exe with newPath. Windows lets a running
// exe be renamed (not deleted), so: current -> .old, new -> current.
func swapInNewExe(newPath string) (string, error) {
	cur := currentExe()
	old := strings.TrimSuffix(cur, filepath.Ext(cur)) + ".old.exe"
	_ = os.Remove(old)
	if err := os.Rename(cur, old); err != nil {
		return "", err
	}
	if err := os.Rename(newPath, cur); err != nil {
		_ = os.Rename(old, cur)
		return "", err
	}
	return cur, nil
}

func cleanupOldExe() {
	cur := currentExe()
	_ = os.Remove(strings.TrimSuffix(cur, filepath.Ext(cur)) + ".old.exe")
}

// updateLoop checks shortly after start and then every 6 hours.
func updateLoop(ctx context.Context, apply func(newPath, tag string)) {
	timer := time.NewTimer(2 * time.Minute)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-timer.C:
		}
		path, tag, err := CheckForUpdate(ctx)
		switch {
		case err != nil:
			logf("update check: %v", err)
		case path != "":
			logf("update: downloaded %s", tag)
			apply(path, tag)
		}
		timer.Reset(6 * time.Hour)
	}
}
