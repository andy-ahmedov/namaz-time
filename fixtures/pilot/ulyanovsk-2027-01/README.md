# Ulyanovsk city, January 2027

`CONFIRMED_PUBLIC` — [РДУМ Ульяновской области](https://rdumul.ru/)
published the [January table](https://t.me/dumul73/9952) on 2026-12-31.
The [2026 calendar](../ulyanovsk-2026/README.md) names the same authority
and channel. The JPEG itself identifies Ulyanovsk, January 2027 and
`dumul73`. The table covers only January 1–31 in `Europe/Ulyanovsk`.
`UNKNOWN` — coverage after January and a publication cadence.

The JPEG from the public Telegram preview and the controlled transcription
are retained outside Git. The stable post URL identifies the attachment.
[import.json](import.json) records the acquisition, artifact and transcription
hashes, canonical GeoNames city and catalog, evidence and five comparison
dates. All 186 cells were checked by reading the columns against the rows.
The CSV uses UTF-8, LF including a final LF, the literal header
`date,fajr,sunrise,dhuhr,asr,maghrib,isha`, ISO dates and zero-padded HH:mm.
Use the onset column for Dhuhr. Exclude zenith, collective 13:15, Hijri dates
and the Suhur precaution. No mosque iqamah, Friday session, August override
or prior human approval is transferred to this city table.

NamazTime qualified the table under [ADR 0019](../../../docs/adr/0019-public-first-party-source-qualification.md).
The [receipt](publication-receipt.json) extends the signed 2026 pilot chain.
The verifier checks the snapshot and predecessor receipt independently of the TV clock. The
display still requires coverage for the current local date.

Reproduce the original inspection from the repository root with the pinned
catalog and retained inputs in `$INPUTS`. Use the historical qualification
time only for reproduction. New publications require current evidence.

```bash
f=fixtures/pilot/ulyanovsk-2027-01
a=apps/tv-android/src/pilot/assets
go run ./cmd/ingestor inspect-public --manifest "$f/import.json" \
  --catalog "$CATALOG" --raw "$INPUTS/dumul73-9952.jpg" \
  --extracted "$INPUTS/onsets.csv" --at 2027-01-01T11:27:26Z \
  --out "$INPUTS/reproduced.json"
go run ./cmd/publisher verify \
  -snapshot "$a/pilot-local-ulyanovsk-2027-01-snapshot.json" \
  -receipt "$f/publication-receipt.json" \
  -previous-receipt fixtures/pilot/ulyanovsk-2026/pilot-local/publication-receipt.json \
  -trust-bundle "$a/pilot-local-production-trust-bundle.json" \
  -previous-trust-bundle "$a/pilot-local-production-trust-bundle-previous.json" \
  -test-trust-bundle "$a/pilot-local-test-trust-bundle.json" \
  -staging-trust-bundle "$a/pilot-local-staging-trust-bundle.json"
```
