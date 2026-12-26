package main

import (
	"crypto/rand"
	"crypto/subtle"
	"fmt"
	"math/big"
	"sync"
	"time"
)

const (
	pinTTL         = 3 * time.Minute
	pinMaxAttempts = 5
)

type PairResult string

const (
	PairOK      PairResult = "ok"
	PairNoPin   PairResult = "no_active_pin"
	PairWrong   PairResult = "wrong_pin"
	PairBlocked PairResult = "too_many_attempts"
)

// Pairing 管理一次性的 4 位 PIN：3 分钟过期，用一次作废，输错 5 次作废。
type Pairing struct {
	mu      sync.Mutex
	pin     string
	expires time.Time
	left    int
	now     func() time.Time
}

func NewPairing() *Pairing { return &Pairing{now: time.Now} }

func (p *Pairing) New() (pin string, expires time.Time) {
	n, err := rand.Int(rand.Reader, big.NewInt(10000))
	if err != nil {
		panic(err)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.pin, p.left, p.expires = fmt.Sprintf("%04d", n.Int64()), pinMaxAttempts, p.now().Add(pinTTL)
	return p.pin, p.expires
}

func (p *Pairing) Cancel() { p.mu.Lock(); p.pin = ""; p.mu.Unlock() }

func (p *Pairing) Current() (pin string, remaining time.Duration) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.pin == "" || !p.now().Before(p.expires) {
		return "", 0
	}
	return p.pin, p.expires.Sub(p.now())
}

func (p *Pairing) Try(pin string) (PairResult, int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.pin == "" || !p.now().Before(p.expires) {
		p.pin = ""
		return PairNoPin, 0
	}
	if subtle.ConstantTimeCompare([]byte(pin), []byte(p.pin)) == 1 {
		p.pin = ""
		return PairOK, 0
	}
	p.left--
	if p.left <= 0 {
		p.pin = ""
		return PairBlocked, 0
	}
	return PairWrong, p.left
}
