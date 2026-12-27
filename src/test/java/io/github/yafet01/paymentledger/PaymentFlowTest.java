package io.github.yafet01.paymentledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

/** Runs the real app over HTTP against the misbehaving provider, five times faster than the demo. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "demo.time-unit=200ms")
class PaymentFlowTest {

	private static final int BEHAVIOURS = 13;

	private static final int SILENT = 9;

	@Autowired
	SelfClient client;

	@Autowired
	SharedKey key;

	@Autowired
	JdbcTemplate db;

	RestClient http;

	UUID sandbox;

	@BeforeEach
	void openSandbox() {
		// An error status is an answer to check, not an exception.
		http = RestClient.builder().defaultStatusHandler(s -> true, (request, response) -> {
		}).build();
		sandbox = newSandbox();
	}

	@Test
	void fiftyIdenticalRequestsCreateOnePayment() throws Exception {
		var ids = new HashSet<Object>();
		try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			Callable<Object> request = () -> {
				var response = pay("same-key", 5000, 0);
				assertThat(response.status()).isEqualTo(202);
				return response.body().get("id");
			};
			for (var result : threads.invokeAll(Collections.nCopies(50, request))) {
				ids.add(result.get());
			}
		}

		assertThat(ids).hasSize(1);
		assertThat(count("payment")).isEqualTo(1);
	}

	@Test
	void aSandboxNeverHoldsMoreThanItsLimit() throws Exception {
		var statuses = new ArrayList<Integer>();
		try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			var requests = new ArrayList<Callable<Integer>>();
			for (int i = 0; i < 200; i++) {
				String key = "key-" + i;
				requests.add(() -> pay(key, 5000, 7).status());
			}
			for (var result : threads.invokeAll(requests)) {
				statuses.add(result.get());
			}
		}

		assertThat(count("payment")).isEqualTo(100);
		assertThat(statuses).containsOnly(202, 429);
		assertThat(Collections.frequency(statuses, 202)).isEqualTo(100);
	}

	@Test
	void oneVisitorsSlowPaymentsDoNotHoldUpAnother() {
		UUID slow = sandbox;
		db.update("""
				insert into payment (sandbox_id, idempotency_key, amount, payer)
				select ?, 'slow-' || n, 5000, '256700000004' from generate_series(1, 300) n""", slow);
		sandbox = newSandbox();
		UUID quick = payment("key", 5000, 0);

		waitUntil("the quick payment to be sent",
				() -> db.queryForObject("select attempts from payment where id = ?", Integer.class, quick) > 0);

		assertThat(db.queryForObject("select count(*) from payment where sandbox_id = ? and attempts = 0", Integer.class,
				slow))
			.as("slow payments still waiting for their turn")
			.isGreaterThan(100);
	}

	@Test
	void sameKeyWithADifferentRequestIsRefused() {
		pay("key", 5000, 0);

		assertThat(pay("key", 6000, 0).status()).isEqualTo(409);
		assertThat(pay("key", 5000, 1).status()).isEqualTo(409);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			{"amount": 499, "payer": "256700000000"}
			{"amount": 5000001, "payer": "256700000000"}
			{"amount": 5000.9, "payer": "256700000000"}
			{"payer": "256700000000"}
			{"amount": 5000, "payer": "0700000000"}
			{"amount": 5000}
			""", quoteCharacter = '\u0001')
	void badRequestIsRefused(String body) {
		assertThat(send("/api/sandboxes/" + sandbox + "/payments", body, "Idempotency-Key", "key").status())
			.isEqualTo(400);
		assertThat(count("payment")).isZero();
	}

	@Test
	void unknownSandboxIsNotFound() {
		sandbox = UUID.randomUUID();

		assertThat(pay("key", 5000, 0).status()).isEqualTo(404);
		assertThat(post("/api/sandboxes/" + sandbox + "/reconciliations")).isEqualTo(404);
	}

	/** One row for each way the provider can misbehave: the final state, then what is in our books. */
	@ParameterizedTest(name = "{0} {1}")
	@CsvSource(textBlock = """
			0,  NORMAL,           SUCCEEDED, 5000, 0,
			1,  DUPLICATE,        SUCCEEDED, 5000, 0,
			2,  LATE,             SUCCEEDED, 5000, 0,
			3,  NO_CALLBACK,      SUCCEEDED, 5000, 0,
			4,  TIMEOUT,          SUCCEEDED, 5000, 0,
			5,  OUT_OF_ORDER,     SUCCEEDED, 5000, 0,
			6,  WRONG_AMOUNT,     REVIEW,    4500, 4500, wrong_amount
			7,  DECLINED,         FAILED,    0,    0,
			8,  FAILED_THEN_PAID, SUCCEEDED, 5000, 0,    paid_after_failure
			10, UNREACHABLE,      SUCCEEDED, 5000, 0,
			11, PHANTOM,          SUCCEEDED, 5000, 0,
			12, EARLY_CALLBACK,   SUCCEEDED, 5000, 0,
			""")
	void eachFailureEndsInTheRightState(int behaviour, String name, String state, long held, long suspense,
			String review) {
		UUID id = payment("key", 5000, behaviour);

		waitUntil(name + " to reach " + state, () -> state.equals(state(id)));
		waitUntilQuiet();

		assertThat(state(id)).isEqualTo(state);
		assertThat(balance("provider_float")).isEqualTo(held);
		assertThat(balance("suspense")).isEqualTo(-suspense);
		assertThat(db.queryForList("select reason from review_item where sandbox_id = ?", String.class, sandbox))
			.isEqualTo(review == null ? List.of() : List.of(review));
	}

	@Test
	void silentProviderIsNeverCalledAFailure() {
		UUID id = payment("key", 5000, SILENT);
		waitUntil("the ledger to stop asking", () -> count("review_item") == 1);

		assertThat(state(id)).isIn("PENDING", "UNKNOWN");
		assertThat(balance("provider_float")).isZero();

		reconcile();

		assertThat(state(id)).isEqualTo("SUCCEEDED");
		assertThat(balance("merchant_payable")).isEqualTo(-5000);
	}

	@Test
	void moneyTheProviderDeniesMovesToSuspense() {
		UUID id = payment("key", 5000, 11);
		waitUntil("the false success", () -> "SUCCEEDED".equals(state(id)));

		reconcile();

		assertThat(balance("provider_float")).isZero();
		assertThat(balance("suspense")).isEqualTo(5000);
		assertBooksMatchTheProvider();
	}

	@Test
	void unexplainedMoneyIsHeldOnce() {
		post("/provider/accounts/" + sandbox + "/deposits");

		reconcile();
		reconcile();

		assertThat(balance("suspense")).isEqualTo(-3000);
		assertThat(balance("fees")).isEqualTo(30);
		assertBooksMatchTheProvider();
	}

	@Test
	void amountThatDiffersOnTheStatementIsCorrected() {
		UUID id = payment("key", 5000, 0);
		waitUntil("settlement", () -> "SUCCEEDED".equals(state(id)));
		db.update("update provider.collection set amount = 4000 where reference = ?", id);

		reconcile();

		assertThat(balance("merchant_payable")).isEqualTo(-5000);
		assertThat(balance("suspense")).isEqualTo(1000);
		assertBooksMatchTheProvider();
	}

	@Test
	void callbackMustBeSigned() {
		UUID id = payment("key", 5000, SILENT);

		assertThat(send("/api/provider-callbacks", callback(id, "SUCCESSFUL", 5000, "UGX"), "X-Signature", "00").status())
			.isEqualTo(401);
		assertThat(balance("provider_float")).isZero();
	}

	@Test
	void callbacksThatDoNotFitAreKeptForAPerson() {
		UUID id = payment("key", 5000, SILENT);

		assertThat(sendSigned(callback(id, "SUCCESSFUL", 5000, "USD"))).isEqualTo(200);
		assertThat(sendSigned(callback(UUID.randomUUID(), "SUCCESSFUL", 5000, "UGX"))).isEqualTo(200);

		assertThat(balance("provider_float")).isZero();
		assertThat(db.queryForList("select reason from review_item where sandbox_id = ?", String.class, sandbox))
			.containsExactlyInAnyOrder("bad_message", "unknown_payment");
	}

	/** The cells of the state table that the provider's behaviours do not reach. */
	@ParameterizedTest(name = "{0} {1} then {2} {3}")
	@CsvSource(textBlock = """
			SUCCESSFUL, 5000, FAILED,     5000, SUCCEEDED, kept_payment,     5000
			SUCCESSFUL, 5000, SUCCESSFUL, 4000, SUCCEEDED, already_recorded, 5000
			FAILED,     5000, SUCCESSFUL, 4000, REVIEW,    held_in_suspense, 4000
			FAILED,     5000, FAILED,     4999, FAILED,    already_recorded, 0
			FAILED,     5000, PENDING,    5000, FAILED,    ignored_as_old,   0
			SUCCESSFUL, 4000, SUCCESSFUL, 5000, REVIEW,    already_recorded, 4000
			SUCCESSFUL, 4000, FAILED,     5000, REVIEW,    kept_payment,     4000
			""")
	void laterMessageNeverUndoesMoney(String first, long firstAmount, String second, long secondAmount, String state,
			String outcome, long held) {
		UUID id = payment("key", 5000, SILENT);
		sendSigned(callback(id, first, firstAmount, "UGX"));

		sendSigned(callback(id, second, secondAmount, "UGX"));

		assertThat(state(id)).isEqualTo(state);
		assertThat(balance("provider_float")).isEqualTo(held);
		assertThat(db.queryForObject("""
				select outcome from provider_event where payment_id = ? and source = 'callback'
				order by id desc limit 1""", String.class, id)).isEqualTo(outcome);
	}

	/**
	 * The proof. Random payments with random failures, then: do our books equal the provider's own? Repeat a run with
	 * -Dproof.seed=N, or make it bigger with -Dproof.payments=N.
	 */
	@Test
	void afterRandomFailuresTheBooksEqualTheProviders() {
		long seed = Long.getLong("proof.seed", new Random().nextLong());
		int total = Integer.getInteger("proof.payments", 200);
		System.out.printf("Proof: %d payments, seed %d%n", total, seed);
		var random = new Random(seed);
		var sandboxes = new ArrayList<UUID>();
		for (int i = 0; i < total; i++) {
			if (i % 100 == 0) {
				sandbox = newSandbox();
				sandboxes.add(sandbox);
			}
			payment("payment-" + i, 500 + random.nextInt(100_000), random.nextInt(BEHAVIOURS));
			if (random.nextInt(20) == 0) {
				post("/provider/accounts/" + sandbox + "/deposits");
			}
			if (random.nextInt(25) == 0) {
				reconcile(); // in the middle of everything
			}
		}
		for (UUID each : sandboxes) {
			sandbox = each;
			waitUntilQuiet();
			reconcile();
			assertBooksMatchTheProvider();

			int entries = count("journal_entry");
			int reviews = count("review_item");
			reconcile();
			assertThat(count("journal_entry")).as("a second run changes nothing").isEqualTo(entries);
			assertThat(count("review_item")).isEqualTo(reviews);
		}
	}

	private void assertBooksMatchTheProvider() {
		assertThat(balance("provider_float")).as("our float against the provider's own balance")
			.isEqualTo(db.queryForObject("""
					select coalesce(sum(amount - fee), 0) from provider.collection
					where account = ? and result = 'SUCCESSFUL'""", Long.class, sandbox));
		assertThat(db.queryForObject("select coalesce(sum(amount), 0) from posting where sandbox_id = ?", Long.class,
				sandbox))
			.as("all postings together")
			.isZero();
		assertThat(db.queryForObject("""
				select count(*) from (select 1 from journal_entry where sandbox_id = ? and kind = 'settlement'
				group by payment_id having count(*) > 1) twice""", Integer.class, sandbox)).as("settled twice").isZero();
		assertThat(db.queryForObject("""
				select count(*) from payment p join provider.collection c on c.reference = p.id
				where p.sandbox_id = ? and c.result = 'SUCCESSFUL' and c.amount = p.amount and p.state <> 'SUCCEEDED'""",
				Integer.class, sandbox))
			.as("paid but not shown as paid")
			.isZero();
		assertThat(db.queryForObject("""
				select count(*) from journal_entry j left join statement_line l on l.id = j.statement_line_id
				where j.sandbox_id = ? and j.kind in ('suspense', 'correction') and not exists (
				    select from review_item r where r.sandbox_id = j.sandbox_id and r.needs_person
				    and r.subject = coalesce(j.payment_id, l.provider_tx_id)::text)""", Integer.class, sandbox))
			.as("suspense nobody was told about")
			.isZero();
	}

	/** No check is due and no callback for this sandbox is on its way. */
	private void waitUntilQuiet() {
		waitUntil("the sandbox to go quiet",
				() -> db.queryForObject("""
						select (select count(*) from payment where sandbox_id = ? and next_check_at is not null)
						     + (select count(*) from provider.callback where body like ?)""", Integer.class, sandbox,
						"%" + sandbox + "%") == 0);
		pause(300); // a callback that has just been taken off the list may still be on its way
	}

	private static void waitUntil(String what, BooleanSupplier done) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(40));
		while (!done.getAsBoolean()) {
			assertThat(Instant.now()).as("gave up waiting for " + what).isBefore(deadline);
			pause(50);
		}
	}

	private static void pause(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}

	record Response(int status, Map<?, ?> body) {
	}

	private UUID newSandbox() {
		return UUID.fromString((String) send("/api/sandboxes", "{}", "X-None", "").body().get("id"));
	}

	private UUID payment(String idempotencyKey, long amount, int behaviour) {
		return UUID.fromString((String) pay(idempotencyKey, amount, behaviour).body().get("id"));
	}

	private Response pay(String idempotencyKey, long amount, int behaviour) {
		return send("/api/sandboxes/" + sandbox + "/payments",
				"{\"amount\": %d, \"payer\": \"2567000000%02d\"}".formatted(amount, behaviour), "Idempotency-Key",
				idempotencyKey);
	}

	private void reconcile() {
		assertThat(post("/api/sandboxes/" + sandbox + "/reconciliations")).isEqualTo(204);
	}

	private int post(String path) {
		return http.post().uri(client.url(path)).retrieve().toBodilessEntity().getStatusCode().value();
	}

	private int sendSigned(String body) {
		return http.post()
			.uri(client.url("/api/provider-callbacks"))
			.contentType(MediaType.APPLICATION_JSON)
			.header("X-Signature", key.sign(body))
			.body(body)
			.retrieve()
			.toBodilessEntity()
			.getStatusCode()
			.value();
	}

	private Response send(String path, String body, String header, String value) {
		var response = http.post()
			.uri(client.url(path))
			.contentType(MediaType.APPLICATION_JSON)
			.header(header, value)
			.body(body)
			.retrieve()
			.toEntity(Map.class);
		return new Response(response.getStatusCode().value(), response.getBody());
	}

	private String callback(UUID reference, String status, long amount, String currency) {
		return """
				{"account": "%s", "reference": "%s", "status": "%s", "amount": %d, "currency": "%s"}"""
			.formatted(sandbox, reference, status, amount, currency);
	}

	private String state(UUID payment) {
		return db.queryForObject("select state from payment where id = ?", String.class, payment);
	}

	private long balance(String account) {
		return db.queryForObject("""
				select coalesce(sum(p.amount), 0) from posting p join account a on a.id = p.account_id
				where a.sandbox_id = ? and a.code = ?""", Long.class, sandbox, account);
	}

	private int count(String table) {
		return db.queryForObject("select count(*) from " + table + " where sandbox_id = ?", Integer.class, sandbox);
	}

}
