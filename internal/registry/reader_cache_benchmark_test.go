package registry

import (
	"context"
	"errors"
	"testing"
	"time"
)

// CPU-only cache-hit evidence: metadata is supplied by an in-memory value.
// Includes cache locking, immutable revision/hash comparison and assessment;
// excludes SQL, transport, admission and API latency. The full catalog is the
// same entirely synthetic shape as BenchmarkFullCatalogAssessment.
func BenchmarkFullCatalogCachedAssessment(b *testing.B) {
	dataset := syntheticAssessmentCatalog(166_559, 204_641, 83)
	compiled, err := New(dataset)
	if err != nil {
		b.Fatal(err)
	}
	fingerprint, err := DatasetSHA256(dataset)
	if err != nil {
		b.Fatal(err)
	}
	record := RevisionRecord{
		ID: "synthetic-cache-benchmark", SchemaVersion: RegistrySchemaVersion,
		CatalogRevisionID: "synthetic-catalog-v1", ContentSHA256: fingerprint,
		CreatedAt: time.Date(2026, 9, 22, 0, 0, 0, 0, time.UTC),
		CreatedBy: "synthetic-benchmark", Reason: "synthetic performance fixture",
	}
	cache := &verifiedRegistryCache{}
	ctx := context.Background()
	_, err = cache.get(ctx, record, func(context.Context) (RevisionRecord, Registry, error) {
		return record, compiled, nil
	})
	if err != nil {
		b.Fatal(err)
	}
	unexpectedLoad := func(context.Context) (RevisionRecord, Registry, error) {
		return RevisionRecord{}, Registry{}, errors.New("warm benchmark unexpectedly loaded the catalog")
	}
	request := syntheticCatalogRequest(dataset)
	assess := func() (PolicyAssessment, error) {
		// Models freshly returned metadata without pretending to measure its I/O.
		freshRecord := record
		value, err := cache.get(ctx, freshRecord, unexpectedLoad)
		if err != nil {
			return PolicyAssessment{}, err
		}
		return value.Assess(request)
	}
	b.Run("sequential", func(b *testing.B) {
		b.ReportAllocs()
		for b.Loop() {
			got, err := assess()
			if err != nil || got.Status != AssessmentResolved || got.City.ID != request.CityID {
				b.Fatalf("cached assessment = %s, %v", got.Status, err)
			}
		}
	})
	b.Run("parallel", func(b *testing.B) {
		b.ReportAllocs()
		b.RunParallel(func(pb *testing.PB) {
			for pb.Next() {
				got, err := assess()
				if err != nil || got.Status != AssessmentResolved || got.City.ID != request.CityID {
					b.Errorf("cached assessment = %s, %v", got.Status, err)
					return
				}
			}
		})
	})
}
