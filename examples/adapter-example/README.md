# Independent audit adapter example

[AuditAdapter](src/main/java/org/relay/example/AuditAdapter.java) implements the public `DeliveryAdapter` interface using only `relay-adapter-api` at runtime. It sends the supplied frozen request once, acknowledges HTTP 204 and classifies other returned statuses as terminal. It neither retries nor owns persistence.

```sh
# From the repository root; JDK 21 required.
./mvnw --batch-mode --no-transfer-progress -pl examples/adapter-example -am test
```

[AuditAdapterTest](src/test/java/org/relay/example/AuditAdapterTest.java) checks the adapter's distinct acknowledgement policy, preserved request and single transport call. This module is compiled/tested in the root reactor but is **not a dependency of the default Relay application** and creates no deployed audit service.

To turn it into an active integration, add a deterministic `RequestPreparer` with matching ID/version (`audit-webhook`, `1`), register both beans in the application, add a validated route and configure a receiver address. A third destination needs an explicit worker configuration change. The [extension guide](../../docs/adapters/README.md) describes those steps and receiver idempotency requirements.
