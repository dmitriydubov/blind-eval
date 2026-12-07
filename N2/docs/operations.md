# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | Встроенная БД H2 в режиме совместимости с PostgreSQL |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `always` | Применение DDL из `classpath:schema.sql` при старте контекста |

## Реляционная схема (`src/main/resources/schema.sql`)

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)`, `CHECK (credit_balance >= 0)` | Организации-клиенты, их статус (`ACTIVE`, `SUSPENDED`) и кредитный баланс `credit_balance` (по умолчанию `0`) |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `FOREIGN KEY (subscription_id, account_id)`, `CHECK (credit_applied >= 0 AND total >= 0 AND total = subtotal - credit_applied)` | Выставленные счета (`RECURRING`, `OVERAGE`, `PRORATION`), списанный в них кредит `credit_applied` и статус (`OPEN`, `PAID`, `VOID`) |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` |
| `credit_entries` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (account_id)`, `UNIQUE (account_id, idempotency_key)`, `CHECK (amount > 0 AND balance_after >= 0)` | Журнал движений кредитного баланса (`GRANT`, `INVOICE_APPLIED`, `INVOICE_VOID_RESTORED`, `PLAN_CHANGE_CREDIT`); ключ идемпотентности есть только у `GRANT`, порядок — по `seq`; `reason` — `VARCHAR(400)`, чтобы вместить 200 символов вне BMP |
| `plan_changes` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (subscription_id)`, `FOREIGN KEY (proration_invoice_id)`, `UNIQUE (subscription_id, idempotency_key)` | Применённые смены тарифа и мест с полным результатом перерасчёта; порядок — по `seq` |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |

## События аудита

| `entity_type` | `event_type` | Когда записывается |
|---|---|---|
| `ACCOUNT` | `ACCOUNT_CREATED` | Создание организации |
| `ACCOUNT` | `ACCOUNT_SUSPENDED` | Перевод активной организации в `SUSPENDED` |
| `ACCOUNT` | `ACCOUNT_ACTIVATED` | Возврат приостановленной организации в `ACTIVE` |
| `ACCOUNT` | `CREDITS_GRANTED` | Ручное начисление кредита; данные `amount=…,balanceAfter=…` |
| `ACCOUNT` | `CREDITS_APPLIED` | Зачёт кредита в новый счёт; данные `invoiceId=…,amount=…,balanceAfter=…` |
| `ACCOUNT` | `CREDITS_RESTORED` | Возврат кредита при аннулировании счёта; данные `invoiceId=…,amount=…,balanceAfter=…` |
| `ACCOUNT` | `CREDITS_EARNED` | Возврат разницы при смене тарифа на баланс; данные `planChangeId=…,amount=…,balanceAfter=…` |
| `SUBSCRIPTION` | `SUBSCRIPTION_CREATED` | Оформление новой подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_PAUSED` | Приостановка активной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_RESUMED` | Возобновление приостановленной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_CANCELED` | Отмена подписки |
| `SUBSCRIPTION` | `PERIOD_CLOSED` | Закрытие расчётного периода и переход к следующему |
| `SUBSCRIPTION` | `SUBSCRIPTION_PLAN_CHANGED` | Смена тарифа или числа мест; данные `fromPlan=…,toPlan=…,fromSeats=…,toSeats=…,effectiveDate=…,netAmount=…` |
| `INVOICE` | `INVOICE_ISSUED` | Выпуск счёта (`RECURRING`, `OVERAGE` или `PRORATION`); данные `kind=…,total=…`, `total` — после зачёта кредита. Счёт, выпущенный сразу `PAID`, других событий не получает |
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |

## Блокировки и транзакции

Начисление кредита, создание подписки, закрытие периода, аннулирование счёта, смена тарифа, приостановка и активация
организации идут каждая одной транзакцией и первыми блокируют строку организации (`SELECT … FOR UPDATE`), затем
перечитывают подписку или блокируют строку счёта; порядок блокировок везде один: организация → подписка → счёт. Оплата
блокирует только строку счёта. Параллельные начисления, зачёты, возвраты и смены одной организации выполняются по
очереди, поэтому записи журналов `credit_entries` и `plan_changes` по `seq` идут в порядке совершения. Пауза,
возобновление и отмена подписки организацию не блокируют: проигравший гонку версии подписки получает
`409 CONCURRENT_MODIFICATION`, транзакция откатывается целиком. Тайм-аут ожидания блокировки — значение H2 по умолчанию
(2000 мс, в URL хранилища не задаётся); тайм-аут и взаимная блокировка возвращаются как `500`.
