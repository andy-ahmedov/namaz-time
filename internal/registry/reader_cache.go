package registry

import (
	"context"
	"fmt"
	"sync"
	"time"
)

// Only immutable, fully verified contents are retained. Active pointers,
// assessments and executable-reference admission are never cached. Two entries
// allow active/previous reuse without retaining every staged national catalog.
const readerRegistryCacheEntries = 2

type cachedRegistry struct {
	record RevisionRecord
	value  Registry
}

type verifiedRegistryCache struct {
	mu      sync.Mutex
	entries []cachedRegistry // Most recently used first.
	once    sync.Once
	loading chan struct{}
}

func (cache *verifiedRegistryCache) get(
	ctx context.Context,
	record RevisionRecord,
	load func(context.Context) (RevisionRecord, Registry, error),
) (Registry, error) {
	if err := ctx.Err(); err != nil {
		return Registry{}, err
	}
	if value, ok := cache.lookup(record); ok {
		return value, nil
	}
	cache.once.Do(func() { cache.loading = make(chan struct{}, 1) })
	// Bound cold loads across different revisions as well as identical ones.
	// Hits never wait for SQL/validation; cancelled waiters leave immediately.
	select {
	case cache.loading <- struct{}{}:
		defer func() { <-cache.loading }()
	case <-ctx.Done():
		return Registry{}, ctx.Err()
	}
	if err := ctx.Err(); err != nil {
		return Registry{}, err
	}
	if value, ok := cache.lookup(record); ok {
		return value, nil
	}
	loaded, value, err := load(ctx)
	if err != nil {
		return Registry{}, err
	}
	if !sameRevisionRecord(record, loaded) {
		return Registry{}, fmt.Errorf("%w: registry metadata changed during read", ErrRevisionInvalid)
	}
	if err := ctx.Err(); err != nil {
		return Registry{}, err
	}
	cache.mu.Lock()
	defer cache.mu.Unlock()
	cache.entries = append([]cachedRegistry{{record: record, value: value}}, cache.entries...)
	if len(cache.entries) > readerRegistryCacheEntries {
		cache.entries[readerRegistryCacheEntries] = cachedRegistry{}
		cache.entries = cache.entries[:readerRegistryCacheEntries]
	}
	return value, nil
}

func (cache *verifiedRegistryCache) lookup(record RevisionRecord) (Registry, bool) {
	cache.mu.Lock()
	defer cache.mu.Unlock()
	for index, entry := range cache.entries {
		if entry.record.ID != record.ID || entry.record.ContentSHA256 != record.ContentSHA256 {
			continue
		}
		// Schema/catalog and other immutable metadata must also still agree.
		if !sameRevisionRecord(entry.record, record) {
			return Registry{}, false
		}
		copy(cache.entries[1:index+1], cache.entries[:index])
		cache.entries[0] = entry
		return entry.value, true
	}
	return Registry{}, false
}

func sameRevisionRecord(left, right RevisionRecord) bool {
	if !left.CreatedAt.Equal(right.CreatedAt) {
		return false
	}
	left.CreatedAt, right.CreatedAt = time.Time{}, time.Time{}
	return left == right
}

// Stores without the PostgreSQL optimized path retain their existing full-load
// validation behavior. Admission code deliberately continues using Load/Active.
func readRegistry(ctx context.Context, store RevisionStore, revisionID string) (RevisionRecord, Registry, error) {
	if reader, ok := store.(interface {
		readRegistry(context.Context, string) (RevisionRecord, Registry, error)
	}); ok {
		return reader.readRegistry(ctx, revisionID)
	}
	var record RevisionRecord
	var dataset Dataset
	var err error
	if revisionID == "" {
		record, dataset, err = store.Active(ctx)
	} else {
		record, dataset, err = store.Load(ctx, revisionID)
	}
	if err != nil {
		return RevisionRecord{}, Registry{}, err
	}
	value, err := New(dataset)
	if err != nil {
		return RevisionRecord{}, Registry{}, fmt.Errorf("read registry: %w", err)
	}
	return record, value, nil
}

func activeRevisionRecord(ctx context.Context, store RevisionStore) (RevisionRecord, error) {
	if reader, ok := store.(interface {
		activeRevisionRecord(context.Context) (RevisionRecord, error)
	}); ok {
		return reader.activeRevisionRecord(ctx)
	}
	record, _, err := store.Active(ctx)
	return record, err
}
