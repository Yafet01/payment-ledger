# Payment ledger

[![ci](https://github.com/Yafet01/payment-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/Yafet01/payment-ledger/actions/workflows/ci.yml)

A mobile-money ledger that keeps the right balance when the payment provider's messages arrive twice, late, out of order or never. Java 25, Spring Boot 4, PostgreSQL and React.

**[Break a payment yourself](https://payment-ledger-demo.onrender.com)**. The free host sleeps, so the first visit can take about a minute. Everything is simulated: no real money, provider or phone number is involved.

![Page showing a payment that timed out, then settled, with the ledger and the provider agreeing](docs/page.jpg)

## The problem

You ask a mobile-money provider to collect UGX 5,000 and the reply never comes. Did the customer pay? If you guess "no", you may charge them twice. If you guess "yes", you may give goods away. This project does neither: it records that it does not know, keeps asking with the same reference, and finally trusts the provider's statement.

## How it works

1. **Save first.** The payment and its reference are saved before the provider is called, so a crash cannot lose track of a request.
2. **Silence is "unknown", never "failed".** Only the provider can say that a payment failed.
3. **One set of rules.** Callbacks, status checks and statement lines all go through the [same state table](src/main/java/io/github/yafet01/paymentledger/ledger/PaymentRules.java), so they cannot disagree.
4. **The database guards the books.** Every entry must sum to zero, saved entries cannot be changed, and a payment cannot settle twice. These rules are in SQL ([entries](src/main/resources/db/migration/V1__ledger.sql), [payments](src/main/resources/db/migration/V2__payments.sql)), not in Java.
5. **The statement has the last word.** [Reconciliation](src/main/java/io/github/yafet01/paymentledger/ledger/Reconciliation.java) books every difference. Money it cannot explain goes to suspense, with a note for a person.

The fake provider runs in the same app but is only reached over HTTP. It has its own tables, which the ledger never reads. It chooses how to misbehave from the payer's number, so the ledger is never told that a test is running.

## Does it work?

The [main test](src/test/java/io/github/yafet01/paymentledger/PaymentFlowTest.java) sends random payments with random failures, reconciles some of them halfway through, then compares the ledger with the provider's own records. The balances must be equal, every entry must sum to zero, nothing may settle twice, and all money in suspense must be on the review list.

| Measured on 27 December 2026 | Result |
| --- | --- |
| Random payments sent (seed 2026, 13 provider behaviours) | 1,000 |
| Difference from the provider's balance after reconciling | UGX 0 |
| Payments settled twice | 0 |
| Whole suite of 54 tests, on a laptop | 1 min 34 s |

Run it yourself. It needs Java 25, Maven and Docker:

```
mvn verify
```

That sends 200 random payments and prints its seed. The results above came from:

```
mvn verify "-Dproof.payments=1000" "-Dproof.seed=2026"
```

The same seed gives the same payments and failures. Timing still varies between runs, because the callbacks are real HTTP requests.

## Run it

```
cd web && npm ci && npm run build && cd ..
mvn spring-boot:test-run
```

Then open http://localhost:8080. PostgreSQL starts in a container and is thrown away afterwards.

## Limits

- One currency, collections only, one provider. Payouts would come next, because that is where two requests can overspend one balance.
- The review list has no "resolved" button, and suspense money is not paid out or returned.
- Reconciliation runs when someone presses the button. A real system would run it every day.
- The demo has overall limits on sandboxes and payments, but none per visitor.

## Similar work

[Nkap](https://github.com/Deval123/nkap) is an open-source mobile-money gateway with a double-entry ledger and a misbehaving fake operator. It goes further, with real MTN and M-Pesa adapters. This project was designed separately and focuses on a public page you can break and a randomised check against the provider's own books.

[PLAN.md](PLAN.md) has the full design, and [docs/case-study.md](docs/case-study.md) covers the decisions behind it.
