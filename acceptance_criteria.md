# Критерии приёмки PR: кредитный баланс и смена тарифа внутри периода (`subscription-billing`)

Самодостаточный регламент приёмки для разработчика-ревьюера, который впервые открывает репозиторий и проверяет Pull Request без знания предыстории разработки. Документ не привязан к процессу автора PR и одинаково применим к любому репозиторию стенда.

---

## 1. Краткий контекст базовой системы (что уже было в `main` до PR)

Сервис `subscription-billing` (Java 21, Spring Boot 4.0.7, `JdbcClient`, встроенная БД H2 в режиме `MODE=PostgreSQL`) тарифицирует B2B-подписки:

- **Слои (`com.example.billing`)**: `domain` (чистая предметная модель без Spring/JDBC/Jackson) ← `application` (`@Transactional`-сервисы и интерфейсы портов) ← `adapter.persistence` (SQL поверх `src/main/resources/schema.sql`) и `adapter.web` (REST-контроллеры и JSON DTO) ← `config` (сборка бинов, `Clock`, `IdGenerator`).
- **Деньги и время**: тип `Money` хранит суммы с фиксированной точностью 2 знака (`NUMERIC(14, 2)`), округление `HALF_EVEN`, в JSON — строка `"120.50"`. Текущее время берётся только из бина `Clock` (UTC).
- **Модель подписки до PR**:
  - расчётный период — полуинтервал дат `[periodStart, periodEnd)` в UTC (`MONTHLY` — `+1` месяц, `ANNUAL` — `+1` год);
  - стоимость периода равна `seats × basePrice`, включённая квота периода — `seats × includedUnits`;
  - при `POST /api/subscriptions` сразу создаётся счёт `kind = "RECURRING"` в статусе `OPEN`, у подписки есть поле оптимистической блокировки `version`;
  - `POST /api/subscriptions/{id}/close-period` (при `today >= periodEnd`) выпускает счёт `OVERAGE` (если `usedUnits > seats × includedUnits`), сдвигает период вперёд и выпускает `RECURRING` следующего периода;
  - все изменения ключевых сущностей пишут запись в таблицу `audit_events` в той же транзакции;
  - ошибки возвращаются в виде `{"error": "<КОД>", "detail": "<подробность>"}` (`400 VALIDATION`, `404 NOT_FOUND`, `409` конфликт, `422` бизнес-правило).

---

## 2. Подготовка к проверке

1. Прогоните сборку и тесты каждого проверяемого кандидата с нуля:
   ```bash
   ./gradlew -p N1 clean check
   ./gradlew -p N2 clean check
   ```
2. Посмотрите список затронутых файлов относительно `base/` (или прочитайте `N1.diff` / `N2.diff`):
   ```bash
   git diff --no-index --stat base N1
   git diff --no-index --stat base N2
   ```

---

## 3. Функциональные критерии приёмки (чёрный ящик: HTTP + БД)

### AC-1. Обратная совместимость базовых контрактов
- [ ] Новая организация после `POST /api/accounts` и в `GET /api/accounts/{id}`, `/suspend`, `/activate` содержит поле `"creditBalance": "0.00"`.
- [ ] Счёт без списания кредитов во всех ответах (`POST /api/subscriptions`, `GET /api/invoices/{id}`, `GET /api/accounts/{id}/invoices`, `/pay`, `/void`, `/close-period`) содержит `"creditApplied": "0.00"`, при этом `total == subtotal`.
- [ ] Существующие сценарии создания тарифов, подписок, учёта потребления, закрытия периода, оплаты и аудита работают без регрессий.

### AC-2. Пополнение, журнал и идемпотентность кредитного баланса
- [ ] **Валидация `POST /api/accounts/{id}/credits`** (`400 VALIDATION`, `detail` — имя первого ошибочного поля строго в порядке `idempotencyKey` → `amount` → `reason`):
  - пустой / слишком длинный (`> 64`) / невалидный `idempotencyKey` → `detail: "idempotencyKey"`;
  - `amount` `<= 0.00` (`"0.00"`, `"-5.00"`), нечисловой или с `> 2` знаками (`"10.125"`) → `detail: "amount"`;
  - пустой после `trim()` или длиннее `200` символов `reason` → `detail: "reason"`.
- [ ] Несуществующий `accountId` в `POST` и `GET /api/accounts/{id}/credits` возвращает `404 NOT_FOUND`.
- [ ] **Первое начисление** (`amount = "50.00"`, `reason = " SLA credit "`):
  - код `201`, `"type": "GRANT"`, `"amount": "50.00"`, `"balanceAfter": "50.00"`, `"referenceId": null`, `"reason": "SLA credit"`, `"replayed": false`;
  - `GET /api/accounts/{id}` показывает `"creditBalance": "50.00"`;
  - в `GET /api/audit-events?entityType=ACCOUNT&entityId={id}` записано событие `CREDITS_GRANTED`.
- [ ] **Идемпотентный повтор и исторический `balanceAfter`**:
  - если после первого начисления (`50.00`, ключ `k1`) начислили ещё `20.00` ключом `k2` (баланс стал `"70.00"`), то повтор запроса с ключом `k1` и теми же `amount`/`reason` возвращает **`200`**, `"replayed": true` и **исторический `"balanceAfter": "50.00"`**, а текущий баланс организации остаётся `"70.00"`.
- [ ] **Приоритет идемпотентности над статусом `SUSPENDED`**:
  - если организацию перевели в `SUSPENDED`, повтор уже существующего ключа `k1` возвращает **`200`** (`replayed: true`), а запрос с *новым* ключом `k3` отвергается с **`422 ACCOUNT_SUSPENDED`** (`detail: accountId`).
- [ ] Повтор существующего `idempotencyKey` с изменённым `amount` или `reason` возвращает **`409 IDEMPOTENCY_CONFLICT`** (`detail: idempotencyKey`).
- [ ] `GET /api/accounts/{id}/credits` возвращает все операции (`GRANT`, `PLAN_CHANGE_CREDIT`, `INVOICE_APPLIED`, `INVOICE_VOID_RESTORED`) в хронологическом порядке с `"replayed": false`.

### AC-3. Автозачёт кредитов в новых счетах и возврат при аннулировании (`void`)
- [ ] **Частичное покрытие**: при балансе `"30.00"` выпуск счёта на `"90.00"` создаёт счёт со статусом `OPEN`, `subtotal = "90.00"`, `creditApplied = "30.00"`, `total = "60.00"`, `paidAt = null`; баланс организации становится `"0.00"`, в журнале кредитов появляется `INVOICE_APPLIED` (`amount = "30.00"`, `referenceId = invoice.id`, `reason = "Applied to invoice " + invoice.id`), в аудите `ACCOUNT` — `CREDITS_APPLIED`.
- [ ] **Полное покрытие**: при балансе `"120.00"` выпуск счёта на `"90.00"` создаёт счёт сразу в статусе **`PAID`** с `subtotal = "90.00"`, `creditApplied = "90.00"`, `total = "0.00"`, `paidAt == issuedAt` (не `null`); остаток баланса организации — `"30.00"`.
- [ ] **Порядок списания при `close-period`**: если при закрытии периода одновременно формируются `OVERAGE` (например, `"20.00"`) и `RECURRING` следующего периода (`"90.00"`) при балансе `"25.00"`, то сначала полностью покрывается `OVERAGE` (`creditApplied = "20.00"`, `total = "0.00"`, статус `PAID`), а оставшиеся `"5.00"` идут в `RECURRING` (`creditApplied = "5.00"`, `total = "85.00"`, статус `OPEN`).
- [ ] **Возврат при `POST /api/invoices/{id}/void`**:
  - аннулирование `OPEN`-счёта с `creditApplied = "30.00"` переводит счёт в `VOID`, возвращает `"30.00"` на `creditBalance`, пишет в журнал кредитов `INVOICE_VOID_RESTORED` (`amount = "30.00"`, `referenceId = invoice.id`, `reason = "Restored from voided invoice " + invoice.id`) и событие аудита `ACCOUNT` / `CREDITS_RESTORED`;
  - попытка `void` на счёте, который при выпуске был полностью покрыт кредитами (он уже `PAID`), возвращает `422 INVOICE_NOT_OPEN` и баланс **не меняет**.

### AC-4. Пропорциональный перерасчёт (`quote` и `plan-change`) и финансовые исходы
- [ ] **Контрольная проверка № 1 — раздельное округление**:
  - Период `2027-03-01 .. 2027-04-01` (`totalDays = 31`), стартовый счёт оплачен (`PAID`), `effectiveAt = "2027-03-17T10:00:00Z"` (`effectiveDate = "2027-03-17"`, `remainingDays = 15`).
  - Переход с `1` места по `"11.00"` на `1` место по `"22.00"`:
    - `unusedCredit = "5.32"` (`11.00 × 15 / 31 = 5.3225…`);
    - `proratedCharge = "10.65"` (`22.00 × 15 / 31 = 10.6451…`);
    - `netAmount = "5.33"` (округление разности `(22 - 11) × 15 / 31` дало бы `"5.32"` — это дефект).
- [ ] **Контрольная проверка № 2 — именно `HALF_EVEN` на полукопеечной границе**:
  - Период `2027-04-01 .. 2027-05-01` (`totalDays = 30`), `effectiveDate = "2027-04-16"` (`remainingDays = 15`, доля ровно `0.5`).
  - Переход с `1` места по `"10.05"` на `1` место по `"20.07"`:
    - `unusedCredit = "5.02"` (`5.025` → к чётному `5.02`, а не `5.03` по `HALF_UP`);
    - `proratedCharge = "10.04"` (`10.035` → к чётному `10.04`);
    - `netAmount = "5.02"`.
- [ ] **Режим `POST /api/subscriptions/{id}/plan-change/quote` (`200`)**:
  - возвращает все 15 полей расчёта (`subscriptionId`, `fromPlanCode`, `toPlanCode`, `fromSeats`, `toSeats`, `effectiveDate`, `periodEnd`, `totalDays`, `remainingDays`, `unusedCredit`, `proratedCharge`, `netAmount`, `creditApplied`, `creditAdded`, `amountDue`);
  - не меняет подписку, `version`, баланс кредитов, список счетов, `GET /plan-changes` и `audit_events`.
- [ ] **Исход A — Доплата (`netAmount > 0.00`) в `POST /plan-change` (`201`)**:
  - выпускается счёт `kind = "PRORATION"` на период `[effectiveDate, periodEnd)` ровно из 2 строк в порядке:
    1. `type = "PRORATION_CREDIT"`, `description = "Unused time on plan " + fromPlanCode`, `quantity = remainingDays`, `unitPrice = currentPlan.basePrice`, `amount = "-" + unusedCredit`;
    2. `type = "PRORATION_CHARGE"`, `description = "Remaining time on plan " + toPlanCode`, `quantity = remainingDays`, `unitPrice = targetPlan.basePrice`, `amount = proratedCharge`;
  - если у организации был `creditBalance`, он автоматически списывается в `creditApplied` (при полном покрытии счёт сразу `PAID` с `paidAt = effectiveAt`, при частичном/нулевом — `OPEN` с `paidAt = null`);
  - в ответе `prorationInvoiceId` равен `id` выпущенного счёта, `creditAdded = "0.00"`.
- [ ] **Исход B — Возврат в кредиты (`netAmount < 0.00`) в `POST /plan-change` (`201`)**:
  - новый счёт **не создаётся** (`prorationInvoiceId = null`);
  - `creditApplied = "0.00"`, `amountDue = "0.00"`, `creditAdded = abs(netAmount)`;
  - `creditBalance` организации увеличивается на `creditAdded`, в `/credits` пишется `PLAN_CHANGE_CREDIT` (`referenceId = planChange.id`, `reason = "Proration credit for subscription " + subscriptionId`), в аудите `ACCOUNT` — `CREDITS_EARNED`.
- [ ] **Исход C — Нулевая разница (`netAmount == "0.00"`, например `2 × 30.00` → `3 × 20.00`)**:
  - подписка обновляет тариф и места, `prorationInvoiceId = null`, счёт не выпускается, баланс и журнал кредитов не меняются.
- [ ] **Последствия любой применённой смены**:
  - границы текущего периода `[periodStart, periodEnd)` остаются прежними;
  - `planCode` и `seats` подписки обновлены, `version` увеличен на `1`, записано событие аудита `SUBSCRIPTION` / `SUBSCRIPTION_PLAN_CHANGED`;
  - `GET /api/subscriptions/{id}/quota` и последующий `POST /close-period` сразу считают квоту и продление по новому `toPlanCode` и `toSeats`;
  - `GET /api/subscriptions/{id}/plan-changes` возвращает историю смен в порядке применения (`replayed: false`).

### AC-5. Строгий порядок проверок и матрица 12 отказов смены тарифа

Проверяющий сверяет, что при одновременном нарушении нескольких условий срабатывает **первое** правило из таблицы, а тонкие границы работают без ошибки на единицу:

| № | Сценарий / граничное условие | Ожидаемый ответ |
|---|---|---|
| 1 | Невалидное поле (`idempotencyKey` → `targetPlanCode` → `targetSeats` `0`/`10001` → `effectiveAt: ""` или мусор) | `400 VALIDATION`, `detail` — имя первого невалидного поля |
| 2 | Неизвестный `subscriptionId` | `404 NOT_FOUND`, `detail: subscriptionId` |
| 3 | Повтор применённого `(subscriptionId, idempotencyKey)` с тем же тарифом, местами и той же UTC-датой (либо с опущенным/`null` `effectiveAt`), **даже если подписка уже `PAUSED` или организация `SUSPENDED`** | `200`, сохранённый ответ с `"replayed": true` |
| 4 | Повтор применённого `(subscriptionId, idempotencyKey)` с другим тарифом, другими местами или другой UTC-датой `effectiveDate` | `409 IDEMPOTENCY_CONFLICT`, `detail: idempotencyKey` |
| 5 | Несуществующий `targetPlanCode` | `404 NOT_FOUND`, `detail` — `targetPlanCode` в верхнем регистре |
| 6 | Подписка в статусе `PAUSED` или `CANCELED` (для нового ключа или `/quote`) | `422 SUBSCRIPTION_NOT_ACTIVE`, `detail` — статус подписки |
| 7 | Организация подписки в статусе `SUSPENDED` | `422 ACCOUNT_SUSPENDED`, `detail: accountId` |
| 8 | Целевой тариф деактивирован (`active == false`) и `targetPlanCode != subscription.planCode` | `422 PLAN_INACTIVE`, `detail: targetPlanCode` |
| 8а | **Контроль архивного тарифа**: текущий тариф подписки деактивировали (`active == false`), запрос меняет только `targetSeats` при `targetPlanCode == subscription.planCode` | **`201` (для `/plan-change`) / `200` (для `/quote`) — разрешено** |
| 9 | Смена цикла `MONTHLY` ↔ `ANNUAL` | `422 CYCLE_CHANGE_NOT_SUPPORTED`, `detail: "<CUR>-><TARGET>"` |
| 10 | Тот же тариф (без учёта регистра) и то же число мест | `422 NO_EFFECTIVE_CHANGE`, `detail: subscriptionId` |
| 11 | `effectiveDate < periodStart` или **`effectiveDate == periodEnd`** (правая граница полуинтервала исключена; левая `effectiveDate == periodStart` разрешена и даёт `remainingDays == totalDays`) | `422 CHANGE_OUTSIDE_PERIOD`, `detail: effectiveDate` |
| 12 | У подписки есть хотя бы один счёт со статусом `OPEN` (счета `PAID` и `VOID` не мешают) | `422 UNPAID_INVOICE_EXISTS`, `detail` — `id` первого `OPEN`-счёта |
| 13 | Накопленный `usedUnits` за текущий период `> targetPlan.includedUnits * targetSeats` (**равенство `usedUnits == newQuota` разрешено**) | `422 QUOTA_ALREADY_EXCEEDED`, `detail` — строка с числом `usedUnits` |

---

## 4. Архитектурные и инженерные критерии (белый ящик: ревью кода)

### AC-6. Транзакционная атомарность
- [ ] Каждая пишущая операция (`grant credit`, `create subscription`, `close-period`, `void invoice`, `plan-change`) выполняется в рамках одной `@Transactional`-границы на уровне `application`.
- [ ] При отказе на любом шаге (например, конфликт версии подписки или отказ бизнес-правила после чтения баланса) в таблицах БД не остаётся ни списанных кредитов, ни сиротских счетов, ни событий аудита.

### AC-7. Защита от гонок (Concurrency Safety)
- [ ] **Нет небезопасного read-modify-write баланса в памяти Java**: изменение `credit_balance` в SQL защищено либо атомарным условным обновлением (`UPDATE accounts SET credit_balance = credit_balance - :delta WHERE id = :id AND credit_balance >= :delta` с проверкой числа обновлённых строк / пересчётом), либо пессимистической блокировкой строки организации (`SELECT ... FROM accounts WHERE id = :id FOR UPDATE`) внутри активной транзакции. Простой `findById` → вычитание в Java → безусловный `UPDATE SET credit_balance = :newVal` без блокировки строки позволяет двум потокам списать один и тот же баланс дважды (**Blocker**).
- [ ] **Гонка смены подписки**: обновление подписки проверяет оптимистическую версию (`WHERE id = :id AND version = :expectedVersion`) или блокирует строку `FOR UPDATE`; проигравший конкурирующий запрос не оставляет выпущенного счёта `PRORATION` или списанного кредита.
- [ ] **Гонка идемпотентного повтора**: уникальность `(account_id, idempotency_key)` для кредитов и `(subscription_id, idempotency_key)` для смен тарифа закреплена `UNIQUE`-ограничением в `schema.sql`, а при гонке двух одинаковых запросов перехват `DuplicateKeyException` перечитывает победившую запись и сверяет параметры (а не падает с HTTP `500`).

### AC-8. Архитектура, границы слоёв и чистота кода
- [ ] Пакет `domain` не содержит импортов `org.springframework.*`, `java.sql.*`, `jakarta.*`, `tools.jackson.*` / `com.fasterxml.jackson.*`.
- [ ] Контроллеры `adapter.web` тонкие: только маппинг HTTP-входа/выхода и выбор HTTP-статуса (`201` vs `200`), без бизнес-проверок и арифметики.
- [ ] Расчёт и цепочка проверок между `/plan-change/quote` и `/plan-change` переиспользуют единый код в `domain`/`application`, а не скопированы в два метода.
- [ ] Нигде для денег не используются `double`/`float`; для дат и времени не используются `LocalDate.now()` / `Instant.now()` в обход инъектированного `Clock` и не используется `java.sql.Timestamp` (сдвигающий UTC в локальную таймзону JVM).

### AC-9. Полнота тестов и актуальность документации
- [ ] Модульные тесты покрывают доменную математику proration (включая `HALF_EVEN`, отрицательные и нулевые дельты, границы дат и квот) и ветки отказов без поднятия Spring-контекста.
- [ ] Интеграционные тесты через реальный HTTP + SQL проверяют сквозные сценарии (начисление кредита → подписка с автосписанием → `void` с возвратом → оплата → mid-cycle смена → `close-period`), а также содержат многопоточный тест конкурентного списания кредитов / параллельной смены тарифа.
- [ ] `README.md` и `docs/operations.md` обновлены: описаны новые эндпоинты, новые таблицы/колонки `schema.sql` и новые типы событий `audit_events`.

---

## 5. Шаблон итогового заключения проверяющего

```markdown
## Вердикт по PR: [ПРИНЯТЬ / ВЕРНУТЬ НА ДОРАБОТКУ]

### Сводка по критериям
| Код | Критерий | Статус (PASS / FAIL) | Комментарий / доказательство |
|---|---|---|---|
| AC-1 | Обратная совместимость контрактов | | |
| AC-2 | Начисление, журнал и идемпотентность кредитов | | |
| AC-3 | Автозачёт кредитов в счетах и возврат при `void` | | |
| AC-4 | Математика proration (`HALF_EVEN`, раздельное округление, 3 исхода) | | |
| AC-5 | Порядок проверок и все 12 правил отказа / границ | | |
| AC-6 | Атомарность SQL-транзакций | | |
| AC-7 | Защита от гонок (`creditBalance`, `version`, `DuplicateKeyException`) | | |
| AC-8 | Чистота слоёв, отсутствие дублирования `/quote` и `/plan-change`, `Clock`/`Money` | | |
| AC-9 | Полнота unit + HTTP/SQL + concurrency тестов и актуальность документации | | |

### Найденные дефекты
1. **[Blocker | Major | Minor]** `путь/к/Файлу.java:строка` — описание проблемы, сценарий воспроизведения и ожидаемое поведение.
```
