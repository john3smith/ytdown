package main

import (
	"bufio"
	"bytes"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestPassThrough(t *testing.T) {
	for _, data := range [][]byte{{}, []byte("GET /"), {22, 3}, {22, 3, 1, 0, 4, 2, 0, 0, 0}, {22, 3, 3, 255, 255, 1}} {
		src := bufio.NewReader(bytes.NewReader(data))
		var out bytes.Buffer
		if ok, err := forwardHello(src, &out); ok || err != nil {
			t.Fatal("unexpected split")
		}
		io.Copy(&out, src)
		if !bytes.Equal(out.Bytes(), data) {
			t.Fatal("pass-through bytes changed")
		}
	}
}

func TestVerifiedTLS(t *testing.T) {
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok")) }))
	defer srv.Close()
	client, proxy := net.Pipe()
	defer client.Close()
	tcp, err := net.DialTimeout("tcp", srv.Listener.Addr().String(), time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer tcp.Close()
	defer proxy.Close()
	client.SetDeadline(time.Now().Add(5 * time.Second))
	go io.Copy(proxy, tcp)
	go func() {
		src := bufio.NewReader(proxy)
		if ok, err := forwardHello(src, tcp); !ok || err != nil {
			t.Error("not split")
			return
		}
		io.Copy(tcp, src)
	}()
	cfg := srv.Client().Transport.(*http.Transport).TLSClientConfig.Clone()
	cfg.ServerName = "127.0.0.1"
	conn := tls.Client(client, cfg)
	if err := conn.Handshake(); err != nil {
		t.Fatal(err)
	}
	if len(conn.ConnectionState().VerifiedChains) == 0 {
		t.Fatal("certificate not verified")
	}
}

func TestNameSplit(t *testing.T) {
	msg := append(make([]byte, 38), 0, 0, 2, 19, 1, 1, 0, 0, 21, 0, 0, 0, 17, 0, 15, 0, 0, 12)
	msg = append(msg, []byte("test.invalid")...)
	if at := splitOffset(msg); at != len(msg)-6 {
		t.Fatal(at)
	}
	for n := 1; n < len(msg); n++ {
		if splitOffset(msg[:n]) != 1 {
			t.Fatal(n)
		}
	}
}
