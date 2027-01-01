package onboarding

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"reflect"
	"strings"
	"testing"

	"github.com/andy-ahmedov/namaz-time/internal/domain"
)

func TestRDUMULReviewedOnsets(t *testing.T) {
	read := func(path string) []byte {
		t.Helper()
		data, err := os.ReadFile("../../" + path)
		if err != nil {
			t.Fatal(err)
		}
		return data
	}
	var m Manifest
	if err := json.Unmarshal(read("fixtures/pilot/ulyanovsk-2027-01/import.json"), &m); err != nil {
		t.Fatal(err)
	}
	snapshot, err := domain.DecodeSnapshot(read("apps/tv-android/src/pilot/assets/pilot-local-ulyanovsk-2027-01-snapshot.json"))
	if err != nil {
		t.Fatal(err)
	}
	if snapshot.Source.Qualification == nil || !reflect.DeepEqual(snapshot.Source.Approval, domain.Approval{}) ||
		len(snapshot.IqamahRules)+len(snapshot.IqamahOverrides)+len(snapshot.JumuahSessions) != 0 {
		t.Fatal("expected qualified city onsets only")
	}
	var csv bytes.Buffer
	csv.WriteString("date,fajr,sunrise,dhuhr,asr,maghrib,isha\n")
	for _, d := range snapshot.PrayerDays {
		fmt.Fprintf(&csv, "%s,%s,%s,%s,%s,%s,%s\n", d.Date, d.Fajr, d.Sunrise, d.Dhuhr, d.Asr, d.Maghrib, d.Isha)
	}
	q := snapshot.Source.Qualification
	if q.Artifact != m.Artifact || q.Coverage != m.Coverage || q.ParserVersion != rdumulParser ||
		m.Extraction == nil || q.TranscriptionSHA256 != m.Extraction.SHA256 || artifactSHA256(csv.Bytes()) != q.TranscriptionSHA256 {
		t.Fatal("snapshot differs from the reviewed manifest")
	}
	city := domain.City{GeographicSourceID: "geonames:479123"}
	days, err := parseRDUMUL(m, city, csv.Bytes())
	if err != nil {
		t.Fatal(err)
	}
	for i, d := range days {
		if !reflect.DeepEqual(d.PrayerDay, snapshot.PrayerDays[i]) {
			t.Fatalf("row %d differs", i)
		}
	}
	if _, err := parseRDUMUL(m, domain.City{}, csv.Bytes()); err == nil {
		t.Fatal("accepted another city")
	}
	if _, err := parseRDUMUL(m, city, bytes.Replace(csv.Bytes(), []byte("12:59"), []byte("13:15"), 1)); err == nil {
		t.Fatal("accepted substituted collective time")
	}
	changed := m
	changed.Artifact.SHA256 = strings.Repeat("0", 64)
	if _, err := parseRDUMUL(changed, city, csv.Bytes()); err == nil {
		t.Fatal("accepted another image")
	}
	for name, invalid := range map[string][]byte{
		"gap":           bytes.Split(csv.Bytes(), []byte("2027-01-31"))[0],
		"duplicate":     bytes.Replace(csv.Bytes(), []byte("2027-01-02"), []byte("2027-01-01"), 1),
		"column drift":  bytes.Replace(csv.Bytes(), []byte("dhuhr"), []byte("zenith"), 1),
		"missing field": bytes.Replace(csv.Bytes(), []byte(",12:59"), nil, 1),
	} {
		t.Run(name, func(t *testing.T) {
			if _, err := readRDUMULRows(invalid); err == nil {
				t.Fatal("accepted invalid table")
			}
		})
	}
}
