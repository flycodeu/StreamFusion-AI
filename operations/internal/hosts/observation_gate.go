package hosts

import (
	"context"
	"errors"
	"sync"
	"time"
)

// ObservationGate coordinates one observation per host with the shared probe budget.
type ObservationGate struct {
	mu     sync.Mutex
	active map[string]struct{}
	slots  chan struct{}
}

func NewObservationGate(slots chan struct{}) *ObservationGate {
	return &ObservationGate{slots: slots, active: make(map[string]struct{})}
}

// A host gate and four shared probe slots bound all observation work. The
// scheduler never waits on a busy host; durable items remain queued for its next tick.
func (g *ObservationGate) Acquire(ctx context.Context, id string, background bool) (func(), error) {
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if _, busy := g.active[id]; busy {
		return nil, errors.New("HOST_BUSY")
	}
	if background && len(g.slots) >= 3 {
		return nil, errors.New("CHECK_BUSY")
	}
	select {
	case g.slots <- struct{}{}:
	default:
		return nil, errors.New("CHECK_BUSY")
	}
	g.active[id] = struct{}{}
	return func() {
		g.mu.Lock()
		delete(g.active, id)
		<-g.slots
		g.mu.Unlock()
	}, nil
}

// Foreground checks wait for the current read-only cycle instead of reporting
// normal scheduler contention as a failure. Waiting never starts another probe.
func (g *ObservationGate) Wait(ctx context.Context, id string) (func(), error) {
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	for {
		release, err := g.Acquire(ctx, id, false)
		if err == nil {
			return release, nil
		}
		if err.Error() != "HOST_BUSY" && err.Error() != "CHECK_BUSY" {
			return nil, err
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-tick.C:
		}
	}
}
