package libcore

import (
	"bufio"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"sync"
	"time"

	"github.com/xtls/xray-core/core"
)

// relayLifetime ends a relay its owner forgot to stop (the app crashed mid-download).
const relayLifetime = 15 * time.Minute

// A relay is an HTTP proxy on 127.0.0.1 (CONNECT only, Basic auth with a one-off password)
// whose connections go through a temporary core. The desktop app downloads its updates through
// it when the site is blocked directly: the download, its progress and the checksum stay the
// app's, and the core (SYSTEM as a service) writes no files.
type relay struct {
	inst     *core.Instance
	listener net.Listener
	auth     string
	timer    *time.Timer
	once     sync.Once
}

var (
	relaysMu sync.Mutex
	relays   = map[string]*relay{}
)

// StartRelay starts a relay through a temporary core from configJSON (a server's delay-test
// config) and returns {"id", "port", "user", "password"} as JSON.
func StartRelay(configJSON string) (string, error) {
	inst, err := startTemporary(configJSON)
	if err != nil {
		return "", err
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		_ = inst.Close()
		return "", err
	}
	id, password := randomHex(8), randomHex(16)
	r := &relay{inst: inst, listener: listener, auth: "Basic " + base64.StdEncoding.EncodeToString([]byte("limcore:"+password))}
	relaysMu.Lock()
	relays[id] = r
	relaysMu.Unlock()
	r.timer = time.AfterFunc(relayLifetime, func() { _ = StopRelay(id) })
	go r.serve()
	answer, _ := json.Marshal(map[string]any{
		"id": id, "port": listener.Addr().(*net.TCPAddr).Port, "user": "limcore", "password": password,
	})
	return string(answer), nil
}

// StopRelay closes a relay and its core; an unknown id is not an error.
func StopRelay(id string) error {
	relaysMu.Lock()
	r := relays[id]
	delete(relays, id)
	relaysMu.Unlock()
	if r != nil {
		r.close()
	}
	return nil
}

func (r *relay) close() {
	r.once.Do(func() {
		r.timer.Stop()
		_ = r.listener.Close()
		_ = r.inst.Close()
	})
}

func (r *relay) serve() {
	for {
		conn, err := r.listener.Accept()
		if err != nil {
			return
		}
		go r.handle(conn)
	}
}

func (r *relay) handle(conn net.Conn) {
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(30 * time.Second))
	reader := bufio.NewReader(conn)
	req, err := http.ReadRequest(reader)
	if err != nil {
		return
	}
	got := req.Header.Get("Proxy-Authorization")
	if subtle.ConstantTimeCompare([]byte(got), []byte(r.auth)) != 1 {
		_, _ = io.WriteString(conn, "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"limcore\"\r\nContent-Length: 0\r\n\r\n")
		return
	}
	if req.Method != http.MethodConnect {
		_, _ = io.WriteString(conn, "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n")
		return
	}
	upstream, err := dialThrough(r.inst, "tcp", req.Host)
	if err != nil {
		_, _ = io.WriteString(conn, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
		return
	}
	defer upstream.Close()
	if _, err := io.WriteString(conn, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		return
	}
	_ = conn.SetDeadline(time.Time{})
	done := make(chan struct{}, 2)
	go func() {
		// Bytes the client sent right after CONNECT may already sit in the reader.
		_, _ = io.Copy(upstream, reader)
		done <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(conn, upstream)
		done <- struct{}{}
	}()
	<-done
}

func randomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(errors.New("no randomness"))
	}
	return hex.EncodeToString(b)
}
