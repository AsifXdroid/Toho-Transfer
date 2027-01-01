package main

import "sync"

// sleepGuard refcounts active transfers; prevention is on while count > 0.
type sleepGuard struct {
	mu    sync.Mutex
	count int
}

func newSleepGuard() *sleepGuard { return &sleepGuard{} }

func (g *sleepGuard) acquire() {
	g.mu.Lock()
	g.count++
	first := g.count == 1
	g.mu.Unlock()
	if first {
		setSleepPrevention(true)
	}
}

func (g *sleepGuard) release() {
	g.mu.Lock()
	if g.count > 0 {
		g.count--
	}
	last := g.count == 0
	g.mu.Unlock()
	if last {
		setSleepPrevention(false)
	}
}
