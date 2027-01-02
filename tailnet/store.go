package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"sync"

	"tailscale.com/atomicfile"
	"tailscale.com/ipn"
)

// loginStore keeps the device's login, with the private keys that prove who it is, in one encrypted file.
type loginStore struct {
	path string
	aead cipher.AEAD

	mu     sync.Mutex
	values map[ipn.StateKey][]byte
}

// openStore reads the login in path, or starts an empty one if there's none. The key is 32 bytes.
func openStore(path string, key []byte) (*loginStore, error) {
	if len(key) != 32 {
		return nil, fmt.Errorf("the key has %d bytes, not 32", len(key))
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	s := &loginStore{path: path, aead: aead, values: map[ipn.StateKey][]byte{}}
	sealed, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	n := aead.NonceSize()
	if len(sealed) < n {
		return nil, fail(codeState, "the saved login is damaged")
	}
	plain, err := aead.Open(nil, sealed[:n], sealed[n:], nil)
	if err != nil {
		return nil, fail(codeState, "the saved login can't be decrypted")
	}
	if err := json.Unmarshal(plain, &s.values); err != nil {
		return nil, fail(codeState, "the saved login is damaged")
	}
	return s, nil
}

// ReadState implements [ipn.StateStore].
func (s *loginStore) ReadState(id ipn.StateKey) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.values[id]
	if !ok {
		return nil, ipn.ErrStateNotExist
	}
	return bytes.Clone(v), nil
}

// WriteState implements [ipn.StateStore].
func (s *loginStore) WriteState(id ipn.StateKey, v []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if v == nil {
		delete(s.values, id)
	} else {
		s.values[id] = bytes.Clone(v)
	}
	plain, err := json.Marshal(s.values)
	if err != nil {
		return err
	}
	nonce := make([]byte, s.aead.NonceSize())
	rand.Read(nonce) // never fails
	return atomicfile.WriteFile(s.path, s.aead.Seal(nonce, nonce, plain, nil), 0o600)
}
