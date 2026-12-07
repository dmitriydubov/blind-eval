# subscription-billing

Сервис биллинга подписок и квот потребления для корпоративных клиентов: тарифные планы, организации и их кредитный
баланс, жизненный цикл подписок, смена тарифа и числа мест внутри расчётного периода, идемпотентный приём событий
потребления, выставление и оплата счетов с зачётом кредита, транзакционный аудит.

Стек: Java 21, Gradle 8.14 (`./gradlew`), Spring Boot 4.0.7, Spring JDBC (`JdbcClient`), H2 (режим PostgreSQL), JUnit 6.

```bash
./gradlew test
./gradlew bootRun
```

Эксплуатационные параметры, схема таблиц и перечень событий аудита описаны в [`docs/operations.md`](docs/operations.md).

## Пакеты `com.example.billing`

| Пакет | Назначение | Разрешённые зависимости |
|---|---|---|
| `domain` | `Money`, `Plan`, `Account`, `Subscription`, `UsageRecord`, `Invoice`, `CreditEntry`, `PlanChange`, `AuditEvent`, `SubscriptionPolicy`, `InvoiceCalculator`, `CreditPolicy`, `ProrationCalculator` | нет |
| `application` | транзакционные сервисы, журнал кредитов и выпуск счетов с зачётом, проверки смены тарифа, порты хранилищ, валидация входа, `BillingException` | `domain` |
| `adapter.persistence` | SQL-репозитории на `JdbcClient` поверх `schema.sql` | `application`, `domain` |
| `adapter.web` | HTTP-контроллеры, JSON-представления, маппинг ошибок | `application`, `domain` |
| `config` | сборка бинов инфраструктуры (`Clock`, `IdGenerator`, репозитории) и сервисов | `adapter`, `application`, `domain` |

## Инварианты и соглашения

- Деньги хранятся в `Money` (`NUMERIC(14, 2)`), всегда два десятичных знака, округление `HALF_EVEN`. В JSON денежные поля передаются строкой `"120.50"`; значения с числом дробных знаков больше двух отвергаются. Строка суммы длиннее 64 символов и сумма шире 12 целых разрядов (`NUMERIC(14, 2)`) не разбираются и не сохраняются: ответ `500`, как при переполнении хранилища.
- Время читается только через бин `Clock` (UTC). Расчётный период подписки — полуинтервал дат `[periodStart, periodEnd)` в UTC: один календарный месяц для `MONTHLY` и один год для `ANNUAL`.
- У активной организации (`AccountStatus.ACTIVE`) одновременно допускается не более одной неотменённой подписки (`ACTIVE` или `PAUSED`).
- Стоимость периода по тарифу составляет `seats × basePrice`, включённая квота периода — `seats × includedUnits`. При создании подписки в той же транзакции выпускается счёт `RECURRING`: в статусе `OPEN` или сразу `PAID`, если кредитный баланс покрыл всю сумму.
- Кредитный баланс организации `creditBalance` неотрицателен, по умолчанию `0.00`. Каждый новый счёт (`RECURRING`, `OVERAGE`, `PRORATION`) при выпуске списывает `creditApplied = min(creditBalance, subtotal)`, `total = subtotal - creditApplied`; счёт с `total` `0.00` выпускается `PAID` с `paidAt = issuedAt`, иначе `OPEN`. При закрытии периода кредит списывается сначала в `OVERAGE`, затем в `RECURRING`, статус организации на зачёт не влияет. Аннулирование `OPEN`-счёта возвращает его `creditApplied` на баланс в той же транзакции; `creditApplied` и `total` аннулированного счёта не меняются.
- Каждое движение баланса пишется в журнал кредитов: `GRANT` (ручное начисление), `INVOICE_APPLIED` (зачёт в счёт), `INVOICE_VOID_RESTORED` (возврат при аннулировании), `PLAN_CHANGE_CREDIT` (возврат при смене тарифа). Журнал хранит сумму, остаток после движения, ссылку на счёт или смену и причину; `GET` возвращает записи в порядке совершения.
- Ручное начисление идемпотентно по паре `(accountId, idempotencyKey)`: ключ обрезается по краям и различает регистр; повтор с той же суммой (сравнение по значению: `50`, `5E+1`, `50.00`) и той же причиной после `trim()` возвращает `200` с сохранённой записью, иначе `409 IDEMPOTENCY_CONFLICT` с ключом в `detail`. Длина причины — от 1 до 200 символов, символ считается кодовой точкой Unicode: эмодзи вне BMP — одна кодовая точка, составной эмодзи (с модификатором тона или ZWJ) — несколько. Порядок отказов: поля тела (`idempotencyKey`, `amount`, `reason`) → `404` → повтор → `422 ACCOUNT_SUSPENDED`.
- Смена тарифа или числа мест действует с UTC-даты `effectiveAt` (по умолчанию — время сервиса) внутри окна смены `[max(periodStart, effectiveDate последней применённой смены подписки), periodEnd)`, границы периода не сдвигаются. Нижняя граница окна — дата действия последней смены, а не момент её применения: дни до неё оплачены по прежнему тарифу, и перерасчёт с более ранней даты пересчитал бы их по текущему тарифу, по которому они не оплачивались. Перерасчёт по дням: `unusedCredit` и `proratedCharge` — стоимость периода старого и нового тарифа × `remainingDays / totalDays`, каждая округляется `HALF_EVEN` до копейки отдельно; `netAmount = proratedCharge - unusedCredit`. Доплата выпускает счёт `PRORATION` на `[effectiveDate, periodEnd)` с выпуском в момент `effectiveAt`, возврат зачисляет `|netAmount|` на баланс, нулевая разница меняет только тариф и места. Подписка получает новый тариф, места и следующую версию `version`; квота и следующее закрытие периода считаются по ним.
- Порядок отказов смены тарифа (у расчёта `/quote` нет проверки повтора): поля тела (`idempotencyKey`, `targetPlanCode`, `targetSeats` от 1 до 10000, `effectiveAt`) → `404` подписки → повтор ключа по `(subscriptionId, idempotencyKey)` → `404` тарифа → `422 SUBSCRIPTION_NOT_ACTIVE` → `ACCOUNT_SUSPENDED` → `PLAN_INACTIVE` (архивный тариф допустим только как текущий) → `CYCLE_CHANGE_NOT_SUPPORTED` → `NO_EFFECTIVE_CHANGE` → `CHANGE_OUTSIDE_PERIOD` (UTC-дата смены вне окна смены, `detail` — эта дата) → `UNPAID_INVOICE_EXISTS` (самый ранний открытый счёт) → `QUOTA_ALREADY_EXCEEDED` (потребление периода больше новой квоты). Повтор совпадает, если совпали нормализованный код, места и UTC-дата (опущенный `effectiveAt` совпадает с любой датой), и возвращает сохранённый результат даже после изменений подписки, тарифа или организации. Идентификатор вне формата ключа в пути новых эндпоинтов даёт `404`.
- Начисление кредита, создание подписки, закрытие периода, аннулирование счёта, смена тарифа, приостановка и активация организации первыми в транзакции блокируют строку организации, затем перечитывают подписку или блокируют строку счёта; оплата блокирует строку счёта. Пауза, возобновление и отмена подписки организацию не блокируют и меняют подписку с проверкой версии `version`. Отказ откатывает транзакцию целиком. Ожидание блокировки дольше тайм-аута хранилища и взаимная блокировка возвращаются как `500`.
- Приём потребления идемпотентен по паре `(subscriptionId, idempotencyKey)`: первая запись возвращает `201` (`replayed: false`), повтор с теми же `metric`, `units`, `recordedAt` — `200` (`replayed: true`), повтор с другими параметрами — `409 IDEMPOTENCY_CONFLICT`.
- Закрытие периода (`close-period`) доступно для `ACTIVE`-подписки при `today >= periodEnd` (UTC): при `usedUnits > seats × includedUnits` выпускается счёт `OVERAGE`, период подписки сдвигается вперёд с проверкой оптимистической версии `version`, выпускается счёт `RECURRING` следующего периода.
- Любой отказ возвращается в формате `{"error": "<КОД>", "detail": "<подробность>"}`: `400 VALIDATION` (`detail` — имя поля или `body`), `404 NOT_FOUND`, `409` конфликт уникальности или версии, `422` нарушение бизнес-правила.

## HTTP API

| Метод и путь | Запрос | Ответ и коды отказа |
|---|---|---|
| `POST /api/plans` | `{"code", "name", "tier", "cycle", "basePrice", "includedUnits", "overageUnitPrice"}` | `201` тариф; `409 DUPLICATE_PLAN_CODE` |
| `GET /api/plans?activeOnly=false` | — | `200` список тарифов |
| `GET /api/plans/{code}` | — | `200` тариф; `404 NOT_FOUND` |
| `POST /api/plans/{code}/deactivate` | — | `200` деактивированный тариф |
| `POST /api/accounts` | `{"externalRef", "name"}` | `201` организация с `creditBalance`; `409 DUPLICATE_EXTERNAL_REF` |
| `GET /api/accounts/{accountId}` | — | `200` организация; `404 NOT_FOUND` |
| `POST /api/accounts/{accountId}/suspend` | — | `200` организация (`SUSPENDED`) |
| `POST /api/accounts/{accountId}/activate` | — | `200` организация (`ACTIVE`) |
| `GET /api/accounts/{accountId}/invoices` | — | `200` счета организации по времени выпуска |
| `POST /api/accounts/{accountId}/credits` | `{"idempotencyKey", "amount", "reason"}` | `201` запись журнала `{"id", "accountId", "type", "amount", "balanceAfter", "referenceId", "reason", "createdAt", "replayed"}` / `200` повтор; `404 NOT_FOUND`; `409 IDEMPOTENCY_CONFLICT`; `422 ACCOUNT_SUSPENDED` |
| `GET /api/accounts/{accountId}/credits` | — | `200` журнал кредитов в порядке совершения; `404 NOT_FOUND` |
| `POST /api/subscriptions` | `{"accountId", "planCode", "seats", "startDate"}` | `201` `{"subscription", "initialInvoice"}`; `409 ACTIVE_SUBSCRIPTION_EXISTS`; `422 ACCOUNT_SUSPENDED`, `PLAN_INACTIVE` |
| `GET /api/subscriptions/{subscriptionId}` | — | `200` подписка |
| `POST /api/subscriptions/{subscriptionId}/pause` | — | `200` подписка; `422 SUBSCRIPTION_NOT_ACTIVE` |
| `POST /api/subscriptions/{subscriptionId}/resume` | — | `200` подписка; `422 SUBSCRIPTION_NOT_PAUSED` |
| `POST /api/subscriptions/{subscriptionId}/cancel` | — | `200` подписка; `422 SUBSCRIPTION_ALREADY_CANCELED` |
| `POST /api/subscriptions/{subscriptionId}/close-period` | — | `200` `{"subscription", "renewalInvoice", "overageInvoice"}`; `422 SUBSCRIPTION_NOT_ACTIVE`, `PERIOD_NOT_ENDED` |
| `POST /api/subscriptions/{subscriptionId}/plan-change/quote` | `{"targetPlanCode", "targetSeats", "effectiveAt"}` | `200` расчёт `{"subscriptionId", "fromPlanCode", "toPlanCode", "fromSeats", "toSeats", "effectiveDate", "periodEnd", "totalDays", "remainingDays", "unusedCredit", "proratedCharge", "netAmount", "creditApplied", "creditAdded", "amountDue"}` без записи в хранилище; отказы — по порядку проверок выше |
| `POST /api/subscriptions/{subscriptionId}/plan-change` | `{"idempotencyKey", "targetPlanCode", "targetSeats", "effectiveAt"}` | `201` смена (поля расчёта и `id`, `idempotencyKey`, `prorationInvoiceId`, `appliedAt`, `replayed`) / `200` повтор; `409 IDEMPOTENCY_CONFLICT`, `CONCURRENT_MODIFICATION`; отказы — по порядку проверок выше |
| `GET /api/subscriptions/{subscriptionId}/plan-changes` | — | `200` применённые смены в порядке применения; `404 NOT_FOUND` |
| `POST /api/subscriptions/{subscriptionId}/usage` | `{"idempotencyKey", "metric", "units", "recordedAt"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`; `422 SUBSCRIPTION_NOT_ACTIVE`, `USAGE_OUTSIDE_PERIOD` |
| `GET /api/subscriptions/{subscriptionId}/usage` | — | `200` записи потребления подписки |
| `GET /api/subscriptions/{subscriptionId}/quota` | — | `200` снимок квоты текущего периода |
| `GET /api/invoices/{invoiceId}` | — | `200` счёт со строками и `creditApplied` |
| `POST /api/invoices/{invoiceId}/pay` | — | `200` оплаченный счёт (`PAID`); `422 INVOICE_NOT_OPEN` |
| `POST /api/invoices/{invoiceId}/void` | — | `200` аннулированный счёт (`VOID`), списанный в него кредит возвращается на баланс; `422 INVOICE_NOT_OPEN` |
| `GET /api/audit-events?entityType=…&entityId=…` | — | `200` события аудита сущности в порядке записи |
