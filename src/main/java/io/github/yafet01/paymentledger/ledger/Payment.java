package io.github.yafet01.paymentledger.ledger;

import java.util.UUID;

record Payment(UUID id, UUID sandboxId, long amount, String payer, State state, int attempts) {

	static final String COLUMNS = "id, sandbox_id, amount, payer, state, attempts";

	enum State {

		CREATED, PENDING, UNKNOWN, SUCCEEDED, FAILED,
		/** The provider took a different amount from the one we asked for. A person decides. */
		REVIEW;

		boolean isOpen() {
			return this == CREATED || this == PENDING || this == UNKNOWN;
		}

	}

}
