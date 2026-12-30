package main

import (
	"bufio"
	"encoding/binary"
	"io"
	"time"
)

// Locate the middle of the first server name without retaining its value.
// Incomplete or unfamiliar hellos use the split after the handshake type.
func splitOffset(msg []byte) int {
	const fallback = 1
	pos := 4 + 2 + 32                      // handshake header, version and random
	for _, width := range []int{1, 2, 1} { // session ID, ciphers, compression
		if pos+width > len(msg) {
			return fallback
		}
		length := int(msg[pos])
		if width == 2 {
			length = int(binary.BigEndian.Uint16(msg[pos:]))
		}
		pos += width
		if pos+length > len(msg) {
			return fallback
		}
		pos += length
	}
	if pos+2 > len(msg) || int(binary.BigEndian.Uint16(msg[pos:])) != len(msg)-pos-2 {
		return fallback
	}
	pos += 2
	for pos+4 <= len(msg) {
		kind := binary.BigEndian.Uint16(msg[pos:])
		size := int(binary.BigEndian.Uint16(msg[pos+2:]))
		pos += 4
		if pos+size > len(msg) {
			return fallback
		}
		if kind == 0 && size >= 7 && msg[pos+2] == 0 {
			length := int(binary.BigEndian.Uint16(msg[pos+3:]))
			if length >= 2 && length+5 == size && int(binary.BigEndian.Uint16(msg[pos:])) == size-2 {
				return pos + 5 + length/2
			}
		}
		pos += size
	}
	return fallback
}

// Reframe only the first ClientHello. No decryption or certificate substitution.
func forwardHello(src *bufio.Reader, dst io.Writer) (bool, error) {
	first, err := src.Peek(1)
	if err != nil || first[0] != 22 {
		return false, nil
	}
	h, err := src.Peek(6)
	if err != nil || h[1] != 3 || h[5] != 1 {
		return false, nil
	}
	n := int(binary.BigEndian.Uint16(h[3:5]))
	if n < 4 || n > 16384 {
		return false, nil
	}
	minor := h[2]
	src.Discard(5)
	msg := make([]byte, n)
	if _, err = io.ReadFull(src, msg); err != nil {
		return false, err
	}
	at := splitOffset(msg)
	writeRecord := func(chunk []byte) error {
		data := make([]byte, 5+len(chunk))
		data[0], data[1], data[2] = 22, 3, minor
		binary.BigEndian.PutUint16(data[3:], uint16(len(chunk)))
		copy(data[5:], chunk)
		_, err := dst.Write(data)
		return err
	}
	if err = writeRecord(msg[:at]); err != nil {
		return false, err
	}
	time.Sleep(20 * time.Millisecond)
	err = writeRecord(msg[at:])
	return err == nil, err
}
