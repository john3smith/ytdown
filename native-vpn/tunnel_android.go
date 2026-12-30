package main

// #include <stdint.h>
import "C"

import (
	"bufio"
	"context"
	"io"
	"net"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

func main() {}

type tunnel struct {
	ctx    context.Context
	cancel context.CancelFunc
	dev    *os.File
	link   *channel.Endpoint
	stack  *stack.Stack
	slots  chan struct{}
	splits atomic.Int64
	once   sync.Once
}

func (t *tunnel) close() {
	t.once.Do(func() {
		t.cancel()
		t.dev.Close()
		t.link.Close()
		go t.stack.Destroy()
	})
}

// Android routes only the allowlisted UIDs. The service UID is excluded, so
// upstream connections use the device network without routing back into TUN.
func (t *tunnel) dial(proto string, id stack.TransportEndpointID) (net.Conn, error) {
	host := net.IP(id.LocalAddress.AsSlice()).String()
	d := net.Dialer{Timeout: 12 * time.Second}
	return d.DialContext(t.ctx, proto, net.JoinHostPort(host, strconv.Itoa(int(id.LocalPort))))
}

func (t *tunnel) tcp(r *tcp.ForwarderRequest) {
	select {
	case t.slots <- struct{}{}:
		defer func() { <-t.slots }()
	default:
		r.Complete(true)
		return
	}
	id := r.ID()
	out, err := t.dial("tcp", id)
	if err != nil {
		r.Complete(true)
		return
	}
	defer out.Close()
	stop := context.AfterFunc(t.ctx, func() { out.Close() })
	defer stop()
	var q waiter.Queue
	ep, e := r.CreateEndpoint(&q)
	r.Complete(e != nil)
	if e != nil {
		return
	}
	in := gonet.NewTCPConn(&q, ep)
	defer in.Close()
	done := make(chan struct{})
	go func() {
		defer close(done)
		io.Copy(in, out)
		in.CloseWrite()
		in.SetReadDeadline(time.Now().Add(10 * time.Second))
	}()
	src := bufio.NewReader(in)
	if id.LocalPort == 443 {
		in.SetReadDeadline(time.Now().Add(20 * time.Second))
		split, err := forwardHello(src, out)
		if err != nil {
			return
		}
		if split {
			t.splits.Add(1)
		}
		in.SetReadDeadline(time.Time{})
	}
	if _, err := io.Copy(out, src); err != nil {
		return
	}
	out.(*net.TCPConn).CloseWrite()
	out.SetReadDeadline(time.Now().Add(2 * time.Minute))
	<-done
}

func (t *tunnel) udp(r *udp.ForwarderRequest) bool {
	id := r.ID()
	// Return port unreachable for QUIC so browsers can negotiate TLS over TCP.
	if id.LocalPort == 443 {
		return false
	}
	select {
	case t.slots <- struct{}{}:
	default:
		return false
	}
	var q waiter.Queue
	ep, e := r.CreateEndpoint(&q)
	if e != nil {
		<-t.slots
		return false
	}
	go func() {
		defer func() { <-t.slots }()
		in := gonet.NewUDPConn(&q, ep)
		defer in.Close()
		out, err := t.dial("udp", id)
		if err != nil {
			return
		}
		defer out.Close()
		closeBoth := func() { out.Close(); in.Close() }
		stop := context.AfterFunc(t.ctx, closeBoth)
		defer stop()
		copyPackets := func(dst, src net.Conn) {
			defer closeBoth()
			data := make([]byte, 65535)
			for {
				src.SetReadDeadline(time.Now().Add(90 * time.Second))
				n, err := src.Read(data)
				if err != nil {
					return
				}
				if _, err = dst.Write(data[:n]); err != nil {
					return
				}
			}
		}
		go copyPackets(in, out)
		copyPackets(out, in)
	}()
	return true
}

func (t *tunnel) read() {
	defer t.close()
	data := make([]byte, 65535)
	for {
		n, err := t.dev.Read(data)
		if err != nil || n == 0 {
			return
		}
		var proto tcpip.NetworkProtocolNumber
		switch data[0] >> 4 {
		case 4:
			proto = ipv4.ProtocolNumber
		case 6:
			proto = ipv6.ProtocolNumber
		default:
			continue
		}
		pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(append([]byte(nil), data[:n]...))})
		t.link.InjectInbound(proto, pkt)
		pkt.DecRef()
	}
}

func (t *tunnel) write() {
	defer t.close()
	for {
		p := t.link.ReadContext(t.ctx)
		if p == nil {
			return
		}
		v := p.ToView()
		p.DecRef()
		_, err := t.dev.Write(v.AsSlice())
		v.Release()
		if err != nil {
			return
		}
	}
}

var mu sync.Mutex
var active *tunnel

//export Java_com_local_ytdown_AppVpnService_openTunnel
func Java_com_local_ytdown_AppVpnService_openTunnel(env, cls unsafe.Pointer, fd C.int) C.int {
	mu.Lock()
	defer mu.Unlock()
	if active != nil {
		return 0
	}
	dup, err := syscall.Dup(int(fd))
	if err != nil {
		return 0
	}
	syscall.CloseOnExec(dup)
	if syscall.SetNonblock(dup, true) != nil {
		syscall.Close(dup)
		return 0
	}
	ctx, cancel := context.WithCancel(context.Background())
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	t := &tunnel{ctx: ctx, cancel: cancel, dev: os.NewFile(uintptr(dup), "tun"), stack: s, link: channel.New(512, 1500, ""), slots: make(chan struct{}, 256)}
	if s.CreateNIC(1, t.link) != nil || s.SetPromiscuousMode(1, true) != nil || s.SetSpoofing(1, true) != nil {
		t.close()
		return 0
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcp.NewForwarder(s, 0, 128, t.tcp).HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udp.NewForwarder(s, t.udp).HandlePacket)
	active = t
	go t.read()
	go t.write()
	return 1
}

//export Java_com_local_ytdown_AppVpnService_closeTunnel
func Java_com_local_ytdown_AppVpnService_closeTunnel(env, cls unsafe.Pointer) {
	mu.Lock()
	defer mu.Unlock()
	if active != nil {
		active.close()
		active = nil
	}
}

//export Java_com_local_ytdown_AppVpnService_splitCount
func Java_com_local_ytdown_AppVpnService_splitCount(env, cls unsafe.Pointer) C.longlong {
	mu.Lock()
	defer mu.Unlock()
	if active == nil || active.ctx.Err() != nil {
		return -1
	}
	return C.longlong(active.splits.Load())
}
