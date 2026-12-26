# Payment ledger

Collects simulated mobile-money payments and keeps the books right when the provider's callbacks arrive twice, late, out of order or never. No real money or provider is involved.

**Status:** step 2 of [the plan](PLAN.md). The [ledger tables](src/main/resources/db/migration/V1__ledger.sql) and their rules exist; nothing creates payments yet.

## Run it

Needs Java 25, Maven and Docker.

```
mvn spring-boot:test-run
```

This starts the app and a throwaway PostgreSQL. Then open http://localhost:8080/actuator/health.

## Test it

```
mvn verify
```
