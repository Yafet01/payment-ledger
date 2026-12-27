package io.github.yafet01.paymentledger.ledger;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import io.github.yafet01.paymentledger.ledger.ProviderClient.Reply;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Sends new payments to the provider and chases the ones it has not settled. */
@Component
class PaymentWorker {

	static final int MAX_ATTEMPTS = 7;

	// shortcut: 50 conversations at a time suits 0.1 CPU and 5 database connections; raise it on a bigger host
	private static final int MAX_AT_ONCE = 50;

	private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);

	private final JdbcClient db;

	private final TransactionTemplate tx;

	private final ProviderClient provider;

	private final PaymentRules rules;

	private final Books books;

	private final Duration unit;

	private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

	private final Semaphore free = new Semaphore(MAX_AT_ONCE);

	PaymentWorker(JdbcClient db, TransactionTemplate tx, ProviderClient provider, PaymentRules rules, Books books,
			@Value("${demo.time-unit}") Duration unit) {
		this.db = db;
		this.tx = tx;
		this.provider = provider;
		this.rules = rules;
		this.books = books;
		this.unit = unit;
	}

	/** Starts what is due and does not wait for it, so a slow reply delays only its own payment. */
	@Scheduled(fixedDelayString = "${demo.time-unit}")
	void run() {
		// Every sandbox's first due payment goes before anybody's second, so no visitor can fill the queue.
		// Claiming pushes the next check into the future, so a crash after this line only delays the payment.
		List<Payment> due = db.sql("""
				update payment set attempts = attempts + 1, next_check_at = now() + ? * interval '1 ms'
				where id in (
				    select p.id from payment p join (
				        select id, row_number() over (partition by sandbox_id order by next_check_at) turn
				        from payment where next_check_at <= now()) line on line.id = p.id
				    where p.next_check_at <= now()
				    order by line.turn, p.next_check_at limit ? for update of p skip locked)
				returning\s""" + Payment.COLUMNS)
			.params(unit.toMillis() * 10, free.availablePermits())
			.query(Payment.class)
			.list();
		for (Payment p : due) {
			free.acquireUninterruptibly();
			threads.execute(() -> {
				try {
					advance(p);
				}
				catch (RuntimeException e) {
					log.warn("Payment {} will be tried again", p.id(), e);
				}
				finally {
					free.release();
				}
			});
		}
	}

	/** Lets started payments finish while the database is still there. */
	@PreDestroy
	void stop() {
		threads.close();
	}

	/** No transaction is open while we wait for the provider. */
	private void advance(Payment p) {
		if (p.state() == Payment.State.CREATED) {
			record(p, "request", provider.collect(p));
			return;
		}
		Reply reply = provider.status(p);
		record(p, "status_check", reply);
		if (reply.status() == ProviderStatus.NOT_FOUND) {
			record(p, "request", provider.collect(p));
		}
	}

	private void record(Payment claimed, String source, Reply reply) {
		tx.executeWithoutResult(s -> rules.lock(claimed.sandboxId(), claimed.id()).ifPresent(p -> {
			String outcome = rules.apply(p, reply.status(), reply.amount());
			db.sql("""
					insert into provider_event (sandbox_id, payment_id, source, status, amount, outcome)
					values (?, ?, ?, ?, nullif(?, 0), ?)""")
				.params(p.sandboxId(), p.id(), source, reply.status().name(), reply.amount(), outcome)
				.update();
			scheduleNextCheck(p);
		}));
	}

	private void scheduleNextCheck(Payment p) {
		boolean giveUp = p.attempts() >= MAX_ATTEMPTS;
		long wait = unit.toMillis() * Math.min(1L << p.attempts(), 30);
		int open = db.sql("""
				update payment set next_check_at = case when ? then null else now() + ? * interval '1 ms' end
				where id = ? and state in ('CREATED', 'PENDING', 'UNKNOWN')""").params(giveUp, wait, p.id()).update();
		if (open == 1 && giveUp) {
			books.review(p.sandboxId(), null, p.id(), "no_answer", "Stopped asking; waiting for the statement", true);
		}
	}

}
