package onboarding

import (
	"bytes"
	"encoding/csv"
	"errors"
	"fmt"

	"github.com/andy-ahmedov/namaz-time/internal/domain"
)

const rdumulParser = "rdumul-ulyanovsk-controlled-csv/v1"

// The JPEG has no text layer. Only the reviewed image/transcription pair
// is admissible. A new post requires a new comparison, even for the same city.
// Inspect has already verified the retained bytes against m.Artifact.
func parseRDUMUL(m Manifest, city domain.City, extracted []byte) ([]domain.CandidatePrayerDay, error) {
	const post = "https://t.me/dumul73/9952"
	const imageHash = "68e26c50ce294cdf0ee33b06385015a292fb7f2605e1cb98d89e0058ecb2f125"
	const csvHash = "570a16ef4449f2330949017ea596e9564bdbd393af5d726ab7a2f0f0c468dbf6"
	if city.GeographicSourceID != "geonames:479123" || m.Locality != "Ульяновск" || m.Review.Timezone != "Europe/Ulyanovsk" ||
		m.SourceKind != domain.ProviderKindOfficialFile || m.CanonicalURL != post || m.Review.Retrieval.URL != post ||
		m.Review.Authority.Name != "Региональное духовное управление мусульман Ульяновской области в составе ЦДУМ России" ||
		m.Review.Authority.ID != "rdumul" || m.Review.Authority.Website != "https://rdumul.ru/" ||
		m.Coverage != (domain.DateRange{From: "2027-01-01", To: "2027-01-31"}) ||
		m.Artifact.ContentType != "image/jpeg" || m.Artifact.SHA256 != imageHash ||
		m.Extraction == nil || m.Extraction.Method != "controlled-onsets-csv/v1" || m.Extraction.SHA256 != csvHash || artifactSHA256(extracted) != csvHash {
		return nil, errors.New("RDUM Ulyanovsk requires the reviewed city, post, month, JPEG and onset transcription")
	}
	return readRDUMULRows(extracted)
}

func readRDUMULRows(data []byte) ([]domain.CandidatePrayerDay, error) {
	const header = "date,fajr,sunrise,dhuhr,asr,maghrib,isha\n"
	rows, err := csv.NewReader(bytes.NewReader(data)).ReadAll()
	if err != nil || len(rows) != 32 || !bytes.HasPrefix(data, []byte(header)) {
		return nil, errors.New("invalid RDUM January table")
	}
	days := make([]domain.CandidatePrayerDay, 31)
	for i, r := range rows[1:] {
		if r[0] != fmt.Sprintf("2027-01-%02d", i+1) {
			return nil, fmt.Errorf("unexpected RDUM date at row %d", i+2)
		}
		days[i].PrayerDay = domain.PrayerDay{
			Date: r[0], Fajr: r[1], Sunrise: r[2], Dhuhr: r[3],
			Asr: r[4], Maghrib: r[5], Isha: r[6],
		}
	}
	return days, nil
}
