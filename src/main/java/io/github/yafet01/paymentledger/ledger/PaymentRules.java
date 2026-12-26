package io.github.yafet01.paymentledger.ledger;

import java.util.Optional;
import java.util.UUID;

import io.github.yafet01.paymentledger.ledger.Payment.State;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The state table from PLAN.md. Everything we hear about a payment, from any source, comes through here, so a callback
 * and a status check can never disagree about what a payment is.
 */
@Component
class PaymentRules {

	private final JdbcClient db;

	private final Books books;

	PaymentRules(JdbcClient db, Books books) {
		this.db = db;
		this.books = books;
	}

	/** Holds the row until the transaction ends, so two messages about one payment take turns. */
	Optional<Payment> lock(UUID sandbox, UUID id) {
		return db.sql("select " + Payment.COLUMNS + " from payment where id = ? and sandbox_id = ? for update")
			.params(id, sandbox)
			.query(Payment.class)
			.optional();
	}

	/** Applies one message to a locked payment and says what it did. */
	String apply(Payment p, ProviderStatus status, long amount) {
		return switch (status) {
			case SUCCESSFUL -> amount == p.amount() ? paid(p) : paidWrongAmount(p, amount);
			case FAILED -> failed(p);
			case PENDING -> {
				if (!p.state().isOpen()) {
					yield "ignored_as_old";
				}
				moveTo(p, State.PENDING);
				yield "waiting";
			}
			// Silence is not failure. Only the provider can say that a payment failed.
			case NO_ANSWER -> {
				if (p.state() == State.CREATED) {
					moveTo(p, State.UNKNOWN);
				}
				yield p.state().isOpen() ? "outcome_unknown" : "ignored_as_old";
			}
			case NOT_FOUND -> "not_received";
		};
	}

	private String paid(Payment p) {
		if (p.state() == State.SUCCEEDED || p.state() == State.REVIEW) {
			return "already_recorded";
		}
		books.post(p.sandboxId(), "settlement", p.id(), null, p.amount(), "merchant_payable");
		moveTo(p, State.SUCCEEDED);
		if (p.state() == State.FAILED) {
			books.review(p.sandboxId(), null, p.id(), "paid_after_failure", "Recorded the money, because it did move",
					true);
		}
		return "settled";
	}

	private String paidWrongAmount(Payment p, long amount) {
		boolean recordedBefore = p.state() == State.SUCCEEDED || p.state() == State.REVIEW;
		if (!recordedBefore) {
			books.post(p.sandboxId(), "suspense", p.id(), null, amount, "suspense");
			moveTo(p, State.REVIEW);
		}
		books.review(p.sandboxId(), null, p.id(), "wrong_amount",
				recordedBefore ? "Kept the first record" : "Held what was really paid in suspense", true);
		return recordedBefore ? "already_recorded" : "held_in_suspense";
	}

	private String failed(Payment p) {
		if (p.state().isOpen()) {
			moveTo(p, State.FAILED);
			return "failed";
		}
		if (p.state() == State.FAILED) {
			return "already_recorded";
		}
		books.review(p.sandboxId(), null, p.id(), "failure_after_payment", "Kept the payment", true);
		return "kept_payment";
	}

	private void moveTo(Payment p, State state) {
		db.sql("update payment set state = ?, next_check_at = case when ? then next_check_at end where id = ?")
			.params(state.name(), state.isOpen(), p.id())
			.update();
	}

}
