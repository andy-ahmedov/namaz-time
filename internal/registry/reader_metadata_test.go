package registry

import (
	"context"
	"errors"
	"testing"
)

type metadataAssessmentStore struct {
	assessmentStore
	activeRecord RevisionRecord
	activeError  error
}

func (store metadataAssessmentStore) activeRevisionRecord(context.Context) (RevisionRecord, error) {
	return store.activeRecord, store.activeError
}

func TestNamedAssessmentUsesFreshMetadataAndRejectsChangedIdentity(t *testing.T) {
	record := RevisionRecord{
		ID: "metadata-test", SchemaVersion: RegistrySchemaVersion, CatalogRevisionID: "catalog-test",
		ContentSHA256: repeatHex("a"), CreatedAt: testNow(), CreatedBy: "actor-test", Reason: "synthetic test",
	}
	metadataFailure := errors.New("synthetic metadata read failure")
	for _, test := range []struct {
		name   string
		change func(*RevisionRecord)
		err    error
		state  RevisionState
		want   error
	}{
		{name: "same active identity", state: RevisionStateActive},
		{name: "other active revision", change: func(r *RevisionRecord) { r.ID = "other" }, state: RevisionStateStaged},
		{name: "no active revision", err: ErrRevisionUnavailable, state: RevisionStateStaged},
		{name: "metadata failure", err: metadataFailure, want: metadataFailure},
		{name: "changed hash", change: func(r *RevisionRecord) { r.ContentSHA256 = repeatHex("b") }, want: ErrRevisionInvalid},
		{name: "changed schema", change: func(r *RevisionRecord) { r.SchemaVersion++ }, want: ErrRevisionInvalid},
		{name: "changed catalog", change: func(r *RevisionRecord) { r.CatalogRevisionID += "-changed" }, want: ErrRevisionInvalid},
	} {
		t.Run(test.name, func(t *testing.T) {
			store := newFakeRevisionStore()
			store.revisions[record.ID] = storedFakeRevision{record: record, dataset: executableDataset()}
			active := record
			if test.change != nil {
				test.change(&active)
			}
			reader, err := NewActiveReader(metadataAssessmentStore{
				assessmentStore: assessmentStore{store}, activeRecord: active, activeError: test.err,
			})
			if err != nil {
				t.Fatal(err)
			}
			got, err := reader.AssessRevision(t.Context(), record.ID, ResolveRequest{
				CityID: testCityID, MosqueID: testMosqueID, Date: "2026-08-30",
			})
			if !errors.Is(err, test.want) || (err == nil && got.State != test.state) {
				t.Fatalf("assessment state=%s error=%v; want %s, %v", got.State, err, test.state, test.want)
			}
		})
	}
}
