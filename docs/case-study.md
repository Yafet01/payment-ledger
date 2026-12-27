# Case study: a ledger that admits what it does not know

## The question

Mobile-money integrations tend to fail in the same few ways: a reply times out, a callback comes twice, an old message lands after a new one. Can a small system go through all of them and still end with exactly the provider's balance? And can that be shown, not just claimed?

## Decisions

**"Unknown" is a real state.** A timeout tells you nothing about the money. The payment is marked unknown and the provider is asked again with the same reference. A new reference could charge the customer twice.

**The payment row is its own outbox.** The first plan had a separate outbox table for work to do after saving. It held nothing the payment did not already have, so the payment now carries its own "next check" time. Workers claim rows with `for update skip locked`, and a claim runs out by itself if the app stops halfway.

**The rules are in the database.** A balance check in Java protects one code path. A constraint checked at commit protects all of them. One case was easy to miss: adding a second, balanced pair of postings to an old entry passes the sum check but rewrites history. Each entry therefore remembers its transaction and accepts no postings from any other.

**The provider keeps separate books.** If the ledger and the fake provider shared a table, comparing them would prove nothing. They share an app because one free host is cheaper than two, but they only talk over HTTP.

**A wrong amount is not a payment.** If the customer pays UGX 4,500 of UGX 5,000, the ledger records what moved, holds it in suspense and asks a person.

**No Kafka.** One app with one database does not need a broker, and the books should not depend on one.

## Checking the checks

Tests that pass the first time deserve suspicion, so I put bugs in on purpose and ran them again:

| Deliberate bug | What caught it |
| --- | --- |
| No answer is treated as "failed" | The timeout and provider-down tests never reach "paid" |
| Reconciliation skips corrections for false payments | Our balance no longer equals the provider's |
| The guards against settling twice are removed | A payment settles twice |

A bigger run showed a speed limit, not a wrong balance. With 1,000 payments, the ledger did not finish within the test's 40-second wait. The worker took ten payments at a time and waited for the slowest, so a few timeouts held back everyone else. Taking fifty at a time made that run pass, but it only hid the problem.

A load test with separate visitors showed it again. A normal payment took 23 seconds to settle when somebody else had just sent 300 that time out, against 2 seconds alone. Two changes fixed it. The worker no longer waits for a batch, so a slow reply delays only its own payment. And it takes one due payment from each visitor before anybody's second, so nobody can fill the queue. The same payment now settles in under 3 seconds.

The same test let 102 payments into a sandbox that holds 100, because requests arriving together all counted before any of them had saved. They now take turns on the sandbox row, and exactly 100 get in. Killing the app and its database in the middle of payments left every balance right.

## What I would do next

Payouts, with money held before it is sent. Then a scheduled reconciliation, and a way for a person to resolve what is in suspense.
