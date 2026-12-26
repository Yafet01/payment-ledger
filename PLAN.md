# Payment ledger: plan

Written 26 December 2026 and updated as version 1 was built. Changes from the first plan are listed at the end.

## The idea

A service that collects mobile-money payments and keeps the books right when the provider sends callbacks twice, late, out of order or never. A public page lets a visitor cause one of those failures and watch the ledger recover.

**What an employer should learn from it:** I can design Spring Boot and PostgreSQL systems where money is never lost, invented or counted twice, and I can prove it with a test.

## What already exists

[Nkap](https://github.com/Deval123/nkap) is an open-source mobile-money gateway in Spring Boot with a double-entry ledger, an "unknown" payment state, a reconciler and a misbehaving fake operator. It is more complete than this project will be. Several small ledger demos also exist.

So this is not a new kind of tool, and the README should link to Nkap and say so. What this one offers instead:

1. **A live page anyone can break.** Nkap lists a merchant dashboard and a hosted service as things it is not.
2. **A proof, not a script.** Random failures, then a comparison with the provider's own separate records.
3. **Statement reconciliation you can see.** Each mismatch is shown with what the system did about it. Check how far Nkap goes here before claiming a difference.

Design from this plan, not from Nkap's code.

## Scope

**Version 1:** a customer pays a merchant (collections only), one fake provider, UGX only.

- Create a payment, safely repeatable
- Receive callbacks, and ask the provider when none arrives
- Double-entry ledger with balances worked out from its entries
- Statement reconciliation with a review list
- Public "break it" page

**Next:** payouts, with money held before sending. This is where two requests can overspend one balance.

**Not planned:** real money, the real MTN API, several currencies, several providers, user accounts.

## Design

One Spring Boot app with two separate packages, `ledger` and `provider` (the fake one). They talk only over HTTP, and the provider keeps **its own tables of what really happened**. If the two shared data, reconciliation would prove nothing.

**Stack:** Java 25, Spring Boot 4.2, PostgreSQL, Flyway, Testcontainers, React and TypeScript.

**Kafka is an optional last step.** The core uses PostgreSQL alone, because the books must not depend on a message broker, and a broker is a poor fit for free hosting.

### Rules

1. **A timeout means unknown, not failed.** Ask again with the same reference. Never retry with a new one.
2. Save our reference **before** calling the provider.
3. Never hold a database transaction open during a provider call.
4. Ledger entries are never edited. A mistake is fixed with a reversing entry.
5. Check each callback's signature, amount and currency before acting on it.
6. Anything unexplained goes to suspense or the review list. Nothing is dropped.

## Data model

Money is a whole number in minor units plus a currency. UGX has no decimals, so 5000 means UGX 5,000.

| Table | Holds | Key constraints |
|---|---|---|
| `sandbox` | One visitor's private copy of the demo | Every table below carries `sandbox_id`; expires after 24 hours |
| `account` | Provider float, merchant payable, fees, suspense | Unique (sandbox, code) |
| `payment` | Amount, state, next check time; its id is our reference | Unique (sandbox, idempotency key) |
| `journal_entry` | One financial event and its cause | Unique (payment, kind) and (statement line, kind), so nothing is booked twice; corrections are the exception |
| `posting` | One signed amount on one account | Postings in an entry sum to zero, checked by the database at commit; no edits; a committed entry accepts no more postings |
| `provider_event` | Everything the provider told us, and what we did with it | Unique hash of a callback's body; repeats raise a counter |
| `statement_line` | One row of the provider's statement | Unique (sandbox, provider transaction id) |
| `recon_run` | One reconciliation and both balances | |
| `review_item` | One mismatch or odd message, what the system did, and whether a person is needed | Unique (sandbox, subject, reason) |

Balances are not stored; they are the sum of an account's postings. Postings can only be deleted along with their whole sandbox, and only once it has expired; the database refuses anything else.

### Example entries

| Event | Provider float | Other account |
|---|---|---|
| Customer pays UGX 5,000 | +5,000 | Merchant payable −5,000 |
| Statement shows a UGX 100 fee | −100 | Fees +100 |
| Statement shows UGX 3,000 we cannot explain | +3,000 | Suspense −3,000 |

### Payment states

`CREATED` → `PENDING` or `UNKNOWN` → `SUCCEEDED`, `FAILED` or `REVIEW` (a different amount was paid)

| What arrives | Payment is open | Already succeeded | Already failed |
|---|---|---|---|
| Success | Settle and post | Count as duplicate | Settle and post (the money moved), add to review |
| Failure | Mark failed | Keep success, add to review | Count as duplicate |
| Timeout | Mark unknown, check again later | Ignore | Ignore |
| Success with the wrong amount | Post the real amount to suspense, move to `REVIEW` | Add to review | Post the real amount to suspense, add to review |

- **Callback before our request returns:** normal, because the reference is already saved. A slower reply must not overwrite a final state.
- **Unknown reference:** store the event and add it to review.
- **Provider has never heard of the payment:** send it again with the same reference.
- **Still no answer after the last check:** add to review. Never mark it failed by guessing.
- **Same idempotency key, different request:** reject with 409.

## Build order

Each step ends with a check that must pass before the next starts.

| # | Build | Done when |
|---|---|---|
| 1 | Skeleton, CI, deployed health page | The live page answers from the free host |
| 2 | Ledger tables and rules | The database refuses an unbalanced entry and an edited posting |
| 3 | Create-payment API | 50 identical requests at once create one payment |
| 4 | Fake provider with failure switches; callback handling | Every cell in the state table has a test |
| 5 | Checking unknown payments | A payment whose callback is dropped still settles |
| 6 | Statement and reconciliation | Each mismatch type is found and handled; a second run changes nothing |
| 7 | "Break it" page and sandboxes | Someone new can cause and understand a failure without help |
| 8 | README and case study, with measured results | Results can be reproduced with one command |
| 9 | Optional: Kafka relay, in Docker Compose and CI only | Killing the relay loses no events |

**Version 1 is steps 1 to 8.**

### The main test

Send random payments with callbacks duplicated, delayed, reordered, dropped or carrying the wrong amount. Run the checks and reconciliation. Then:

- every entry sums to zero;
- the provider float equals the provider's own records;
- no payment has settled twice;
- every unexplained shilling is in suspense with a review item.

Print the random seed so any failure can be replayed. Keep the CI run under a minute.

## Risks

- **Free hosting may be too small.** Render's free plan has 512 MB of memory and 0.1 CPU, which is tight for Spring Boot. Step 1 measured it: about 45 seconds for the first visit after a quiet spell, and 0.5 to 2.4 seconds once awake. Measure again at step 7; if it gets too slow, use the $7 a month plan or another host.
- **The free host sleeps after 15 minutes.** Scheduled jobs stop too, so overdue checks run at startup and the page has a "Reconcile now" button.
- **Growing too big.** Payouts and Kafka wait until version 1 is live.

## Before going online

- `java` fails in Git Bash on this machine: an Oracle entry in PATH comes before Temurin 25. Maven works, through `JAVA_HOME`.
- Pick the final name.

## Checked on 26 December 2026

- [Spring Boot 4.2 supports Java 17 to 27](https://docs.spring.io/spring-boot/system-requirements.html); the latest release is 4.2.1.
- Render [free plan limits](https://render.com/docs/free) and [plan sizes](https://render.com/docs/compute-plans).
- UGX has 0 decimals in the official ISO 4217 list.
- Nkap: README only. I did not run it or read its code.

## What changed while building

- **No outbox table.** The payment row holds its own next check time, which does the same job.
- **No request hash.** A repeated request is compared with the saved payment directly.
- **One review list.** Callbacks and reconciliation both write to it.
- **A `REVIEW` state** for payments where the wrong amount was paid.
- **Corrections move money to suspense.** When the statement disagrees with a settled payment, only the difference moves, and the first entry stays.
- **Removing old sandboxes** is guarded by a database rule, not a separate database user.
- **Kafka was left out.** Nothing in version 1 needs it.
