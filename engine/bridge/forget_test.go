package bridge

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"testing"

	"github.com/rclone/rclone/fs"
)

// Un OneDrive inventado con el Rclone de verdad: carpetas que se borran o cambian de nombre desde otro equipo.
// Va en un proceso aparte porque el proxy se lee una sola vez.
func TestForget(t *testing.T) {
	if os.Getenv("OLVIDAR") == "" {
		cmd := exec.Command(os.Args[0], "-test.run=^TestForget$", "-test.v")
		cmd.Env = append(os.Environ(), "OLVIDAR=1")
		out, err := cmd.CombinedOutput()
		if err != nil {
			t.Fatalf("%v\n%s", err, out)
		}
		return
	}

	type item struct{ parent, name string }
	var lock sync.Mutex
	items := map[string]item{"D!r": {"", "root"}, "D!a": {"D!r", "a"}, "D!b": {"D!a", "b"}, "D!c": {"D!b", "c"}}
	set := func(change func()) { lock.Lock(); defer lock.Unlock(); change() }
	alive := func(id string) bool {
		for id != "" {
			i, ok := items[id]
			if !ok {
				return false
			}
			id = i.parent
		}
		return true
	}
	show := func(id string) map[string]any {
		return map[string]any{"id": id, "name": items[id].name, "folder": map[string]any{"childCount": 1}, "parentReference": map[string]any{"driveId": "D"}}
	}
	one := regexp.MustCompile(`^/v1\.0/drives/[^/]+/(?:items/([^/:]+)|root)(?::/([^/:]+):?)?(/children)?$`)
	graph := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		lock.Lock()
		defer lock.Unlock()
		w.Header().Set("Content-Type", "application/json")
		m := one.FindStringSubmatch(r.URL.Path)
		if m == nil {
			t.Logf("no previsto: %s", r.URL.Path)
			w.WriteHeader(400)
			return
		}
		id := m[1]
		if id == "" || id == "root" {
			id = "D!r"
		}
		if m[2] != "" {
			found := ""
			for k, i := range items {
				if i.parent == id && i.name == m[2] {
					found = k
				}
			}
			id = found
		}
		if id == "" || !alive(id) {
			w.WriteHeader(404)
			_, _ = io.WriteString(w, `{"error":{"code":"itemNotFound","message":"Item does not exist"}}`)
			return
		}
		if m[3] == "" {
			_ = json.NewEncoder(w).Encode(show(id))
			return
		}
		value := []any{}
		for k, i := range items {
			if i.parent == id {
				value = append(value, show(k))
			}
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"value": value})
	}))
	defer graph.Close()
	proxy := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		to, err := net.Dial("tcp", graph.Listener.Addr().String())
		if err != nil {
			t.Error(err)
			return
		}
		w.WriteHeader(200)
		from, _, err := w.(http.Hijacker).Hijack()
		if err != nil {
			t.Error(err)
			return
		}
		go func() { _, _ = io.Copy(to, from); _ = to.Close() }()
		_, _ = io.Copy(from, to)
		_ = from.Close()
	}))
	defer proxy.Close()
	for _, name := range []string{"HTTPS_PROXY", "https_proxy"} {
		_ = os.Setenv(name, proxy.URL)
	}
	fs.GetConfig(context.Background()).InsecureSkipVerify = true
	fs.GetConfig(context.Background()).LowLevelRetries = 1

	dir := t.TempDir()
	if err := Start(filepath.Join(dir, "motor.conf"), "clave", dir); err != nil {
		t.Fatal(err)
	}
	call(t, "config/create", map[string]any{"name": "nube", "type": "onedrive", "opt": map[string]any{"nonInteractive": true}, "parameters": map[string]any{
		"drive_id": "D", "drive_type": "business", "token": `{"access_token":"x","token_type":"Bearer","refresh_token":"y","expiry":"2099-01-01T00:00:00Z"}`,
	}})
	list := func(path string) string {
		raw, _ := json.Marshal(map[string]any{"fs": "nube:", "remote": path})
		r := Call("operations/list", string(raw))
		if r.Status != 200 {
			return r.Output
		}
		return "bien " + r.Output
	}
	for _, p := range []string{"", "a", "a/b", "a/b/c"} {
		if out := list(p); !strings.HasPrefix(out, "bien") {
			t.Fatalf("%q: %s", p, out)
		}
	}

	// Cambiada de nombre fuera: con lo recordado se sigue leyendo; al olvidar, ya no está.
	set(func() { items["D!b"] = item{"D!a", "otra"} })
	if out := list("a/b/c"); !strings.HasPrefix(out, "bien") {
		t.Logf("sin olvidar: %s", out)
	}
	if err := Forget("nube:"); err != nil {
		t.Fatal(err)
	}
	if out := list("a/b/c"); !strings.Contains(out, "directory not found") {
		t.Fatalf("cambiada de nombre: %s", out)
	}
	if out := list("a"); !strings.HasPrefix(out, "bien") || !strings.Contains(out, "otra") {
		t.Fatal(out)
	}

	// Borrada fuera, con las rutas recordadas.
	set(func() { items["D!b"] = item{"D!a", "b"} })
	list("a")
	list("a/b/c")
	set(func() { delete(items, "D!b") })
	if out := list("a/b/c"); !strings.Contains(out, "itemNotFound") {
		t.Fatalf("la app busca este texto: %s", out)
	}
	if err := Forget("nube:"); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{"a/b/c", "a/b"} {
		if out := list(p); !strings.Contains(out, "directory not found") {
			t.Fatalf("%q: %s", p, out)
		}
	}
	if out := list("a"); !strings.HasPrefix(out, "bien") {
		t.Fatal(out)
	}
}
