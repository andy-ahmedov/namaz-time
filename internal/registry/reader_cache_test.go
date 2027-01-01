package registry

import (
	"context"
	"errors"
	"fmt"
	"reflect"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestVerifiedRegistryCacheCoalescesConcurrentSameRevisionLoads(t *testing.T) {
	var cache verifiedRegistryCache
	record, value := registryCacheFixture(t, "revision-shared", "a", "Shared city")
	var calls atomic.Int32
	entered := make(chan struct{})
	release := make(chan struct{})
	t.Cleanup(func() { registryCacheRelease(release) })
	load := func(context.Context) (RevisionRecord, Registry, error) {
		if calls.Add(1) == 1 {
			close(entered)
		}
		<-release
		return record, value, nil
	}
	const readers = 24
	results := make(chan error, readers)
	go func() {
		_, err := cache.get(t.Context(), record, load)
		results <- err
	}()
	registryCacheAwait(t, entered)
	waiting := make(chan struct{}, readers-1)
	for range readers - 1 {
		go func() {
			ctx := &registryCacheObservedContext{Context: t.Context(), observed: waiting}
			got, err := cache.get(ctx, record, load)
			if err == nil && got.SearchCities("Shared city")[0].Name != "Shared city" {
				err = errors.New("wrong cached registry")
			}
			results <- err
		}()
	}
	for range readers - 1 {
		registryCacheAwait(t, waiting)
	}
	close(release)
	for range readers {
		if err := registryCacheResult(t, results); err != nil {
			t.Fatal(err)
		}
	}
	if got := calls.Load(); got != 1 {
		t.Fatalf("successful cold loads = %d, want exactly one", got)
	}
}

func TestVerifiedRegistryCacheBoundsColdLoadsAcrossDifferentRevisions(t *testing.T) {
	var cache verifiedRegistryCache
	ownerRecord, ownerValue := registryCacheFixture(t, "revision-owner", "a", "Owner city")
	entered := make(chan struct{})
	release := make(chan struct{})
	t.Cleanup(func() { registryCacheRelease(release) })
	var active, maximum atomic.Int32
	beginLoad := func() {
		current := active.Add(1)
		for old := maximum.Load(); current > old && !maximum.CompareAndSwap(old, current); old = maximum.Load() {
		}
	}
	ownerResult := make(chan error, 1)
	go func() {
		_, err := cache.get(t.Context(), ownerRecord, func(context.Context) (RevisionRecord, Registry, error) {
			beginLoad()
			defer active.Add(-1)
			close(entered)
			<-release
			return ownerRecord, ownerValue, nil
		})
		ownerResult <- err
	}()
	registryCacheAwait(t, entered)
	const readers = 8
	waiting := make(chan struct{}, readers)
	results := make(chan error, readers)
	var waiterLoads atomic.Int32
	var cancelWaiters []context.CancelFunc
	for index := range readers {
		record, value := registryCacheFixture(t, fmt.Sprintf("revision-waiter-%d", index), "b", fmt.Sprintf("City %d", index))
		base, cancel := context.WithCancel(t.Context())
		cancelWaiters = append(cancelWaiters, cancel)
		t.Cleanup(cancel)
		go func() {
			ctx := &registryCacheObservedContext{Context: base, observed: waiting}
			_, err := cache.get(ctx, record, func(ctx context.Context) (RevisionRecord, Registry, error) {
				waiterLoads.Add(1)
				beginLoad()
				defer active.Add(-1)
				<-ctx.Done()
				return record, value, ctx.Err()
			})
			results <- err
		}()
	}
	for range readers {
		registryCacheAwait(t, waiting)
	}
	for _, cancel := range cancelWaiters {
		cancel()
	}
	for range readers {
		if err := registryCacheResult(t, results); !errors.Is(err, context.Canceled) {
			t.Fatalf("blocked unrelated reader error = %v, want cancellation", err)
		}
	}
	if got := waiterLoads.Load(); got != 0 {
		t.Fatalf("unrelated cold loads started while owner blocked = %d", got)
	}
	close(release)
	if err := registryCacheResult(t, ownerResult); err != nil {
		t.Fatal(err)
	}
	if got := maximum.Load(); got != 1 {
		t.Fatalf("maximum concurrent cold loads = %d, want one", got)
	}
	// Cancelled waiters must not consume the load slot permanently.
	retryRecord, retryValue := registryCacheFixture(t, "revision-after-cancellation", "c", "Retry city")
	if _, err := cache.get(t.Context(), retryRecord, func(context.Context) (RevisionRecord, Registry, error) {
		return retryRecord, retryValue, nil
	}); err != nil {
		t.Fatal(err)
	}
}

func TestVerifiedRegistryCacheHotHitReturnsWhileUnrelatedColdLoadIsBlocked(t *testing.T) {
	var cache verifiedRegistryCache
	hotRecord, hotValue := registryCacheFixture(t, "revision-hot", "a", "Hot city")
	if _, err := cache.get(t.Context(), hotRecord, func(context.Context) (RevisionRecord, Registry, error) {
		return hotRecord, hotValue, nil
	}); err != nil {
		t.Fatal(err)
	}
	coldRecord, coldValue := registryCacheFixture(t, "revision-cold", "b", "Cold city")
	entered, release := make(chan struct{}), make(chan struct{})
	t.Cleanup(func() { registryCacheRelease(release) })
	result := make(chan error, 1)
	go func() {
		_, err := cache.get(t.Context(), coldRecord, func(context.Context) (RevisionRecord, Registry, error) {
			close(entered)
			<-release
			return coldRecord, coldValue, nil
		})
		result <- err
	}()
	registryCacheAwait(t, entered)
	ctx, cancel := context.WithTimeout(t.Context(), time.Second)
	defer cancel()
	got, err := cache.get(ctx, hotRecord, func(context.Context) (RevisionRecord, Registry, error) {
		return RevisionRecord{}, Registry{}, errors.New("hot entry unexpectedly reloaded")
	})
	if err != nil || len(got.SearchCities("Hot city")) != 1 {
		t.Fatalf("hot read behind unrelated load = %#v, %v", got, err)
	}
	close(release)
	if err := registryCacheResult(t, result); err != nil {
		t.Fatal(err)
	}
}

func TestVerifiedRegistryCacheWaiterCancellationDoesNotCancelOwner(t *testing.T) {
	var cache verifiedRegistryCache
	record, value := registryCacheFixture(t, "revision-independent-contexts", "a", "Shared city")
	ownerContext, cancelOwner := context.WithCancel(t.Context())
	defer cancelOwner()
	entered, release := make(chan struct{}), make(chan struct{})
	t.Cleanup(func() { registryCacheRelease(release) })
	ownerResult := make(chan error, 1)
	go func() {
		_, err := cache.get(ownerContext, record, func(ctx context.Context) (RevisionRecord, Registry, error) {
			close(entered)
			select {
			case <-release:
				return record, value, nil
			case <-ctx.Done():
				return RevisionRecord{}, Registry{}, ctx.Err()
			}
		})
		ownerResult <- err
	}()
	registryCacheAwait(t, entered)
	waiterContext, cancelWaiter := context.WithCancel(t.Context())
	waiting := make(chan struct{}, 1)
	waiterResult := make(chan error, 1)
	go func() {
		_, err := cache.get(&registryCacheObservedContext{Context: waiterContext, observed: waiting}, record,
			func(context.Context) (RevisionRecord, Registry, error) {
				return RevisionRecord{}, Registry{}, errors.New("cancelled waiter should not load")
			})
		waiterResult <- err
	}()
	registryCacheAwait(t, waiting)
	cancelWaiter()
	if err := registryCacheResult(t, waiterResult); !errors.Is(err, context.Canceled) {
		t.Fatalf("waiter cancellation = %v", err)
	}
	if err := ownerContext.Err(); err != nil {
		t.Fatalf("waiter cancelled owner's independent context: %v", err)
	}
	close(release)
	if err := registryCacheResult(t, ownerResult); err != nil {
		t.Fatal(err)
	}
	if _, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
		return RevisionRecord{}, Registry{}, errors.New("successful owner was not cached")
	}); err != nil {
		t.Fatal(err)
	}
}

func TestVerifiedRegistryCacheFailedOrCancelledOwnerAllowsWaitingReaderToRetry(t *testing.T) {
	loadFailure := errors.New("controlled loader failure")
	for _, scenario := range []string{"failure", "cancellation", "cancelled successful loader"} {
		t.Run(scenario, func(t *testing.T) {
			var cache verifiedRegistryCache
			record, value := registryCacheFixture(t, "revision-retry", "a", "Retry city")
			ownerContext, cancelOwner := context.WithCancel(t.Context())
			defer cancelOwner()
			entered, release := make(chan struct{}), make(chan struct{})
			t.Cleanup(func() { registryCacheRelease(release) })
			ownerResult := make(chan error, 1)
			go func() {
				_, err := cache.get(ownerContext, record, func(ctx context.Context) (RevisionRecord, Registry, error) {
					close(entered)
					<-release
					switch scenario {
					case "failure":
						return RevisionRecord{}, Registry{}, loadFailure
					case "cancellation":
						return RevisionRecord{}, Registry{}, ctx.Err()
					default:
						return record, value, nil
					}
				})
				ownerResult <- err
			}()
			registryCacheAwait(t, entered)
			waiting := make(chan struct{}, 1)
			waiterResult := make(chan error, 1)
			var retries atomic.Int32
			go func() {
				_, err := cache.get(&registryCacheObservedContext{Context: t.Context(), observed: waiting}, record,
					func(context.Context) (RevisionRecord, Registry, error) {
						retries.Add(1)
						return record, value, nil
					})
				waiterResult <- err
			}()
			registryCacheAwait(t, waiting)
			wantError := loadFailure
			if scenario != "failure" {
				cancelOwner()
				wantError = context.Canceled
			}
			close(release)
			if err := registryCacheResult(t, ownerResult); !errors.Is(err, wantError) {
				t.Fatalf("owner error = %v, want %v", err, wantError)
			}
			if err := registryCacheResult(t, waiterResult); err != nil {
				t.Fatalf("waiting reader could not retry: %v", err)
			}
			if retries.Load() != 1 {
				t.Fatal("failed or cancelled load was cached")
			}
			if _, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
				return RevisionRecord{}, Registry{}, errors.New("successful retry was not cached")
			}); err != nil {
				t.Fatal(err)
			}
		})
	}
}

func TestVerifiedRegistryCacheRejectsAndDoesNotCacheChangedLoadedMetadata(t *testing.T) {
	for name, mutate := range registryCacheRecordMutations() {
		t.Run(name, func(t *testing.T) {
			var cache verifiedRegistryCache
			record, value := registryCacheFixture(t, "revision-metadata", "a", "Metadata city")
			changed := record
			mutate(&changed)
			if _, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
				return changed, value, nil
			}); !errors.Is(err, ErrRevisionInvalid) {
				t.Fatalf("mismatched %s error = %v", name, err)
			}
			loads := 0
			if _, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
				loads++
				return record, value, nil
			}); err != nil || loads != 1 {
				t.Fatalf("retry after invalid metadata: loads=%d error=%v", loads, err)
			}
		})
	}
}

func TestVerifiedRegistryCacheKeysIncludeIDHashAndImmutableMetadata(t *testing.T) {
	for name, mutate := range registryCacheRecordMutations() {
		t.Run(name, func(t *testing.T) {
			var cache verifiedRegistryCache
			record, oldValue := registryCacheFixture(t, "revision-key", "a", "Old city")
			_, newValue := registryCacheFixture(t, "revision-other", "b", "New city")
			if _, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
				return record, oldValue, nil
			}); err != nil {
				t.Fatal(err)
			}
			changed := record
			mutate(&changed)
			loads := 0
			got, err := cache.get(t.Context(), changed, func(context.Context) (RevisionRecord, Registry, error) {
				loads++
				return changed, newValue, nil
			})
			if err != nil || loads != 1 || len(got.SearchCities("New city")) != 1 || len(got.SearchCities("Old city")) != 0 {
				t.Fatalf("changed %s reused stale contents: loads=%d error=%v", name, loads, err)
			}
		})
	}
}

func TestVerifiedRegistryCacheMetadataComparesCreationInstantsNotTimeLocations(t *testing.T) {
	var cache verifiedRegistryCache
	record, value := registryCacheFixture(t, "revision-time", "a", "Time city")
	loaded := record
	loaded.CreatedAt = loaded.CreatedAt.In(time.FixedZone("equivalent-zone", 3*60*60))
	loads := 0
	load := func(context.Context) (RevisionRecord, Registry, error) {
		loads++
		return loaded, value, nil
	}
	if _, err := cache.get(t.Context(), record, load); err != nil {
		t.Fatal(err)
	}
	if _, err := cache.get(t.Context(), loaded, load); err != nil || loads != 1 {
		t.Fatalf("same instant with different location was not cached: loads=%d error=%v", loads, err)
	}
}

func TestVerifiedRegistryCacheRetainsOnlyTwoMostRecentlyUsedRevisions(t *testing.T) {
	var cache verifiedRegistryCache
	loads := make(map[string]int)
	read := func(id string) {
		t.Helper()
		record, value := registryCacheFixture(t, id, "a", id)
		got, err := cache.get(t.Context(), record, func(context.Context) (RevisionRecord, Registry, error) {
			loads[id]++
			return record, value, nil
		})
		if err != nil || len(got.SearchCities(id)) != 1 {
			t.Fatalf("read %s: %v", id, err)
		}
	}
	read("revision-a")
	read("revision-b")
	read("revision-a") // Refresh A so B is the least recently used entry.
	read("revision-c")
	read("revision-a")
	read("revision-b")
	want := map[string]int{"revision-a": 1, "revision-b": 2, "revision-c": 1}
	if !reflect.DeepEqual(loads, want) {
		t.Fatalf("load counts after LRU eviction = %#v, want %#v", loads, want)
	}
}

func TestVerifiedRegistryCacheCancelledContextCannotReturnCachedOrColdValues(t *testing.T) {
	var cache verifiedRegistryCache
	record, value := registryCacheFixture(t, "revision-context", "a", "Context city")
	type contextKey struct{}
	ctx := context.WithValue(t.Context(), contextKey{}, "request-context")
	if _, err := cache.get(ctx, record, func(received context.Context) (RevisionRecord, Registry, error) {
		if received != ctx || received.Value(contextKey{}) != "request-context" {
			return RevisionRecord{}, Registry{}, errors.New("loader lost request context")
		}
		return record, value, nil
	}); err != nil {
		t.Fatal(err)
	}
	cancelled, cancel := context.WithCancel(t.Context())
	cancel()
	for _, id := range []string{record.ID, "revision-not-cached"} {
		requested := record
		requested.ID = id
		if _, err := cache.get(cancelled, requested, func(context.Context) (RevisionRecord, Registry, error) {
			t.Error("already-cancelled context started a load")
			return requested, value, nil
		}); !errors.Is(err, context.Canceled) {
			t.Fatalf("cancelled read %s = %v", id, err)
		}
	}
}

func TestVerifiedRegistryCacheReadResultsCannotMutateCachedRegistry(t *testing.T) {
	var cache verifiedRegistryCache
	dataset := executableDataset()
	addApprovedOverride(&dataset, testApprovalID)
	value, err := New(dataset)
	if err != nil {
		t.Fatal(err)
	}
	record, _ := registryCacheFixture(t, "revision-owned", "a", "Unused fixture city")
	request := ResolveRequest{CityID: testCityID, MosqueID: testMosqueID, Date: "2026-08-30"}
	expected, err := value.Resolve(request)
	if err != nil {
		t.Fatal(err)
	}
	load := func(context.Context) (RevisionRecord, Registry, error) { return record, value, nil }
	if _, err := cache.get(t.Context(), record, load); err != nil {
		t.Fatal(err)
	}
	// Constructor ownership is necessary once one verified registry is shared.
	dataset.Cities[0].Aliases[0] = "Changed constructor alias"
	dataset.Sources[0].AuthorityIDs[0] = "changed-constructor-authority"
	dataset.Policies[0].AuthorityIDs[0] = "changed-constructor-policy-authority"
	dataset.Policies[0].MosqueIDs[0] = "changed-constructor-mosque"
	dataset.TimeTables[0].SourceOverrideIDs[0] = "changed-constructor-override"
	dataset.SourceOverrides[0].AppliedFields[0] = "changed-constructor-field"
	results := make(chan error, 16)
	for range 16 {
		go func() {
			for range 8 {
				cached, err := cache.get(t.Context(), record, load)
				if err != nil {
					results <- err
					return
				}
				resolved, err := cached.Resolve(request)
				if err != nil || !reflect.DeepEqual(resolved, expected) {
					results <- fmt.Errorf("cached resolution changed: %v", err)
					return
				}
				resolved.City.Aliases[0] = "Changed response alias"
				resolved.Authorities[0].Name = "Changed response authority"
				resolved.Source.AuthorityIDs[0] = "changed-response-source-authority"
				resolved.Policy.AuthorityIDs[0] = "changed-response-policy-authority"
				resolved.Policy.MosqueIDs[0] = "changed-response-mosque"
				resolved.TimeTable.SourceOverrideIDs[0] = "changed-response-override"
				resolved.SourceOverrides[0].AppliedFields[0] = "changed-response-field"
				cities := cached.SearchCities("Ульяновск")
				cities[0].Name, cities[0].Aliases[0] = "Changed search name", "Changed search alias"
			}
			results <- nil
		}()
	}
	for range 16 {
		if err := registryCacheResult(t, results); err != nil {
			t.Fatal(err)
		}
	}
	cached, err := cache.get(t.Context(), record, load)
	if err != nil {
		t.Fatal(err)
	}
	actual, err := cached.Resolve(request)
	if err != nil || !reflect.DeepEqual(actual, expected) {
		t.Fatalf("caller changed cached registry: got %#v, error %v", actual, err)
	}
}

func TestVerifiedRegistryCacheQualificationResponsesOwnTheirNestedEvidence(t *testing.T) {
	var cache verifiedRegistryCache
	dataset := qualifiedDataset(t)
	value, err := New(dataset)
	if err != nil {
		t.Fatal(err)
	}
	record, _ := registryCacheFixture(t, "revision-qualified-owned", "a", "Unused fixture city")
	request := ResolveRequest{CityID: testCityID, MosqueID: testMosqueID, Date: "2026-08-30"}
	expected, err := value.Assess(request)
	if err != nil || len(expected.Options) != 1 || expected.Options[0].Qualification == nil {
		t.Fatalf("qualified fixture assessment: %#v, %v", expected, err)
	}
	dataset.Qualifications[0].Evidence[0].Claim = "Changed constructor evidence"
	dataset.Qualifications[0].Comparisons[0].Day.Fajr = "04:01"
	load := func(context.Context) (RevisionRecord, Registry, error) { return record, value, nil }
	for range 2 {
		cached, err := cache.get(t.Context(), record, load)
		if err != nil {
			t.Fatal(err)
		}
		assessment, err := cached.Assess(request)
		if err != nil || !reflect.DeepEqual(assessment, expected) {
			t.Fatalf("caller changed qualification: %#v, %v", assessment, err)
		}
		assessment.Options[0].Qualification.Evidence[0].Claim = "Changed returned evidence"
		assessment.Options[0].Qualification.Comparisons[0].Day.Fajr = "04:02"
	}
}

func registryCacheRecordMutations() map[string]func(*RevisionRecord) {
	return map[string]func(*RevisionRecord){
		"revision ID":      func(r *RevisionRecord) { r.ID = "changed-revision" },
		"content hash":     func(r *RevisionRecord) { r.ContentSHA256 = repeatHex("b") },
		"schema version":   func(r *RevisionRecord) { r.SchemaVersion++ },
		"parent revision":  func(r *RevisionRecord) { r.ParentRevisionID = "changed-parent" },
		"catalog revision": func(r *RevisionRecord) { r.CatalogRevisionID = "changed-catalog" },
		"creation instant": func(r *RevisionRecord) { r.CreatedAt = r.CreatedAt.Add(time.Nanosecond) },
		"creator":          func(r *RevisionRecord) { r.CreatedBy = "changed-actor" },
		"reason":           func(r *RevisionRecord) { r.Reason = "changed reason" },
	}
}

func registryCacheFixture(t *testing.T, id, hash, cityName string) (RevisionRecord, Registry) {
	t.Helper()
	dataset := executableDataset()
	dataset.Cities[0].Name = cityName
	value, err := New(dataset)
	if err != nil {
		t.Fatal(err)
	}
	return RevisionRecord{
		ID: id, SchemaVersion: RegistrySchemaVersion, CatalogRevisionID: "catalog-cache-test",
		ContentSHA256: repeatHex(hash), CreatedAt: testNow(), CreatedBy: "actor-cache-test", Reason: "Synthetic cache fixture",
	}, value
}

// Observe that the caller has reached a cancellation-aware blocking operation;
// the tests then cancel or release it without scheduler sleeps.
type registryCacheObservedContext struct {
	context.Context
	observed chan<- struct{}
	once     sync.Once
}

func (ctx *registryCacheObservedContext) Done() <-chan struct{} {
	ctx.once.Do(func() { ctx.observed <- struct{}{} })
	return ctx.Context.Done()
}

func registryCacheAwait(t *testing.T, channel <-chan struct{}) {
	t.Helper()
	select {
	case <-channel:
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for controlled cache operation")
	}
}

func registryCacheResult(t *testing.T, results <-chan error) error {
	t.Helper()
	select {
	case err := <-results:
		return err
	case <-time.After(5 * time.Second):
		t.Fatal("cache operation did not finish")
		return errors.New("unreachable timeout")
	}
}

func registryCacheRelease(channel chan struct{}) {
	select {
	case <-channel:
	default:
		close(channel)
	}
}
