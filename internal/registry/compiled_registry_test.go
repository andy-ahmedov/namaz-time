package registry

import (
	"errors"
	"fmt"
	"reflect"
	"sync"
	"testing"

	"github.com/andy-ahmedov/namaz-time/internal/domain"
)

func TestCompiledAssessmentOwnsCityAndRegionIdentitiesAndReturnedAliases(t *testing.T) {
	dataset := syntheticAssessmentCatalog(9, 12, 3)
	wantCities := make([]domain.City, len(dataset.Cities))
	for index, city := range dataset.Cities {
		// Identical names must not conflate distinct IDs or their regions.
		dataset.Cities[index].Name = "Synthetic duplicated name"
		city.Name = dataset.Cities[index].Name
		city.Aliases = append([]string(nil), city.Aliases...)
		wantCities[index] = city
	}
	wantRegions := append([]domain.Region(nil), dataset.Regions...)
	catalog, err := New(dataset)
	if err != nil {
		t.Fatal(err)
	}
	for index := range dataset.Cities {
		dataset.Cities[index].ID = "changed-input-id"
		dataset.Cities[index].RegionID = "changed-input-region"
		dataset.Cities[index].Aliases[0] = "changed-input-alias"
	}
	for index := range dataset.Regions {
		dataset.Regions[index].ID = "changed-input-region"
		dataset.Regions[index].Name = "changed-input-name"
	}
	for _, index := range []int{0, 4, 8} {
		request := ResolveRequest{CityID: wantCities[index].ID, MosqueID: "synthetic-mosque", Date: "2026-09-22"}
		got, err := catalog.Assess(request)
		if err != nil || !reflect.DeepEqual(got.City, wantCities[index]) || got.Region != wantRegions[index%len(wantRegions)] {
			t.Fatalf("Assess city position %d lost identity or owns caller memory: %#v, %v", index, got, err)
		}
		got.City.Aliases[0] = "changed-output-alias"
		got.City.ID, got.Region.ID = "changed-output-id", "changed-output-region"
		again, err := catalog.Assess(request)
		if err != nil || !reflect.DeepEqual(again.City, wantCities[index]) || again.Region != wantRegions[index%len(wantRegions)] {
			t.Fatalf("Assess city position %d exposed mutable data: %#v, %v", index, again, err)
		}
	}
	if _, err := catalog.Assess(ResolveRequest{CityID: "changed-input-id", MosqueID: "synthetic-mosque", Date: "2026-09-22"}); !errors.Is(err, ErrPolicyUnavailable) {
		t.Fatalf("caller mutation created a new city: %v", err)
	}
	if matches := catalog.SearchCities(wantCities[0].Aliases[0]); len(matches) != 1 || matches[0].ID != wantCities[0].ID {
		t.Fatalf("assessment changed search aliases: %#v", matches)
	}
}

func TestCompiledAssessmentPreservesZeroValueAndRequestErrorOrder(t *testing.T) {
	catalog, err := New(syntheticAssessmentCatalog(3, 4, 2))
	if err != nil {
		t.Fatal(err)
	}
	for _, candidate := range []struct {
		name  string
		value Registry
	}{{"compiled", catalog}, {"zero", Registry{}}} {
		for _, test := range []struct {
			name    string
			request ResolveRequest
			want    error
		}{
			{"absent city", ResolveRequest{CityID: "missing", MosqueID: "synthetic-mosque", Date: "2026-09-22"}, ErrPolicyUnavailable},
			{"bad date before absent city", ResolveRequest{CityID: "missing", MosqueID: "synthetic-mosque", Date: "2026-02-30"}, ErrInvalidResolveRequest},
			{"empty city", ResolveRequest{MosqueID: "synthetic-mosque", Date: "2026-09-22"}, ErrInvalidResolveRequest},
			{"empty mosque", ResolveRequest{CityID: "missing", Date: "2026-09-22"}, ErrInvalidResolveRequest},
		} {
			t.Run(candidate.name+"/"+test.name, func(t *testing.T) {
				if _, err := candidate.value.Assess(test.request); !errors.Is(err, test.want) {
					t.Fatalf("Assess error = %v, want %v", err, test.want)
				}
			})
		}
	}
}

func TestRepeatedTimezoneValidationKeepsExistingAcceptedValues(t *testing.T) {
	for _, zone := range []string{"Europe/Moscow", "Europe/Ulyanovsk", "Asia/Vladivostok", "UTC", "Local", ""} {
		t.Run(fmt.Sprintf("zone=%q", zone), func(t *testing.T) {
			dataset := syntheticAssessmentCatalog(33, 42, 3)
			for index := range dataset.Cities {
				dataset.Cities[index].Timezone = zone
			}
			dataset.TimeTables[0].Timezone = zone
			if _, err := New(dataset); err != nil {
				t.Fatalf("previously accepted timezone %q rejected: %v", zone, err)
			}
		})
	}
}

func TestTimezoneMemoPreservesValidationFailureIdentityAndOrder(t *testing.T) {
	for _, test := range []struct {
		name   string
		mutate func(*Dataset)
		want   string
	}{
		{
			name:   "distinct invalid city after repeated valid zones",
			mutate: func(dataset *Dataset) { dataset.Cities[32].Timezone = "Synthetic/Invalid" },
			want:   `city "synthetic-city-000032" has invalid IANA timezone "Synthetic/Invalid"`,
		},
		{
			name: "duplicate identity precedes timezone validation",
			mutate: func(dataset *Dataset) {
				dataset.Cities[0].Timezone = "Synthetic/Invalid"
				dataset.Cities[32].ID = dataset.Cities[0].ID
			},
			want: `duplicate city ID "synthetic-city-000000"`,
		},
		{
			name: "region identity precedes timezone on the same city",
			mutate: func(dataset *Dataset) {
				dataset.Cities[4].RegionID = "missing"
				dataset.Cities[4].Timezone = "Synthetic/Invalid"
			},
			want: `city "synthetic-city-000004" has incomplete or inconsistent region identity`,
		},
		{
			name: "coordinates precede timezone on the same city",
			mutate: func(dataset *Dataset) {
				dataset.Cities[4].Latitude = 91
				dataset.Cities[4].Timezone = "Synthetic/Invalid"
			},
			want: `city "synthetic-city-000004" has invalid coordinates`,
		},
		{
			name: "reused timezone does not skip provenance validation",
			mutate: func(dataset *Dataset) {
				dataset.Cities[4].GeographicSource = ""
				dataset.TimeTables[0].Timezone = "Synthetic/Invalid"
			},
			want: `city "synthetic-city-000004" lacks geographic provenance`,
		},
		{
			name:   "distinct invalid timetable after valid cities",
			mutate: func(dataset *Dataset) { dataset.TimeTables[0].Timezone = "Synthetic/Invalid" },
			want:   `timetable "synthetic-timetable" has invalid IANA timezone "Synthetic/Invalid"`,
		},
	} {
		t.Run(test.name, func(t *testing.T) {
			dataset := syntheticAssessmentCatalog(33, 42, 3)
			test.mutate(&dataset)
			_, err := New(dataset)
			if !errors.Is(err, ErrInvalidRegistry) || err.Error() != ErrInvalidRegistry.Error()+": "+test.want {
				t.Fatalf("New error = %v, want %s", err, test.want)
			}
		})
	}
}

func TestCompiledAssessmentConcurrentReadersOwnTheirResults(t *testing.T) {
	dataset := syntheticAssessmentCatalog(33, 42, 3)
	catalog, err := New(dataset)
	if err != nil {
		t.Fatal(err)
	}
	request := syntheticCatalogRequest(dataset)
	want := dataset.Cities[len(dataset.Cities)-1]
	var readers sync.WaitGroup
	for range 16 {
		readers.Go(func() {
			for range 100 {
				got, err := catalog.Assess(request)
				if err != nil || !reflect.DeepEqual(got.City, want) || got.Status != AssessmentResolved {
					t.Errorf("concurrent assessment = %#v, %v", got, err)
					return
				}
				got.City.Aliases[0] = "mutation belongs only to this reader"
				got.Options[0].Policy.MosqueIDs[0] = "mutation belongs only to this reader"
			}
		})
	}
	readers.Wait()
}
