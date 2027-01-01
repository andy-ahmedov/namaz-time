package devices

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/andy-ahmedov/namaz-time/internal/domain"
	"github.com/andy-ahmedov/namaz-time/internal/registry"
)

func TestSetupLegacyActionsPreserveQualifiedAndMixedChoices(t *testing.T) {
	t.Parallel()
	for _, state := range []registry.RevisionState{registry.RevisionStateStaged, registry.RevisionStateActive} {
		for _, qualifiedCount := range []int{0, 1, 2} {
			t.Run(fmt.Sprintf("%s/%d-qualified", state, qualifiedCount), func(t *testing.T) {
				const mosqueID = "synthetic-verification-mosque"
				assessment := syntheticDeviceSetupAssessment(mosqueID, "city-qualified-setup", "revision-qualified-setup", 2)
				assessment.Revision.SchemaVersion = registry.QualifiedRegistrySchemaVersion
				assessment.State = state
				for index := range qualifiedCount {
					qualifySetupOption(t, &assessment.Result.Options[index])
				}
				deviceRegistry := &recordingDeviceSetupRegistry{assessment: assessment}
				deviceRepository := &recordingDeviceSetupRepository{}
				deviceManager, err := NewDeviceSetupManager(DeviceSetupManagerConfig{
					Registry: deviceRegistry, Repository: deviceRepository,
					SetupRevisionIDs: map[string]string{mosqueID: assessment.Revision.ID},
				})
				if err != nil {
					t.Fatal(err)
				}
				adminRepository := newRecordingAdminRepository()
				adminRepository.authenticated = AdminPrincipal{
					ActorID: "actor-qualified-setup", Memberships: []AdminMembership{{MosqueID: mosqueID, Role: AdminRoleMosqueAdmin}},
				}
				adminManager := mustAdminFleetManagerWithVerifier(t, adminRepository, &recordingRegistrySelectionVerifier{assessment: assessment})
				config := validServiceConfig(t)
				config.Assignments = nil
				config.DeviceSetupBackend = deviceManager
				config.AdminBackend = adminManager
				config.RegistryBackend = &recordingHTTPRegistryBackend{assessment: assessment}
				service, err := NewService(config)
				if err != nil {
					t.Fatal(err)
				}
				server := httptest.NewServer(service.Handler())
				defer server.Close()
				query := "?city_id=" + assessment.Result.City.ID + "&date=2026-08-30"
				adminBase := server.URL + "/v1/admin/mosques/" + mosqueID + "/setup/"
				deviceBase := server.URL + "/v1/devices/" + testDeviceID + "/setup/"
				const adminToken = "admin-bearer-qualified-setup-valid"
				wantAction := state == registry.RevisionStateStaged && qualifiedCount < 2
				var choices []registry.CityScheduleChoice
				for _, endpoint := range []struct{ url, token, action string }{
					{deviceBase + "schedule-choices" + query, testToken, "request_selection"},
					{adminBase + "schedule-choices" + query + "&revision_id=" + assessment.Revision.ID, adminToken, "request_binding"},
					{adminBase + "prayer-policy-options" + query + "&revision_id=" + assessment.Revision.ID, adminToken, "request_binding"},
				} {
					response := request(t, http.MethodGet, endpoint.url, nil, endpoint.token, "")
					if response.StatusCode != http.StatusOK {
						t.Fatalf("GET %s: %d %s", endpoint.url, response.StatusCode, response.Body)
					}
					var body struct {
						AllowedActions []string                      `json:"allowed_actions"`
						Choices        []registry.CityScheduleChoice `json:"choices"`
						Options        []registry.PolicyOption       `json:"options"`
					}
					if err := json.Unmarshal([]byte(response.Body), &body); err != nil {
						t.Fatal(err)
					}
					if len(body.Choices)+len(body.Options) != 2 {
						t.Fatalf("independent choices disappeared: %s", response.Body)
					}
					if (wantAction && (len(body.AllowedActions) != 1 || body.AllowedActions[0] != endpoint.action)) ||
						(!wantAction && len(body.AllowedActions) != 0) {
						t.Errorf("GET %s advertised unsupported actions: %v; requestable=%t", endpoint.url, body.AllowedActions, wantAction)
					}
					if body.Choices != nil {
						choices = body.Choices
						for _, choice := range choices {
							if !choice.Selectable || choice.Executable != (state == registry.RevisionStateActive) ||
								(choice.Qualification != nil && choice.ApprovalID != "") {
								t.Fatalf("discovery or proof branch changed: %+v", choice)
							}
						}
					}
				}
				wantCreates := 0
				for index, choice := range choices {
					wantStatus := http.StatusConflict
					if state == registry.RevisionStateStaged && choice.Qualification == nil {
						wantStatus = http.StatusCreated
						wantCreates++
					}
					deviceBody, _ := json.Marshal(deviceScheduleChoiceRequest{
						CityID: assessment.Result.City.ID, ChoiceID: choice.ID, Date: "2026-08-30",
						InteractionID: fmt.Sprintf("interaction-qualified-%02d", index),
					})
					deviceResponse := request(t, http.MethodPost, deviceBase+"schedule-choice-requests", deviceBody, testToken, "")
					if deviceResponse.StatusCode != wantStatus {
						t.Errorf("device selected %s: %d %s; want %d", choice.PolicyID, deviceResponse.StatusCode, deviceResponse.Body, wantStatus)
					}
					adminBody, _ := json.Marshal(map[string]string{
						"revision_id": assessment.Revision.ID, "city_id": assessment.Result.City.ID,
						"policy_id": choice.PolicyID, "date": "2026-08-30", "reason": "synthetic explicit setup choice",
					})
					adminResponse := adminRequest(t, http.MethodPost, adminBase+"prayer-policy-binding-requests", adminBody, adminToken,
						fmt.Sprintf("idem-qualified-%02d", index))
					if adminResponse.StatusCode != wantStatus {
						t.Errorf("admin selected %s: %d %s; want %d", choice.PolicyID, adminResponse.StatusCode, adminResponse.Body, wantStatus)
					}
				}
				if deviceRepository.creates != wantCreates || adminRepository.bindingRows != wantCreates {
					t.Fatalf("unsupported choice reached persistence: device=%d admin=%d want=%d", deviceRepository.creates, adminRepository.bindingRows, wantCreates)
				}
			})
		}
	}
}

// qualifySetupOption supplies a complete synthetic protocol proof, not public
// research or an external endorsement. The qualification has no mosque binding.
func qualifySetupOption(t *testing.T, option *registry.PolicyOption) {
	t.Helper()
	stamp := "2026-08-30T08:00:00Z"
	option.Authorities[0].EvidenceLabel = "CONFIRMED_PUBLIC"
	option.Authorities[0].Website = "https://authority.example"
	option.Source.Kind, option.Source.Status = domain.ProviderKindOfficialFile, domain.PrayerSourceQualified
	option.Source.CanonicalURL, option.Source.FreshThrough = "https://authority.example/calendar", "2026-08-30"
	option.Policy.ApprovalID, option.Policy.MosqueIDs = "", nil
	option.Policy.Effective = domain.DateRange{From: "2026-08-30", To: "2026-08-30"}
	option.TimeTable.Effective, option.TimeTable.MosqueID = option.Policy.Effective, ""
	q := domain.SourceQualification{
		SchemaVersion: domain.SourceQualificationSchema, State: "qualified", DecisionSystem: domain.SourceQualificationDecisionSystem,
		QualifiedAt: stamp, Authority: option.Authorities[0], SourceID: option.Source.ID, Kind: option.Source.Kind, CanonicalURL: option.Source.CanonicalURL,
		Scope: option.Scope, CatalogRevision: "catalog-qualified-setup", Timezone: "Europe/Moscow", Coverage: option.Policy.Effective, FreshThrough: option.Source.FreshThrough,
		Artifact:      domain.RawArtifact{Filename: "synthetic-calendar", ContentType: "text/csv", ByteLength: 12, SHA256: strings.Repeat("a", 64), CapturedAt: stamp},
		Retrieval:     domain.PublicSourceRetrieval{URL: option.Source.CanonicalURL, HTTPStatus: 200, ContentType: "text/csv"},
		ParserVersion: "synthetic-setup/v1", CandidateID: "candidate-synthetic-setup", NormalizedSHA256: strings.Repeat("b", 64), OnsetSHA256: strings.Repeat("c", 64),
		TranscriptionSHA256: strings.Repeat("d", 64), DiffSHA256: strings.Repeat("e", 64), ValidationSHA256: strings.Repeat("f", 64),
		ValidatedDays: 1, TermsAssessment: "public_transport_no_restriction_observed",
	}
	for _, purpose := range []string{"ownership", "scope", "currentness", "terms", "time_semantics", "value_comparison"} {
		q.Evidence = append(q.Evidence, domain.SourceEvidence{ID: "evidence-" + purpose, Purpose: purpose, Label: "CONFIRMED_PUBLIC", URL: "https://authority.example/" + purpose,
			RetrievedAt: stamp, SHA256: strings.Repeat("e", 64), Claim: "Synthetic protocol evidence for " + purpose})
	}
	q.Comparisons = []domain.SourceValueComparison{{EvidenceID: "evidence-value_comparison", Day: domain.PrayerDay{Date: "2026-08-30", Fajr: "04:00", Sunrise: "06:00", Dhuhr: "12:00", Asr: "16:00", Maghrib: "18:00", Isha: "20:00"}}}
	hash, err := domain.SourceQualificationSHA256(q)
	if err != nil {
		t.Fatal(err)
	}
	q.SHA256, q.ID = hash, "qualification-"+hash[:32]
	if err := q.Validate(); err != nil {
		t.Fatal(err)
	}
	option.Qualification = &q
	option.Source.QualificationID, option.Policy.QualificationID = q.ID, q.ID
}
