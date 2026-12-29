# Logging

What the services log, in which form, where it goes, who reads it and how long it stays. The audit journals are records of the product and not logs, see [data-protection.md](data-protection.md). A new kind of line, a new destination or a new field goes here first.

## Destinations

Logs go to two places and nowhere else:

- **Console.** Every service writes one JSON object per line to stdout. In AWS, ECS ships it to the CloudWatch log group `/<env>/<task>`, locally `docker compose logs` shows it.
- **OTLP.** With `OTEL_EXPORTER_OTLP_ENDPOINT` set, `LogExport` adds an appender to Logback that sends each line through the logs API of OpenTelemetry to the collector, beside traces and metrics. Without the variable Spring Boot creates no exporter, and nothing leaves the process this way. Locally the collector is the one of `grafana/otel-lgtm` and stores logs in Loki.

No service writes log files. `migrator` has no exporter, its lines reach the console alone.

## Production

`app`, `worker`, `ops` and the CLI export over HTTPS to the collector of `infra/otel-collector`, an ECS service at `otel-collector.idp.internal:4318`, which they trust through the internal CA in `OTLP_TLS_CA` alone. `prod` and `staging` refuse an endpoint without TLS or without that CA (`TlsGuard`). The collector writes through the interface endpoints of the VPC:

| Signal | Store | Name |
|---|---|---|
| Lines of `idp.security` | CloudWatch Logs | `/<env>/otlp/security`, a stream per service |
| Other OTLP lines | CloudWatch Logs | `/<env>/otlp`, a stream per service |
| Metrics `idp.*` | CloudWatch metrics through the embedded metric format | Namespace `<env>`, dimension `service.name` and the tags of the metric. The EMF events stay in `/<env>/otlp/metrics` |
| Spans | X-Ray with Transaction Search | The log group `aws/spans` |
| Console of the collector | CloudWatch Logs | `/<env>/otel-collector` |
| Console of the egress proxy | CloudWatch Logs | `/<env>/egress-proxy` for a year: the host and the address of each connection of `worker` and why one was refused. Never a path, a token or a user, which stay inside TLS |
| Console of the canary, a Lambda | CloudWatch Logs | `/<env>/canary`, in plain text: the steps of a login of the synthetic user and the step that failed, neither its password nor its codes |

The services send metrics as deltas (`OTEL_EXPORTER_OTLP_METRICS_TEMPORALITY_PREFERENCE=delta`), as EMF takes them. Other metrics of Micrometer stop at the collector, each would cost a custom metric, and so does the histogram of request latency that `app` and `ops` export for the local dashboard.

The store is apart from the services. Their task roles deny every call of CloudWatch Logs, X-Ray and CloudWatch, and their execution roles, which ECS writes the console with, deny reading, shortening and deleting lines. The collector only appends to its three groups and denies the same, and only X-Ray writes `aws/spans`. Every log group has deletion protection, so a line leaves only when its retention ends, or after somebody with rights on the account turned the protection off, which CloudTrail records.

## Inventory

| Layer | Logger | What a line holds |
|---|---|---|
| Bus | `LoggerDecorator` | The message type, the outcome as `OK` or an exception class, the duration and the correlation. Never the message |
| Security events | `idp.security` | `event=throttle.rejected` with the scope, the dimension, the budget (`known`, `unknown` or `none`) and the tenant, one line per refusal. `event=product_token.refused` and `event=directory_token.refused` with the fault and the tenant, never the token. At `WARN`, `event=login.pressure` with the tenant, the budget and the steps, for the first refusal by a login budget of a tenant in an hour across all instances of `app`, which `LoginPressure` gates in memory and by a Valkey `SET NX` of one hour. With Valkey down no gate is claimed and the line is not written. When the journal entry and the event fail, the gate stays claimed for the hour, so the admins get no mail for that hour, and an `ERROR` line names the tenant and the class of the failure. `worker` mails each active admin of that tenant, in English, the failed logins of the hour up to the refusal and how many accounts they named, never a login or an address, and writes `event=login.pressure_mailed` with the tenant, the budget, the steps and the number of admins mailed. Its `processed_events` row commits only after the whole handler, so a send that fails partway goes back to the outbox, and the retry mails again the admins it reached before the failure. `event=saml.request_rejected` with the reason, the reference the user is shown and the tenant, and `event=saml.login_failed` with the same three, at `INFO`, for a login that ended without a Response after its request was taken. `event=ops.session_ended` with the operator ID, when `ops` drops a session whose operator is no longer active, whose passkeys or status changed after its login, or which passed its absolute end. `event=passkey.response_rejected` with the class of an exception WebAuthn4J threw on a passkey response outside its own exception types, of a user or of an operator. A refused operator login or enrolment is no line but a record `operator.login_refused` or `operator.enrolment_refused` of the operator journal, with its reason. `event=operator.enrolment_mailed` with the operator ID, since the operator journal takes no system actor. `event=operator.alert_mailed` with the event type, the fact, the ID of the change, the request or the operator and the number of operators mailed besides the security address, once per delivery of an alert |
| Failures | `Failures` | `event=failure`, where it surfaced (`http`, `outbox`, `job`), the failed job, whether TLS failed, and the class and frames of each cause. Never an exception text. A failed job logs only this line |
| Rolled back | `BusExceptionAdvice` | At `WARN`, `event=transaction_rolled_back` with the SQLSTATE of a deadlock or a serialization failure, which the request answers with 409. Never an exception text |
| Outbox | `OutboxDispatcher`, `IdempotentHandler` | The event ID and the attempt, a dead event, a skipped handler of a deleted tenant |
| Jobs | `TenantJobRunner`, the key jobs | The job and a lost lease, the tenant as a field of the line |
| Mail | `MailDispatcher` | The template and the user ID, or the operator ID of a mail to `ops`, never the address |
| Throttle | `ValkeyRateLimiter`, `LoginPressure` | That limits and gates are off and the class of the Valkey failure. At `ERROR`, a pressure the tenant journal did not take, with the tenant and the class of the failure |
| Migrator | `ReapplyErasuresJob` | How many tenants and users it erased again |
| Libraries | Spring, Tomcat, Hikari, Flyway, OpenSAML | Start, stop and pool state at `INFO`. No access log: the load balancer and the edge keep those |

Every line of a request or an event also carries `tenant_id` when it runs for a tenant and `correlation_id`. A request starts a correlation in `CorrelationFilter`, whatever the client sends, and the events it publishes keep it, so the lines of `worker` that handle them carry the same ID. Lines inside a span also carry `traceId` and `spanId`.

Personal data, passwords, codes, tokens and SAML messages never reach a line, a span or a metric: code logs types and IDs, and `Failures` drops exception texts. `UnexpectedErrorFilter` catches what a request throws before Tomcat would log it with its text. `NoPiiInLogsTest` runs logins, refusals, failures and a SAML login and finds none of them on the console, `TracingTest` checks the spans.

## Format

The console uses the ECS format of Spring Boot (`logging.structured.format.console: ecs`):

- `@timestamp` in ISO 8601 and UTC, with a `Z`.
- `log.level`, `log.logger`, `process.thread.name`, `service.name` from `spring.application.name`, `message`.
- The MDC fields as keys of their own: `tenant_id`, `correlation_id`, `traceId`, `spanId`.
- `error.type`, `error.message` and `error.stack_trace` when a library logs an exception.

The JSON encoder escapes line breaks and control characters, so a value cannot start a line of its own or forge a field. An OTLP record has the same message as its body, the MDC fields as attributes and the span as its context. `LogsTest` checks both.

## Traces

`app` consumes no trace context from requests (`management.tracing.propagation.consume` is empty): it faces the internet, and a client that sends `traceparent` would choose the trace IDs and, with the parent-based sampler, which requests are sampled. Every request of `app` starts its own trace, and the sampler keeps 10% of them by the default probability of Spring Boot. `ops` sits behind the VPN and `worker` takes no requests, so both keep the defaults. Locally `OTEL_TRACES_SAMPLER=parentbased_always_on` samples everything.

## Metrics and alerts

| Metric | Meaning | Alert |
|---|---|---|
| `idp.login.failures` by `factor` | A refused login step, the same refusals the journal records as `login.failed` | More than 100 a minute for 5 minutes |
| `idp.login.budget_exhausted` by `budget` and `steps` | A refusal by a login budget of a tenant, each one, and no tenant tag. The first of a tenant in an hour is the record `login.pressure` of its journal | Any, as `login-budget-exhausted` |
| `idp.security` lines with `event=throttle.rejected` | Refusals of Throttle, counted from the logs | More than 300 in 5 minutes |
| `idp.throttle.failures` | A failed call to Valkey, while limits are off | Any |
| `idp.failures` by `source` and `tls` | A failure no code handles | Any. With `tls=true` as a critical one of its own |
| `idp.outbox.lag` | How long the most overdue pending event has waited past its `available_at`. An event planned for later, as offboarding plans one 30 days ahead, does not count | Over 5 minutes, or no value |
| `idp.outbound.lag` | The same for the events that call services of customers, which have threads of their own. Apart, since a slow service would else raise the alarm that rolls a release back | None |
| `idp.outbox.dead` | Events that ran out of attempts | Any |
| `idp.saml.certificate.expiry` | The earliest end of a published signing certificate, in seconds since the epoch, refreshed hourly by `worker` | Less than 30 days left |

Metrics carry no tenant: hundreds of tenants would make a series each. `dev-tools/lgtm` provisions the dashboard and these alerts into the local Grafana. In AWS `modules/alarms` turns them into CloudWatch alarms on the namespace `<env>` with the same thresholds, which a load test on staging replaces with measured ones, and notifies the on-call engineers through SNS. The refusals of Throttle are counted by a metric filter on `/<env>/otlp/security`. The same module alarms on the metrics of AWS for the load balancers, ECS, RDS and ElastiCache, and passes on the events of RDS, ElastiCache and AWS Health, see `infra/terraform/README.md`.

## Audit of AWS

A CloudTrail trail records the management events of the account in every region into `/<env>/cloudtrail` and a bucket of its own, both kept a year. The log group has deletion protection, the trail only appends to it, and the bucket refuses deletes to everybody. Alarms on the trail fire on `Decrypt` by anybody but the task roles of `app`, `worker` and `recovery`, on key deletion outside `worker` and `recovery`, on a replaced key policy, on copying, sharing or exporting an RDS snapshot, on any call of the root user, on changes of IAM, and on changes of the trail, a log group, its retention or an alarm. `infra/terraform/README.md` lists them.

## Retention and access

| Data | Local | Production | Who reads it |
|---|---|---|---|
| Console lines | Until the container is recreated | 90 days | The on-call engineers of the platform, read only |
| OTLP logs | In the `idp-lgtm` volume until `make clean` | 90 days, lines of `idp.security` 1 year | The same, read only |
| Traces | As above | 14 days | The same |
| Metrics | As above | 15 months, the fixed retention of CloudWatch, at least the 13 an investigation needs | The same |
| CloudTrail events | None | 1 year | The same |

Nobody changes or deletes a stored line before its time, the store only expires them, see [Production](#production). The on-call engineers read through the policy `<env>-telemetry-read` of `modules/telemetry`, which reads and changes nothing else, and no other principal gets it. X-Ray also indexes 1% of the spans as trace summaries, which it keeps 30 days: they hold the same IDs and names as the spans. Admins of a tenant never see logs: their journal is the audit of their tenant. Logs hold IDs and no personal data, so the periods follow what an investigation needs and not an erasure.
