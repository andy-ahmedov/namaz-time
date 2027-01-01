# NamazTime

> Android TV-приложение для мечети: локальное расписание азана и икамата, обратный отсчёт, объявления и QR-коды. Локальная реализация и эмуляторная приёмка выполнены; приёмка на физическом ТВ остаётся отдельным этапом.

Текущее состояние и ограничения: [PLANS.md](PLANS.md). Результаты локального
подключения региональных источников: [приёмка T049](research/t049/ACCEPTANCE.md).
Эти результаты не означают общероссийское покрытие или удалённое развёртывание.

## Что изменилось после анализа APK

Статический clean-room анализ переданного APK `IslamApp для Мечети 1.6.2` подтвердил, что конкурент **не парсит сайты ДУМ при каждом открытии и не получает каждое время намаза отдельным запросом**. В приложении используется гибридная схема:

1. в APK лежит зашифрованный региональный snapshot параметров;
2. приложение периодически проверяет новую версию этого snapshot;
3. выбранные координаты сопоставляются с географическими полигонами;
4. для полигона используется либо готовая дневная таблица, либо локальный астрономический расчёт по региональному профилю;
5. если профиль не найден, применяется расчётный fallback;
6. результат работает офлайн.

Полный разбор: [APK_RESEARCH_ISLAMAPP_1_6_2.md](APK_RESEARCH_ISLAMAPP_1_6_2.md).

## Главный принцип собственного продукта

Официальный источник требует проверенной first-party организации, точной области применимости и воспроизводимых актуальных данных. Каждое расписание хранит происхождение, часовой пояс, дату получения, контрольные суммы и доказательство квалификации NamazTime либо реальное legacy-одобрение. Квалификация публичного источника не требует внешнего human approval и не означает endorsement приложения организацией ([ADR 0019](docs/adr/0019-public-first-party-source-qualification.md)).

## Архитектура

- **TV-клиент:** Kotlin, Jetpack Compose for TV, Room/SQLite, DataStore, WorkManager.
- **Backend и ingest:** Go, сначала модульный монолит.
- **БД backend:** PostgreSQL.
- **Администрирование:** защищённый Go HTTP API реализован; browser UI не
  реализован и заблокирован до решения D-008 об identity/session model.
- **Доставка на TV:** подписанные версионированные snapshots, ETag, last-known-good и локальный кэш.
- **Нет подтверждённого источника:** `unavailable`. Расчёт допустим только при достаточной проверенной first-party методике для точного scope; generic и соседние расписания не служат fallback.

## Как начать

1. Прочитать [START_HERE.md](START_HERE.md).
2. Заполнить блокирующие решения в [DECISIONS.md](DECISIONS.md).
3. Установить Go 1.26.7 или новее, JDK 17, Android SDK 35 и Python 3 с PyYAML/jsonschema для проверок контрактов (Ubuntu: `sudo apt-get install python3-yaml python3-jsonschema`).
4. Выполнить локальные проверки:

   ```bash
   make docs-check
   make test-go
   make test-contracts
   make test-android-unit
   make lint
   ```

5. Проверить результаты T049 и оставшиеся блокеры пилота в
   [PLANS.md](PLANS.md).

Исходные изображения владельца и готовые APK храните вне репозитория,
например в соседнем `../namaztime-artifacts/`. `docs-check` проверяет также
неотслеживаемые файлы: APK в корне и неразрешённые файлы больше 5 MiB блокируют
проверки. Каталоги сборки исключены; исходные материалы не нужно добавлять
в Git или удалять ради прохождения проверок.

Для изменений локальных skills: `make docs-check test-skills`. Этот gate проверяет
пути ресурсов/команд и локальные тесты поиска; два upstream maintenance-модуля
явно пропускаются без не включённых в пакет инструментов. Подробнее —
[TEST_STRATEGY.md](TEST_STRATEGY.md#ci-gates). Проверка metadata доступна через
валидатор skill-creator установленного окружения; глобальные skills не являются
зависимостью репозитория.

Реальный pilot fixture можно безопасно прогнать до candidate/diff без
одобрения и signing key:

```bash
go run ./cmd/ingestor inspect \
  --fixture-dir fixtures/pilot/ulyanovsk-2026
```

Команда не имеет approve/publish режима и возвращает `needs_review`. Named
pilot approval и D-009 теперь хранятся как отдельная подписанная квитанция и
mosque policy. `cmd/approver` проверяет их до продолжения D-013 workflow в
`cmd/publisher`; keygen/sign/assemble/prepare/finalize/verify описаны в
[PUBLICATION_SIGNING_RUNBOOK.md](PUBLICATION_SIGNING_RUNBOOK.md).

Gradle запускается через репозиторный wrapper. Постоянный Android application
ID — `ru.namaztime.tv`; отображаемое название — `NamazTime`. Смена этого ID
после первой установки создала бы отдельное Android-приложение и не является
поддерживаемым путём обновления.

Подписываемая offline-pilot сборка создаётся только с внешним keystore:

```bash
NAMAZTIME_PILOT_SIGNING_PROPERTIES=/home/andy/.config/namaztime/pilot-signing.properties \
make build-android-pilot
```

Текущая pilot-версия — `0.7.0-pilot.1` (`versionCode=12`). В pilot и debug
включено [расписание РДУМ для Ульяновска на 1–31 января 2027](fixtures/pilot/ulyanovsk-2027-01/README.md).
При обновлении с версии 2026 года оставьте приложение и его данные на месте.
Городское расписание содержит времена начала молитв и восход. Настройки икамата
на устройстве сохраняются. Если на день не задано ни одного времени икамата,
табло автоматически скрывает колонку и нижнюю плашку. Когда появятся данные,
табло вернёт их при включённой настройке. Отдельных сеансов Джума в этом источнике нет.
С 24 января в настройках видна дата окончания расписания. После последнего
события 31 января потребуется обновление для показа следующего месяца.

Команда допускает только чистый Git checkpoint, проверяет встроенные variant/commit/state,
сертификат и signed snapshot и создаёт вне репозитория versioned handover
bundle с APK, SHA-256 и JSON manifest. Версии задаются только в
`apps/tv-android/version.properties`; APK-файлы и ключи в Git не добавляются.

Подробности установки, обновления и резервного копирования ключа находятся в
[PILOT_SIDELOAD_RUNBOOK.md](PILOT_SIDELOAD_RUNBOOK.md).

## Карта документов

| Документ | Назначение |
|---|---|
| [RESEARCH_REPORT.md](RESEARCH_REPORT.md) | итоговый исследовательский отчёт |
| [APK_RESEARCH_ISLAMAPP_1_6_2.md](APK_RESEARCH_ISLAMAPP_1_6_2.md) | статический разбор APK и подтверждённая внутренняя схема |
| [PRAYER_TIME_SOURCE_PATTERNS.md](PRAYER_TIME_SOURCE_PATTERNS.md) | как IslamApp и другие приложения получают времена; ответ про парсинг |
| [MAWAQIT_API_RESEARCH.md](MAWAQIT_API_RESEARCH.md) | актуальный разбор официального authenticated API-клиента MAWAQIT и стороннего scraping |
| [COMPETITOR_RESEARCH.md](COMPETITOR_RESEARCH.md) | сравнительная матрица продуктов |
| [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) | продуктовые требования и MVP |
| [PRAYER_TIMES_DATA.md](PRAYER_TIMES_DATA.md) | источники, приоритеты, provenance и fallback |
| [ARCHITECTURE.md](ARCHITECTURE.md) | целевая архитектура и потоки данных |
| [DATA_MODEL.md](DATA_MODEL.md) | доменная модель и инварианты |
| [API_CONTRACT.md](API_CONTRACT.md) | контракт TV ↔ backend |
| [UI_UX_SPEC.md](UI_UX_SPEC.md) | экраны и TV-специфика |
| [TEST_STRATEGY.md](TEST_STRATEGY.md) | тестирование времени, snapshots и TV |
| [SECURITY_PRIVACY.md](SECURITY_PRIVACY.md) | угрозы, разрешения и приватность |
| [OPERATIONS.md](OPERATIONS.md) | offline, часы устройства, мониторинг и инциденты |
| [BLACK_BOX_VALIDATION_PLAN.md](BLACK_BOX_VALIDATION_PLAN.md) | оставшийся runtime-этап на реальном TV/box |
| [ANDROID_TV_RUNTIME_SETUP_WSL.md](ANDROID_TV_RUNTIME_SETUP_WSL.md) | подключение тестового Android TV к ADB из WSL и безопасный сбор evidence |
| [SOURCE_PARTNERSHIP_CHECKLIST.md](SOURCE_PARTNERSHIP_CHECKLIST.md) | получение разрешения и формата у ДУМ/мечети |
| [CODEX_WORKFLOW.md](CODEX_WORKFLOW.md) | работа из WSL + VS Code + Codex CLI |
| [CODEX_TASKS.md](CODEX_TASKS.md) | первые ограниченные задачи для Codex |
| [PLANS.md](PLANS.md) | этапы и журнал выполнения |
| [SOURCES.md](SOURCES.md) | реестр публичных источников |

Полный перечень: [MANIFEST.md](MANIFEST.md).

## Статус

T001 добавил компилируемые Go entry points, Android/Gradle scaffold и CI. T002
добавил source-independent Go-модель snapshot и JSON Schema parity tests. T003
добавил запускаемый Compose for TV shell, проверяемый D-pad путь, DataStore
настроек и Room schema v1. T004 добавил строгую Android-валидацию snapshot,
offline bootstrap встроенного синтетического примера, атомарный import/activate,
безопасную диагностику/previous restore и миграции Room v1→v2→v3 для source
flags и полной provenance/theme metadata. T005 добавил адаптивный главный
экран с шестью строками азана/икамата, offline-фоном, source state и D-pad
переходом к настройкам. T006 добавил mosque-timezone clock, разрешение правил
икамата, отдельные пятничные сессии, точный countdown и безопасные состояния
для отсутствующего покрытия/DST-конфликтов. T007 добавил локальную генерацию
QR, строгую HTTPS/lifecycle-валидацию, безопасное скрытие невалидных и
просроченных кампаний и operator preview без сетевого разрешения. T008 добавил
строгий manual CSV provider, raw/transcription/normalized provenance,
детерминированный diff, approval gate, canonical Ed25519 signing и
cross-platform Go/Android verification. T010 добавил отдельный строгий
`official_file` adapter для предоставленного годового PDF Ульяновска:
неизменённый raw-файл и SHA-256, 365-дневная controlled transcription,
source-only аль-исфар, раздельные наступление Зухра/коллективное время,
переходы летнего исчисления 10→11 мая и 2→3 августа, а также проверяемую
сверку всех 31 августовских строк. Эффективный candidate остаётся
`needs_review` до отдельной approval/publication границы; августовские
расхождения разрешены явной приоритетной политикой, а не исправлены по догадке.
Локальный Phase 1 завершён.
T009 добавил явно ephemeral/test-only one-use pairing fixture и bearer-scoped
Go read API, ETag/304 и Digest, полную registry-time signature/schema/mosque
validation, Android Keystore/AES-GCM provisioning, same-origin HTTPS,
provisioning-scoped durable stage/quarantine, WorkManager и атомарный
activate/rollback с file-backed process-interruption тестами. Ни test token, ни
private/production signing key в APK/Git не встроены. Источниковая часть T010
завершена локально. D-002 и D-013 приняты; protected-signer, двойная
snapshot/provenance attestation, монотонный trust lifecycle и обязательный API
receipt реализованы без production private key. Эти KMS/trust требования
относятся к будущему remote-managed режиму. D-015 выбирает для первой мечети
подписанную APK с подписанным встроенным расписанием и ручные USB-обновления;
домен, API, Google Play и cloud KMS для этого не нужны.
T022 перевёл `pilot-local` сборку на реальный утверждённый
effective schedule Ульяновска 2026. Snapshot проходит canonical Ed25519
проверку и атомарный Room import. Следующий offline snapshot может безопасно
заменить известного predecessor только с более поздним подписанным временем;
отказ оставляет last-known-good активным. Порядок USB-установки, APK signing и
snapshot signing описан в `PILOT_SIDELOAD_RUNBOOK.md`. D-014 принят:
за пределами подписанного периода показывается состояние
«Расписание недоступно».
T022 также заменяет технические заглушки настроек на проекцию активного Room
snapshot: мечеть, provenance/approval, +5 икамат, пятничная Джума, кампании и
диагностика. Реальные локальные действия сохраняют язык и защитный сдвиг;
русский используется по умолчанию, английский применяется ко всему UI. Раздел
автозапуска честно показывает неактивный режим и открывает системные настройки,
не обещая device-owner/kiosk. Новый emulator runtime прогон выполняет владелец
продукта отдельно; локальные тесты не маркируются как `CONFIRMED_RUNTIME`.
При установке `0.4.0-pilot-local` поверх прежнего demo APK очищать данные не
обязательно: приложение атомарно заменяет только известный legacy synthetic
snapshot. Любой другой активный real/remote snapshot эта миграция не трогает;
synthetic snapshot не сохраняется как rollback.
T011 добавляет независимое PostgreSQL-хранилище production pairing: случайные
одноразовые коды и device tokens, только hash/HMAC at rest, expiry/rate limits,
атомарный single-use redeem, revocation, mosque-scoped composite constraints и
append-only audit. Реальные container tests проверяют concurrency и restart.
T012 добавляет migration v2, verifier-only admin tokens, global/local RBAC,
mosque-scoped list/issue/revoke/assignment API, durable idempotency с ротацией
HMAC key ring и повторную registry-проверку assignment на device read path.
Schema-owner DSN используется только отдельной короткоживущей migration-командой;
На checkpoint T012 API запускался с runtime role и read-only проверял
точную версию v2; T013/T014 поднимают тот же fail-closed контракт
до v4.
Первичный admin bootstrap остаётся привилегированной out-of-band операцией без
сетевого shortcut. Наличие T011/T012 не снимает блокировку T010.
T013 добавляет bearer/path-scoped privacy-safe heartbeat: PostgreSQL хранит
только последнее health-состояние и server last-seen, admin list остаётся в
mosque RBAC, а Android best-effort reporter не влияет на sync/display result.
T020 добавляет bounded clock-health: Android сравнивает часы только с `Date`
успешного HTTPS manifest-response, сохраняет результат в локальном checkpoint
и не меняет ни системное время, ни исходные prayer rows, ни результат валидной
snapshot activation. Nullable `unknown` пока не отправляется в обязательное
boolean-поле heartbeat: production assembler/contract не выдумывается.
T021 добавляет только для публичного display-route детерминированный
десятиминутный сдвиг foreground-контента в пределах ±2 dp и общего safe-frame.
Он не анимирует экран, не меняет D-pad/settings и не считается доказательством
защиты конкретной физической панели от остаточного изображения или выгорания.
T014 добавляет bounded canary cohorts: группа до 100 устройств
атомарно получает только уже верифицированный snapshot, а rollback
создаёт новые monotonic manifest versions без частичного commit.
T015 даёт mosque-scoped `device-support-bundle/v1`: только текущие
device/assignment/latest-health поля, `no-store`, без secrets, URLs,
сетевых identifiers, логов и новой истории.
T016 добавляет локальный PostgreSQL 18 backup/restore drill: intact custom
archive восстанавливается только в новую БД и проверяется через реальные
schema/auth/current-state/append-only границы, а усечённый архив отклоняется.
Production RPO/RTO и отдельное восстановление snapshots/raw sources/signing
keys этим тестом не заявляются.
Runtime-проверка на физическом Android TV/box ещё не выполнена и не
подменяется Robolectric-тестом.
