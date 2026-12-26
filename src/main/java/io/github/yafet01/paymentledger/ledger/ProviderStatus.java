package io.github.yafet01.paymentledger.ledger;

enum ProviderStatus {

	PENDING, SUCCESSFUL, FAILED,
	/** The provider answered that it has never seen this payment. */
	NOT_FOUND,
	/** A timeout or a server error: we cannot tell what happened. */
	NO_ANSWER

}
