# subscription-billing

Сервис биллинга подписок и квот потребления для корпоративных клиентов: тарифные планы, организации, жизненный цикл
подписок, идемпотентный приём событий потребления, выставление и оплата счетов, кредитный баланс организации, смена
тарифа и числа мест внутри расчётного периода с пропорциональным перерасчётом (proration), транзакционный аудит.

Стек: Java 21, Gradle 8.14 (`./gradlew`), Spring Boot 4.0.7, Spring JDBC (`JdbcClient`), H2 (режим PostgreSQL), JUnit 6.

```bash
./gradlew test
./gradlew bootRun
```

Эксплуатационные параметры, схема таблиц и перечень событий аудита описаны в [`docs/operations.md`](docs/operations.md).

## Пакеты `com.example.billing`

| Пакет | Назначение | Разрешённые зависимости |
|---|---|---|
| `domain` | `Money`, `Plan`, `Account`, `Subscription`, `UsageRecord`, `Invoice`, `CreditEntry`, `CreditEntryType`, `PlanChange`, `Proration`, `AuditEvent`, `SubscriptionPolicy`, `InvoiceCalculator`, `ProrationCalculator` | нет |
| `application` | транзакционные сервисы, порты хранилищ, валидация входа, `BillingException` | `domain` |
| `adapter.persistence` | SQL-репозитории на `JdbcClient` поверх `schema.sql` | `application`, `domain` |
| `adapter.web` | HTTP-контроллеры, JSON-представления, маппинг ошибок | `application`, `domain` |
| `config` | сборка бинов инфраструктуры (`Clock`, `IdGenerator`, репозитории) и сервисов | `adapter`, `application`, `domain` |

## Инварианты и соглашения

- Деньги хранятся в `Money` (`NUMERIC(14, 2)`), всегда два десятичных знака, округление `HALF_EVEN`. В JSON денежные поля передаются строкой `"120.50"`; значения с числом дробных знаков больше двух отвергаются.
- Время читается только через бин `Clock` (UTC). Расчётный период подписки — полуинтервал дат `[periodStart, periodEnd)` в UTC: один календарный месяц для `MONTHLY` и один год для `ANNUAL`.
- У активной организации (`AccountStatus.ACTIVE`) одновременно допускается не более одной неотменённой подписки (`ACTIVE` или `PAUSED`).
- Стоимость периода по тарифу составляет `seats × basePrice`, включённая квота периода — `seats × includedUnits`. При создании подписки в той же транзакции выпускается счёт `RECURRING` (к нему автоматически применяется кредит, см. ниже).
- Приём потребления идемпотентен по паре `(subscriptionId, idempotencyKey)`: первая запись возвращает `201` (`replayed: false`), повтор с теми же `metric`, `units`, `recordedAt` — `200` (`replayed: true`), повтор с другими параметрами — `409 IDEMPOTENCY_CONFLICT`.
- Закрытие периода (`close-period`) доступно для `ACTIVE`-подписки при `today >= periodEnd` (UTC): при `usedUnits > seats × includedUnits` выпускается счёт `OVERAGE`, период подписки сдвигается вперёд с проверкой оптимистической версии `version`, выпускается счёт `RECURRING` следующего периода. Квота и закрытие периода всегда считаются по текущему (в том числе только что сменённому) тарифу и числу мест.
- Любой отказ возвращается в формате `{"error": "<КОД>", "detail": "<подробность>"}`: `400 VALIDATION` (`detail` — имя поля или `body`), `404 NOT_FOUND`, `409` конфликт уникальности или версии, `422` нарушение бизнес-правила. Если транзакция не дождалась блокировки строки или СУБД отклонила её из-за параллельного изменения, ответ — `409 CONCURRENT_MODIFICATION` с `detail: "transaction"`; ни одно изменение такой транзакции не сохраняется, запрос можно безопасно повторить с тем же `idempotencyKey`.

## Кредитный баланс

- У каждой организации есть `creditBalance` (`Money`, по умолчанию `"0.00"`), он возвращается во всех ответах с организацией. Баланс не бывает отрицательным; верхняя граница — `999999999999.99` (превышение — `422 CREDIT_BALANCE_LIMIT_EXCEEDED`, `detail` — `accountId`).
- Каждое движение баланса записывается в журнал `credit_entries` вместе с остатком после операции (`balanceAfter`). Типы записей: `GRANT` (ручное начисление), `PLAN_CHANGE_CREDIT` (кредит из отрицательного нетто смены тарифа, `referenceId` — id смены), `INVOICE_APPLIED` (списание в счёт, `referenceId` — id счёта), `INVOICE_VOID_RESTORED` (возврат при аннулировании, `referenceId` — id счёта). `amount` всегда положителен, направление задаёт тип; журнал возвращается в порядке записи.
- Ручное начисление идемпотентно по паре `(accountId, idempotencyKey)`. Поля проверяются в порядке `idempotencyKey` (формат ключа, 1..64 символа), `amount` (`> 0`, не более двух знаков), `reason` (после `trim` 1..200 символов), затем `404` для неизвестной организации. Первый вызов — `201` (`replayed: false`); повтор с той же суммой и тем же (после `trim`) `reason` — `200` с сохранённой записью, включая исторический `balanceAfter` (`replayed: true`); тот же ключ с другой суммой или причиной — `409 IDEMPOTENCY_CONFLICT` (`detail` — ключ). Для приостановленной организации новое начисление отклоняется `422 ACCOUNT_SUSPENDED` (`detail` — `accountId`), а повтор уже выполненного начисления по-прежнему возвращает `200`.
- К каждому новому счёту (`RECURRING` при создании подписки и закрытии периода, `OVERAGE`, `PRORATION`) в той же транзакции автоматически применяется `creditApplied = min(creditBalance, subtotal)`, и `total = subtotal − creditApplied`. При закрытии периода сначала выпускается `OVERAGE`, затем `RECURRING`, поэтому кредит в первую очередь покрывает перерасход. При `creditApplied > 0` пишется запись `INVOICE_APPLIED` с причиной `Applied to invoice <invoiceId>`. Счёт с `total = 0` сразу получает статус `PAID` и `paidAt = issuedAt`, иначе он выпускается `OPEN`.
- Оплатить или аннулировать можно только `OPEN`-счёт (`422 INVOICE_NOT_OPEN`). При аннулировании применённый к счёту кредит возвращается на баланс записью `INVOICE_VOID_RESTORED` с причиной `Restored from voided invoice <invoiceId>`.

## Смена тарифа и числа мест

`POST …/plan-change/quote` считает перерасчёт без изменений состояния, `POST …/plan-change` применяет его. Запрос: `{"idempotencyKey", "targetPlanCode", "targetSeats", "effectiveAt"}`, где `idempotencyKey` нужен только для применения, а `effectiveAt` (момент UTC) необязателен — по умолчанию текущее время; датой вступления в силу `effectiveDate` считается UTC-дата этого момента. Границы периода смена не сдвигает.

Проверки выполняются строго в таком порядке, срабатывает первая нарушенная:

1. `400 VALIDATION`: `idempotencyKey` (только при применении), `targetPlanCode`, `targetSeats` (`1..10000`), `effectiveAt` (пустая строка или некорректный момент).
2. `404 NOT_FOUND` — подписка не найдена.
3. Только при применении — идемпотентность по `(subscriptionId, idempotencyKey)`: если ключ уже использован и совпадают нормализованный код тарифа, число мест и UTC-дата `effectiveAt` (отсутствующий `effectiveAt` совпадает с любой датой), возвращается `200` с сохранённой сменой (`replayed: true`), иначе `409 IDEMPOTENCY_CONFLICT`.
4. `404 NOT_FOUND` — целевой тариф не найден (`detail` — нормализованный код).
5. `422 SUBSCRIPTION_NOT_ACTIVE` — подписка не `ACTIVE` (`detail` — статус).
6. `422 ACCOUNT_SUSPENDED` — организация приостановлена.
7. `422 PLAN_INACTIVE` — целевой тариф неактивен и отличается от текущего.
8. `422 CYCLE_CHANGE_NOT_SUPPORTED` — у тарифов разный цикл (`detail` вида `MONTHLY->ANNUAL`).
9. `422 NO_EFFECTIVE_CHANGE` — тот же тариф и то же число мест (`detail` — `subscriptionId`).
10. `422 CHANGE_OUTSIDE_PERIOD` — `effectiveDate` вне `[periodStart, periodEnd)` (`detail` — дата).
11. `422 UNPAID_INVOICE_EXISTS` — у подписки есть `OPEN`-счёт (`detail` — id первого из них по времени выпуска).
12. `422 QUOTA_ALREADY_EXCEEDED` — потребление текущего периода больше `target.includedUnits × targetSeats` (`detail` — израсходованные единицы).

Расчёт (`ChronoUnit.DAYS`, каждая сумма округляется `HALF_EVEN` до копеек отдельно):

```
totalDays      = days(periodStart, periodEnd)
remainingDays  = days(effectiveDate, periodEnd)
unusedCredit   = round(current.basePrice × currentSeats × remainingDays / totalDays)
proratedCharge = round(target.basePrice × targetSeats × remainingDays / totalDays)
netAmount      = proratedCharge − unusedCredit
```

- `netAmount > 0` — выпускается счёт `PRORATION` за `[effectiveDate, periodEnd)` с `issuedAt = effectiveAt` и двумя строками: `PRORATION_CREDIT` (`Unused time on plan <текущий>`, количество `remainingDays`, цена — текущий `basePrice`, сумма `−unusedCredit`) и `PRORATION_CHARGE` (`Remaining time on plan <целевой>`, цена — целевой `basePrice`, сумма `proratedCharge`). К счёту применяется кредит: `creditApplied = min(creditBalance, netAmount)`, `amountDue = netAmount − creditApplied`; при `amountDue = 0` счёт сразу `PAID` с `paidAt = effectiveAt`, иначе `OPEN`.
- `netAmount < 0` — счёт не выпускается, `creditAdded = |netAmount|` зачисляется на баланс записью `PLAN_CHANGE_CREDIT` с причиной `Proration credit for subscription <subscriptionId>`.
- `netAmount = 0` — меняются только тариф и места.

Пример: период `2027-05-01..2027-06-01` (31 день), переход с `PRO` (`40.00`, 3 места) на `ENT` (`100.00`, 4 места) с `2027-05-17` (осталось 15 дней): `unusedCredit = 58.06`, `proratedCharge = 193.55`, `netAmount = 135.49`.

Ответ расчёта: `{"subscriptionId", "fromPlanCode", "toPlanCode", "fromSeats", "toSeats", "effectiveDate", "periodEnd", "totalDays", "remainingDays", "unusedCredit", "proratedCharge", "netAmount", "creditApplied", "creditAdded", "amountDue"}`. Ответ применения и элементы истории дополнительно содержат `{"id", "idempotencyKey", "prorationInvoiceId", "appliedAt", "replayed"}`. При применении у подписки меняются `planCode` и `seats`, `version` увеличивается на 1; квота и следующее закрытие периода считаются уже по новому тарифу.

## Транзакции и параллельные запросы

- Начисление кредита, выпуск счёта с применением кредита, оплата и аннулирование счёта, закрытие периода и смена тарифа выполняются каждая в одной транзакции вместе с журналом кредита и аудитом: при любой ошибке не сохраняется ничего.
- Операции, меняющие деньги организации, берут блокировку строки организации (`SELECT … FOR UPDATE`) и выполняются для одной организации последовательно; блокировка всегда берётся первой (после чтения подписки), поэтому порядок блокировок един и взаимоблокировок нет. Ожидание ограничено `LOCK_TIMEOUT` (см. `docs/operations.md`).
- Дополнительно баланс обновляется сравнением с прочитанным значением (`compare-and-set`), статус счёта — только из ожидаемого (`OPEN`), подписка — с проверкой `version`, а в схеме стоят `CHECK`-ограничения `credit_balance >= 0` и `total = subtotal − credit_applied`. Поэтому баланс не уходит в минус, кредит не тратится дважды, а проигравшая гонку версий операция не оставляет ни счетов, ни движений баланса.

## HTTP API

| Метод и путь | Запрос | Ответ и коды отказа |
|---|---|---|
| `POST /api/plans` | `{"code", "name", "tier", "cycle", "basePrice", "includedUnits", "overageUnitPrice"}` | `201` тариф; `409 DUPLICATE_PLAN_CODE` |
| `GET /api/plans?activeOnly=false` | — | `200` список тарифов |
| `GET /api/plans/{code}` | — | `200` тариф; `404 NOT_FOUND` |
| `POST /api/plans/{code}/deactivate` | — | `200` деактивированный тариф |
| `POST /api/accounts` | `{"externalRef", "name"}` | `201` организация (с `creditBalance`); `409 DUPLICATE_EXTERNAL_REF` |
| `GET /api/accounts/{accountId}` | — | `200` организация; `404 NOT_FOUND` |
| `POST /api/accounts/{accountId}/suspend` | — | `200` организация (`SUSPENDED`) |
| `POST /api/accounts/{accountId}/activate` | — | `200` организация (`ACTIVE`) |
| `GET /api/accounts/{accountId}/invoices` | — | `200` счета организации по времени выпуска |
| `POST /api/accounts/{accountId}/credits` | `{"idempotencyKey", "amount", "reason"}` | `201` новая запись / `200` повтор: `{"id", "accountId", "type", "amount", "balanceAfter", "referenceId", "reason", "createdAt", "replayed"}`; `404 NOT_FOUND`; `409 IDEMPOTENCY_CONFLICT`; `422 ACCOUNT_SUSPENDED`, `CREDIT_BALANCE_LIMIT_EXCEEDED` |
| `GET /api/accounts/{accountId}/credits` | — | `200` журнал движений кредита в порядке записи; `404 NOT_FOUND` |
| `POST /api/subscriptions` | `{"accountId", "planCode", "seats", "startDate"}` | `201` `{"subscription", "initialInvoice"}`; `409 ACTIVE_SUBSCRIPTION_EXISTS`; `422 ACCOUNT_SUSPENDED`, `PLAN_INACTIVE` |
| `GET /api/subscriptions/{subscriptionId}` | — | `200` подписка |
| `POST /api/subscriptions/{subscriptionId}/pause` | — | `200` подписка; `422 SUBSCRIPTION_NOT_ACTIVE` |
| `POST /api/subscriptions/{subscriptionId}/resume` | — | `200` подписка; `422 SUBSCRIPTION_NOT_PAUSED` |
| `POST /api/subscriptions/{subscriptionId}/cancel` | — | `200` подписка; `422 SUBSCRIPTION_ALREADY_CANCELED` |
| `POST /api/subscriptions/{subscriptionId}/close-period` | — | `200` `{"subscription", "renewalInvoice", "overageInvoice"}`; `422 SUBSCRIPTION_NOT_ACTIVE`, `PERIOD_NOT_ENDED` |
| `POST /api/subscriptions/{subscriptionId}/usage` | `{"idempotencyKey", "metric", "units", "recordedAt"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`; `422 SUBSCRIPTION_NOT_ACTIVE`, `USAGE_OUTSIDE_PERIOD` |
| `GET /api/subscriptions/{subscriptionId}/usage` | — | `200` записи потребления подписки |
| `GET /api/subscriptions/{subscriptionId}/quota` | — | `200` снимок квоты текущего периода |
| `POST /api/subscriptions/{subscriptionId}/plan-change/quote` | `{"targetPlanCode", "targetSeats", "effectiveAt"}` | `200` расчёт перерасчёта без изменений; коды отказа — шаги 1, 2, 4–12 из раздела «Смена тарифа и числа мест» |
| `POST /api/subscriptions/{subscriptionId}/plan-change` | `{"idempotencyKey", "targetPlanCode", "targetSeats", "effectiveAt"}` | `201` применённая смена / `200` повтор; `409 IDEMPOTENCY_CONFLICT`, `CONCURRENT_MODIFICATION`; остальные коды — шаги 1–12 |
| `GET /api/subscriptions/{subscriptionId}/plan-changes` | — | `200` история смен подписки в порядке применения; `404 NOT_FOUND` |
| `GET /api/invoices/{invoiceId}` | — | `200` счёт со строками; все представления счёта содержат `subtotal`, `creditApplied`, `total` |
| `POST /api/invoices/{invoiceId}/pay` | — | `200` оплаченный счёт (`PAID`); `422 INVOICE_NOT_OPEN` |
| `POST /api/invoices/{invoiceId}/void` | — | `200` аннулированный счёт (`VOID`); `422 INVOICE_NOT_OPEN` |
| `GET /api/audit-events?entityType=…&entityId=…` | — | `200` события аудита сущности в порядке записи |
