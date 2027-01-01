package registry

import (
	"fmt"
	"testing"

	"github.com/andy-ahmedov/namaz-time/internal/domain"
)

// These counts model catalog size only. Every identity, alias, coordinate,
// authority and policy is synthetic; this is not a real geographic fixture.
// "dataset" rebuilds and validates using the current implementation on every
// call; "compiled" reuses New's result. Neither freezes a historical baseline.
// Bound benchmark workers explicitly, e.g. -cpu=2, to bound simultaneous
// full-dataset clones in the uncached path.
func BenchmarkFullCatalogAssessment(b *testing.B) {
	dataset := syntheticAssessmentCatalog(166_559, 204_641, 83)
	compiled, err := New(dataset)
	if err != nil {
		b.Fatal(err)
	}
	request := syntheticCatalogRequest(dataset)
	for _, implementation := range []struct {
		name   string
		assess func(ResolveRequest) (PolicyAssessment, error)
	}{
		{"dataset", func(request ResolveRequest) (PolicyAssessment, error) { return AssessDataset(dataset, request) }},
		{"compiled", compiled.Assess},
	} {
		b.Run(implementation.name+"/sequential", func(b *testing.B) {
			b.ReportAllocs()
			for b.Loop() {
				got, err := implementation.assess(request)
				if err != nil || got.Status != AssessmentResolved || got.City.ID != request.CityID {
					b.Fatalf("assessment = %s, %v", got.Status, err)
				}
			}
		})
		b.Run(implementation.name+"/parallel", func(b *testing.B) {
			b.ReportAllocs()
			b.RunParallel(func(pb *testing.PB) {
				for pb.Next() {
					got, err := implementation.assess(request)
					if err != nil || got.Status != AssessmentResolved || got.City.ID != request.CityID {
						b.Errorf("assessment = %s, %v", got.Status, err)
						return
					}
				}
			})
		})
	}
}

func syntheticAssessmentCatalog(cityCount, aliasCount, regionCount int) Dataset {
	if cityCount < 1 || regionCount < 1 || aliasCount < cityCount || aliasCount > cityCount*2 {
		panic("invalid synthetic catalog dimensions")
	}
	dataset := Dataset{
		Cities: make([]domain.City, cityCount), Regions: make([]domain.Region, regionCount),
	}
	for index := range dataset.Regions {
		dataset.Regions[index] = domain.Region{
			ID: fmt.Sprintf("synthetic-region-%03d", index), Name: fmt.Sprintf("Synthetic region %d", index),
			CountryCode: "ZZ", FederalSubjectCode: fmt.Sprintf("ZZ-S%03d", index),
		}
	}
	zones := []string{"Europe/Moscow", "Europe/Ulyanovsk", "Asia/Omsk", "Asia/Vladivostok"}
	for index := range dataset.Cities {
		aliases := []string{fmt.Sprintf("Synthetic alias %06d", index)}
		if index < aliasCount-cityCount {
			aliases = append(aliases, fmt.Sprintf("Synthetic alternate %06d", index))
		}
		dataset.Cities[index] = domain.City{
			ID: fmt.Sprintf("synthetic-city-%06d", index), Name: fmt.Sprintf("Synthetic city %06d", index),
			Aliases: aliases, CountryCode: "ZZ", RegionID: dataset.Regions[index%regionCount].ID,
			Timezone: zones[index%len(zones)], GeographicSource: "https://example.invalid/synthetic-catalog",
			GeographicSourceID: "synthetic-only", GeographicRevision: "synthetic-catalog-v1", GeographicLicense: "synthetic-test-only",
		}
	}
	city := dataset.Cities[len(dataset.Cities)-1]
	effective := domain.DateRange{From: "2026-01-01", To: "2026-12-31"}
	dataset.Scopes = []domain.GeographicScope{{ID: "synthetic-scope", Kind: domain.GeographicScopeCity, CityID: city.ID, RegionID: city.RegionID}}
	dataset.Authorities = []domain.PrayerAuthority{{ID: "synthetic-authority", Name: "Synthetic test authority", EvidenceLabel: "PROPOSAL"}}
	dataset.Sources = []domain.PrayerSource{{
		ID: "synthetic-source", Kind: domain.ProviderKindManualImport, GeographicScopeID: "synthetic-scope",
		AuthorityIDs: []string{"synthetic-authority"}, Status: domain.PrayerSourceApproved, FreshThrough: effective.To,
	}}
	dataset.TimeTables = []domain.TimeTable{{
		ID: "synthetic-timetable", SourceID: "synthetic-source", GeographicScopeID: "synthetic-scope",
		MosqueID: "synthetic-mosque", Timezone: city.Timezone, Effective: effective, PublishedSnapshotID: "synthetic-snapshot",
	}}
	dataset.Policies = []domain.PrayerPolicy{{
		ID: "synthetic-policy", Kind: domain.PrayerPolicyTimeTable, SourceID: "synthetic-source", GeographicScopeID: "synthetic-scope",
		AuthorityIDs: []string{"synthetic-authority"}, TimeTableID: "synthetic-timetable", MosqueIDs: []string{"synthetic-mosque"},
		Effective: effective, ApprovalID: "synthetic-approval",
	}}
	return dataset
}

func syntheticCatalogRequest(dataset Dataset) ResolveRequest {
	return ResolveRequest{CityID: dataset.Cities[len(dataset.Cities)-1].ID, MosqueID: "synthetic-mosque", Date: "2026-09-22"}
}
