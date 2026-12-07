# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000` | Встроенная БД H2 в режиме совместимости с PostgreSQL; `LOCK_TIMEOUT` (мс) ограничивает ожидание блокировки строки организации, по истечении запрос получает `409 CONCURRENT_MODIFICATION` (`detail: "transaction"`) и полностью откатывается |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `always` | Применение DDL из `classpath:schema.sql` при старте контекста |

## Реляционная схема (`src/main/resources/schema.sql`)

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)`, `CHECK (credit_balance >= 0)` | Организации-клиенты, их статус (`ACTIVE`, `SUSPENDED`) и кредитный баланс `credit_balance` (по умолчанию `0`); строка организации — точка блокировки (`SELECT … FOR UPDATE`) для всех денежных операций организации |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `FOREIGN KEY (subscription_id, account_id)`, `CHECK (credit_applied >= 0)`, `CHECK (total >= 0)`, `CHECK (total = subtotal - credit_applied)` | Выставленные счета (`RECURRING`, `OVERAGE`, `PRORATION`), применённый к ним кредит `credit_applied` и статус (`OPEN`, `PAID`, `VOID`); `seq` задаёт порядок счетов с одинаковым `issued_at` |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` (для `PRORATION` — `PRORATION_CREDIT` с отрицательной суммой и `PRORATION_CHARGE`) |
| `credit_entries` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (account_id, idempotency_key)`, `FOREIGN KEY (account_id)`, `CHECK (amount > 0)`, `CHECK (balance_after >= 0)` | Журнал движений кредитного баланса (`GRANT`, `PLAN_CHANGE_CREDIT`, `INVOICE_APPLIED`, `INVOICE_VOID_RESTORED`) с остатком после операции; ключ идемпотентности заполнен только у `GRANT` |
| `plan_changes` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (subscription_id, idempotency_key)`, `FOREIGN KEY (subscription_id, from_plan_code, to_plan_code, proration_invoice_id)` | Применённые смены тарифа и мест со всеми величинами перерасчёта и ссылкой на счёт `PRORATION` (если он выпущен) |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |

## События аудита

| `entity_type` | `event_type` | Когда записывается |
|---|---|---|
| `ACCOUNT` | `ACCOUNT_CREATED` | Создание организации |
| `ACCOUNT` | `ACCOUNT_SUSPENDED` | Перевод активной организации в `SUSPENDED` |
| `ACCOUNT` | `ACCOUNT_ACTIVATED` | Возврат приостановленной организации в `ACTIVE` |
| `SUBSCRIPTION` | `SUBSCRIPTION_CREATED` | Оформление новой подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_PAUSED` | Приостановка активной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_RESUMED` | Возобновление приостановленной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_CANCELED` | Отмена подписки |
| `ACCOUNT` | `CREDITS_GRANTED` | Ручное начисление кредита (`entryId=…,type=GRANT,amount=…,balanceAfter=…`) |
| `ACCOUNT` | `CREDITS_APPLIED` | Списание кредита в счёт при его выпуске (`…,type=INVOICE_APPLIED,…,referenceId=<invoiceId>`) |
| `ACCOUNT` | `CREDITS_RESTORED` | Возврат кредита при аннулировании счёта (`…,type=INVOICE_VOID_RESTORED,…,referenceId=<invoiceId>`) |
| `ACCOUNT` | `CREDITS_EARNED` | Зачисление кредита из отрицательного нетто смены тарифа (`…,type=PLAN_CHANGE_CREDIT,…,referenceId=<planChangeId>`) |
| `SUBSCRIPTION` | `PERIOD_CLOSED` | Закрытие расчётного периода и переход к следующему |
| `SUBSCRIPTION` | `SUBSCRIPTION_PLAN_CHANGED` | Смена тарифа и/или числа мест (`planChangeId=…,plan=A->B,seats=n->m,effectiveDate=…`) |
| `INVOICE` | `INVOICE_ISSUED` | Выпуск счёта (`kind=RECURRING`, `OVERAGE` или `PRORATION`, `total` — после применения кредита); счёт, полностью покрытый кредитом, выпускается сразу `PAID` без отдельного `INVOICE_PAID` |
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |

## Транзакции и блокировки

- Каждая денежная операция (начисление кредита, создание подписки, закрытие периода, смена тарифа, оплата и аннулирование счёта) выполняется в одной транзакции вместе с журналом `credit_entries` и записями `audit_events`; при любой ошибке откатывается всё.
- До любых изменений операция блокирует строку организации в `accounts` (`SELECT … FOR UPDATE`) и перечитывает подписку или счёт уже под этой блокировкой, поэтому операции одной организации идут последовательно, а разные организации не мешают друг другу. Других блокировок до неё операция не берёт, так что порядок блокировок един и взаимоблокировки исключены.
- Как дополнительная защита, `credit_balance` обновляется сравнением с прочитанным значением, статус счёта — только из `OPEN`, подписка — с проверкой `version`. Если условие не выполнено, ответ — `409 CONCURRENT_MODIFICATION`, ничего не сохраняется.
- Ожидание блокировки ограничено `LOCK_TIMEOUT`; при его истечении или другом отказе СУБД из-за параллельного доступа ответ — `409 CONCURRENT_MODIFICATION` с `detail: "transaction"`. Запросы с `idempotencyKey` можно повторять: незавершённая операция не оставляет записи с этим ключом.
