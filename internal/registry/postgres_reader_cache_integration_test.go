//go:build integration

package registry_test

import (
	"context"
	"errors"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/andy-ahmedov/namaz-time/internal/devices"
	. "github.com/andy-ahmedov/namaz-time/internal/registry"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

func TestPostgresReaderCacheUsesFreshMetadataAcrossActivationAndRollback(t *testing.T) {
	f := newReaderCacheFixture(t)
	first := f.stage(t, "reader-cache-first", executableDataset())
	f.activate(t, first.ID, "activate first")
	initial := f.assess(t, "", RevisionStateActive, first.ID)
	if len(initial.Result.City.Aliases) == 0 {
		t.Fatal("fixture needs a returned mutable alias")
	}
	initial.Result.City.Aliases[0] = "caller mutation"
	initial.Result.Options[0].Policy.MosqueIDs[0] = "caller-mosque"
	initial.Result.Options[0].Source.AuthorityIDs[0] = "caller-authority"

	f.trace.reset()
	for range 3 {
		got := f.assess(t, "", RevisionStateActive, first.ID)
		if got.Result.City.Aliases[0] != "Ulyanovsk" || got.Result.Options[0].Policy.MosqueIDs[0] != testMosqueID ||
			got.Result.Options[0].Source.AuthorityIDs[0] != testAuthority {
			t.Fatal("caller mutations escaped into the cached registry")
		}
		if _, err := f.readService.AssessRevision(t.Context(), first.ID, cacheRequest()); err != nil {
			t.Fatal(err)
		}
		if got, err := f.reader.ActiveRevision(t.Context()); err != nil || got.ID != first.ID {
			t.Fatalf("reader metadata = %#v, %v", got, err)
		}
		if got, err := f.readService.ActiveRevision(t.Context()); err != nil || got.ID != first.ID {
			t.Fatalf("service metadata = %#v, %v", got, err)
		}
		if _, err := f.reader.Resolve(t.Context(), cacheRequest()); err != nil {
			t.Fatal(err)
		}
		if _, err := f.readService.Resolve(t.Context(), cacheRequest()); err != nil {
			t.Fatal(err)
		}
	}
	f.trace.assertMetadataOnly(t)

	secondDataset := executableDataset()
	secondDataset.Cities[0].Name = "Synthetic renamed locality"
	second := f.stage(t, "reader-cache-second", secondDataset)
	// A different PostgresRevisionStore changes the pointer. The read store has
	// no in-process invalidation callback from this writer.
	f.activate(t, second.ID, "activate second through another store")
	got := f.assess(t, "", RevisionStateActive, second.ID)
	if got.Result.City.Name != secondDataset.Cities[0].Name {
		t.Fatal("activation reused the previous revision's city data")
	}
	f.assess(t, first.ID, RevisionStateStaged, first.ID)
	if err := f.writer.Rollback(t.Context(), first.ID, "cache-test", "rollback through another store"); err != nil {
		t.Fatal(err)
	}
	f.trace.reset()
	f.assess(t, "", RevisionStateActive, first.ID)
	f.assess(t, second.ID, RevisionStateStaged, second.ID)
	f.trace.assertMetadataOnly(t)
}

func TestPostgresReaderCacheRetainsVerifiedContentButNeverAdmitsDatabaseDrift(t *testing.T) {
	f := newReaderCacheFixture(t)
	active := f.stage(t, "reader-cache-drift-active", executableDataset())
	f.activate(t, active.ID, "activate prior to drift")
	original := f.assess(t, "", RevisionStateActive, active.ID)
	staged := f.stage(t, "reader-cache-clean-staged", executableDataset())

	// The append-only database guards reject updates/deletes, but permit a
	// privileged late child INSERT. A warm read retains only the previously
	// hash-verified immutable object, never these unadmitted extra rows.
	insertLateAlias(t, f.pool, active.ID, "late-unadmitted-alias")
	f.trace.reset()
	after := f.assess(t, "", RevisionStateActive, active.ID)
	if !reflect.DeepEqual(original, after) {
		t.Fatal("warm read incorporated unadmitted PostgreSQL child data")
	}
	f.trace.assertMetadataOnly(t)
	if _, _, err := f.readStore.Load(t.Context(), active.ID); !errors.Is(err, ErrRevisionInvalid) {
		t.Fatalf("direct Load must revalidate drift: %v", err)
	}
	if err := f.readService.Activate(t.Context(), active.ID, "cache-test", "reject drifted warm revision"); !errors.Is(err, ErrRevisionInvalid) {
		t.Fatalf("activation must not reuse warmed admission: %v", err)
	}

	// The named staged revision is valid; loading the unrelated active dataset
	// merely to decide active/staged would incorrectly fail this assessment.
	f.trace.reset()
	f.assess(t, staged.ID, RevisionStateStaged, staged.ID)
	if f.trace.datasetQueriesFor(active.ID) != 0 {
		t.Fatal("named assessment loaded the unrelated corrupt active dataset")
	}
	// A new store has no cached copy; each cold attempt must reject the bad
	// fingerprint, and a failure must not create a usable cache entry.
	cold, err := NewActiveReader(NewPostgresRevisionStore(f.tracedPool))
	if err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if _, err := cold.AssessRevision(t.Context(), "", cacheRequest()); !errors.Is(err, ErrRevisionInvalid) {
			t.Fatalf("cold drifted assessment must fail closed: %v", err)
		}
	}
}

func TestPostgresReaderCacheDoesNotReuseApprovalOrSnapshotAdmission(t *testing.T) {
	f := newReaderCacheFixture(t)
	record := f.stage(t, "reader-cache-fresh-admission", executableDataset())
	f.activate(t, record.ID, "initial admitted activation")
	f.assess(t, "", RevisionStateActive, record.ID)
	var auditBefore int
	if err := f.pool.QueryRow(t.Context(), "SELECT count(*) FROM registry_audit_events").Scan(&auditBefore); err != nil {
		t.Fatal(err)
	}
	for _, reference := range []string{"approval", "snapshot"} {
		t.Run(reference, func(t *testing.T) {
			f.verifier.rejectApproval = reference == "approval"
			f.verifier.rejectSnapshot = reference == "snapshot"
			approvalBefore, snapshotBefore := f.verifier.approvals, f.verifier.snapshots
			if err := f.readService.Activate(t.Context(), record.ID, "cache-test", "reject changed "+reference); !errors.Is(err, ErrVerifiedReferenceMissing) {
				t.Fatalf("warm activation after %s rejection = %v", reference, err)
			}
			if err := f.readService.Rollback(t.Context(), record.ID, "cache-test", "reject rollback "+reference); !errors.Is(err, ErrVerifiedReferenceMissing) {
				t.Fatalf("warm rollback after %s rejection = %v", reference, err)
			}
			if f.verifier.approvals < approvalBefore+2 || (reference == "snapshot" && f.verifier.snapshots < snapshotBefore+2) {
				t.Fatal("activation or rollback skipped fresh reference verification")
			}
			var auditAfter int
			if err := f.pool.QueryRow(t.Context(), "SELECT count(*) FROM registry_audit_events").Scan(&auditAfter); err != nil || auditAfter != auditBefore {
				t.Fatalf("failed admission added audit entries: %d -> %d, %v", auditBefore, auditAfter, err)
			}
			f.assess(t, "", RevisionStateActive, record.ID)
		})
	}
}

func TestPostgresReaderCacheRejectsCorruptQualificationOnColdRead(t *testing.T) {
	f := newReaderCacheFixture(t)
	dataset := postgresQualifiedDataset(t)
	record := postgresTestRevision(t, "reader-cache-corrupt-proof", QualifiedRegistrySchemaVersion, dataset)
	if err := f.writer.Stage(t.Context(), record, dataset); err != nil {
		t.Fatal(err)
	}
	// A controlled corruption drill in this test's newly created schema. Restore
	// the one disabled append-only trigger inside the same atomic transaction.
	tx, err := f.pool.Begin(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(context.Background())
	for _, statement := range []string{
		"ALTER TABLE registry_source_qualifications DISABLE TRIGGER registry_source_qualifications_append_only_row",
		`UPDATE registry_source_qualifications SET proof_json = jsonb_set(proof_json, '{evidence,0,claim}', '"changed without qualification fingerprint"'::jsonb)`,
		"ALTER TABLE registry_source_qualifications ENABLE TRIGGER registry_source_qualifications_append_only_row",
	} {
		if _, err := tx.Exec(t.Context(), statement); err != nil {
			t.Fatal(err)
		}
	}
	if err := tx.Commit(t.Context()); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if _, err := f.reader.AssessRevision(t.Context(), record.ID, cacheRequest()); !errors.Is(err, ErrRevisionInvalid) {
			t.Fatalf("corrupt qualified cold read = %v", err)
		}
	}
}

type readerCacheFixture struct {
	pool, tracedPool *pgxpool.Pool
	readStore        *PostgresRevisionStore
	reader           *ActiveReader
	writer           *PersistentService
	readService      *PersistentService
	verifier         *cacheAdmissionVerifier
	trace            *registryCacheQueryTrace
}

func newReaderCacheFixture(t *testing.T) *readerCacheFixture {
	t.Helper()
	pool := isolatedQualifiedRegistryPool(t)
	if err := devices.NewPostgresPairingRepository(pool).MigrateUp(t.Context()); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(t.Context(), `INSERT INTO mosques (id, name, timezone_id, status, created_at, updated_at)
		VALUES ($1, 'Synthetic cache test mosque', 'Europe/Ulyanovsk', 'active', $2, $2)`, testMosqueID, testNow()); err != nil {
		t.Fatal(err)
	}
	trace := &registryCacheQueryTrace{}
	config := pool.Config()
	config.ConnConfig.Tracer = trace
	tracedPool, err := pgxpool.NewWithConfig(t.Context(), config)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(tracedPool.Close)
	store := NewPostgresRevisionStore(tracedPool)
	reader, err := NewActiveReader(store)
	if err != nil {
		t.Fatal(err)
	}
	verifier := &cacheAdmissionVerifier{}
	service := func(store *PostgresRevisionStore) *PersistentService {
		result, err := NewPersistentService(PersistentServiceConfig{
			Store: store, ApprovalVerifier: verifier, SnapshotVerifier: verifier, Now: testNow,
		})
		if err != nil {
			t.Fatal(err)
		}
		return result
	}
	return &readerCacheFixture{
		pool: pool, tracedPool: tracedPool, readStore: store, reader: reader,
		writer: service(NewPostgresRevisionStore(pool)), readService: service(store), verifier: verifier, trace: trace,
	}
}

func (f *readerCacheFixture) stage(t *testing.T, id string, dataset Dataset) RevisionRecord {
	t.Helper()
	record := postgresTestRevision(t, id, RegistrySchemaVersion, dataset)
	if err := f.writer.Stage(t.Context(), record, dataset); err != nil {
		t.Fatal(err)
	}
	return record
}

func (f *readerCacheFixture) activate(t *testing.T, id, reason string) {
	t.Helper()
	if err := f.writer.Activate(t.Context(), id, "cache-test", reason); err != nil {
		t.Fatal(err)
	}
}

func (f *readerCacheFixture) assess(t *testing.T, requested string, state RevisionState, expected string) RevisionPolicyAssessment {
	t.Helper()
	got, err := f.reader.AssessRevision(t.Context(), requested, cacheRequest())
	if err != nil || got.State != state || got.Revision.ID != expected || got.Result.Status != AssessmentResolved {
		t.Fatalf("assessment revision=%s state=%s status=%s error=%v; want %s/%s/resolved", got.Revision.ID, got.State, got.Result.Status, err, expected, state)
	}
	return got
}

func cacheRequest() ResolveRequest {
	return ResolveRequest{CityID: testCityID, MosqueID: testMosqueID, Date: "2026-08-30"}
}

func insertLateAlias(t *testing.T, pool *pgxpool.Pool, revisionID, alias string) {
	t.Helper()
	if _, err := pool.Exec(t.Context(), `INSERT INTO registry_city_aliases (revision_id, city_id, alias, normalized_alias)
		VALUES ($1, $2, $3, $3)`, revisionID, testCityID, alias); err != nil {
		t.Fatal(err)
	}
}

type cacheAdmissionVerifier struct {
	rejectApproval, rejectSnapshot bool
	approvals, snapshots           int
}

func (v *cacheAdmissionVerifier) VerifyApproval(ctx context.Context, id string) (VerifiedApproval, error) {
	v.approvals++
	if err := ctx.Err(); err != nil {
		return VerifiedApproval{}, err
	}
	if v.rejectApproval || id != testApprovalID {
		return VerifiedApproval{}, ErrVerifiedReferenceMissing
	}
	return VerifiedApproval{ID: id, MosqueID: testMosqueID, EvidenceSHA256: repeatHex("a"), VerifiedAt: testNow()}, nil
}

func (v *cacheAdmissionVerifier) VerifySnapshot(ctx context.Context, id string) (VerifiedSnapshot, error) {
	v.snapshots++
	if err := ctx.Err(); err != nil {
		return VerifiedSnapshot{}, err
	}
	if v.rejectSnapshot || id != testSnapshotID {
		return VerifiedSnapshot{}, ErrVerifiedReferenceMissing
	}
	return VerifiedSnapshot{ID: id, MosqueID: testMosqueID, Timezone: "Europe/Ulyanovsk", Effective: executableDataset().TimeTables[0].Effective,
		PayloadSHA256: repeatHex("b"), SigningKeyID: "synthetic-test-key", VerifiedAt: testNow()}, nil
}

type registryCacheQuery struct {
	sql  string
	args []any
}

type registryCacheQueryTrace struct {
	mu      sync.Mutex
	queries []registryCacheQuery
}

func (trace *registryCacheQueryTrace) TraceQueryStart(ctx context.Context, _ *pgx.Conn, data pgx.TraceQueryStartData) context.Context {
	trace.mu.Lock()
	defer trace.mu.Unlock()
	trace.queries = append(trace.queries, registryCacheQuery{sql: strings.ToLower(data.SQL), args: append([]any(nil), data.Args...)})
	return ctx
}

func (*registryCacheQueryTrace) TraceQueryEnd(context.Context, *pgx.Conn, pgx.TraceQueryEndData) {}

func (trace *registryCacheQueryTrace) reset() {
	trace.mu.Lock()
	defer trace.mu.Unlock()
	trace.queries = nil
}

func (trace *registryCacheQueryTrace) assertMetadataOnly(t *testing.T) {
	t.Helper()
	trace.mu.Lock()
	defer trace.mu.Unlock()
	metadata := 0
	for _, query := range trace.queries {
		if isRegistryDatasetQuery(query.sql) {
			t.Fatalf("warm lookup reloaded registry child data: %s", query.sql)
		}
		if strings.Contains(query.sql, "registry_revisions") || strings.Contains(query.sql, "registry_active_revision") {
			metadata++
		}
	}
	if metadata == 0 {
		t.Fatal("cached request skipped fresh PostgreSQL revision metadata")
	}
}

func (trace *registryCacheQueryTrace) datasetQueriesFor(revisionID string) int {
	trace.mu.Lock()
	defer trace.mu.Unlock()
	count := 0
	for _, query := range trace.queries {
		if !isRegistryDatasetQuery(query.sql) {
			continue
		}
		for _, arg := range query.args {
			if value, ok := arg.(string); ok && value == revisionID {
				count++
				break
			}
		}
	}
	return count
}

func isRegistryDatasetQuery(sql string) bool {
	for _, table := range []string{
		"registry_regions", "registry_cities", "registry_city_aliases", "registry_scopes", "registry_authorities",
		"registry_sources", "registry_source_authorities", "registry_source_qualifications", "registry_policies",
		"registry_policy_authorities", "registry_policy_mosques", "registry_calculation_profiles", "registry_timetables",
		"registry_source_overrides", "registry_source_override_fields", "registry_timetable_overrides",
	} {
		if strings.Contains(sql, table) {
			return true
		}
	}
	return false
}

// Keep deadline support exercised by the same public read path on a warm hit.
func TestPostgresReaderCacheHonorsCanceledWarmRequests(t *testing.T) {
	f := newReaderCacheFixture(t)
	record := f.stage(t, "reader-cache-canceled", executableDataset())
	f.activate(t, record.ID, "activate cancellation fixture")
	f.assess(t, "", RevisionStateActive, record.ID)
	ctx, cancel := context.WithDeadline(t.Context(), time.Now().Add(-time.Second))
	defer cancel()
	if _, err := f.reader.AssessRevision(ctx, "", cacheRequest()); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("canceled warmed reader returned cache success: %v", err)
	}
}
