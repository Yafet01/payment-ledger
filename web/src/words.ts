import type { Payment, PaymentEvent } from './api';

/** The fake provider picks its behaviour from the payer's number. The ledger is never told. */
export const failures = [
  { number: 4, group: 'Messages go missing', name: 'The request times out', detail: 'The money moves, but the reply never comes' },
  { number: 3, group: 'Messages go missing', name: 'The callback is lost', detail: 'The provider never says it was paid' },
  { number: 9, group: 'Messages go missing', name: 'The provider goes silent', detail: 'No callback, and it will not answer checks' },
  { number: 10, group: 'Messages go missing', name: 'The provider is down', detail: 'It refuses the first request' },
  { number: 1, group: 'Messages mislead', name: 'The callback comes three times', detail: 'Only one of them may count' },
  { number: 5, group: 'Messages mislead', name: 'Callbacks arrive out of order', detail: 'An old "still waiting" lands after "paid"' },
  { number: 8, group: 'Messages mislead', name: 'It says failed, then paid', detail: 'The first message was wrong' },
  { number: 11, group: 'Messages mislead', name: 'It says paid, but was not', detail: 'Only the statement shows the truth' },
  { number: 6, group: 'The payment itself', name: 'The wrong amount is paid', detail: 'The customer pays 10% too little' },
  { number: 7, group: 'The payment itself', name: 'The customer declines', detail: 'An ordinary failed payment' },
  { number: 0, group: 'The payment itself', name: 'Nothing goes wrong', detail: 'For comparison' },
];

export const payerFor = (failure: number) => `2567000000${String(failure).padStart(2, '0')}`;
export const failureOf = (payment: Payment) => failures.find((f) => payerFor(f.number) === payment.payer);

export const ugx = (amount: number) => `UGX ${amount.toLocaleString('en-GB').replace('-', '\u2212')}`;

export const time = (iso: string) => new Date(iso).toLocaleTimeString('en-GB');

export const states: Record<Payment['state'], string> = {
  CREATED: 'Sending',
  PENDING: 'Waiting',
  UNKNOWN: 'Unknown',
  SUCCEEDED: 'Paid',
  FAILED: 'Failed',
  REVIEW: 'Needs review',
};

export const accounts: Record<string, string> = {
  provider_float: 'Held at provider',
  merchant_payable: 'Owed to merchant',
  fees: 'Fees',
  suspense: 'Suspense',
};

export const kinds: Record<string, string> = {
  settlement: 'Payment settled',
  fee: 'Provider fee',
  suspense: 'Held in suspense',
  correction: 'Correction',
};

export const reasons: Record<string, string> = {
  wrong_amount: 'The amount paid was not the amount asked for',
  paid_after_failure: 'Paid after the provider said it had failed',
  failure_after_payment: 'The provider said a paid payment had failed',
  no_answer: 'The provider never gave an answer',
  missed_payment: 'On the statement, but not in our books',
  not_on_statement: 'In our books, but not on the statement',
  amount_differs: 'The statement shows a different amount',
  unexplained_money: 'Money arrived that we never asked for',
  unknown_payment: 'A callback for a payment we do not have',
  bad_message: 'A callback we could not trust',
};

export const answers: Record<PaymentEvent['status'], string> = {
  PENDING: 'still waiting',
  SUCCESSFUL: 'paid',
  FAILED: 'failed',
  NOT_FOUND: 'never received it',
  NO_ANSWER: 'no answer',
};

export const outcomes: Record<string, string> = {
  settled: 'Recorded the payment once.',
  held_in_suspense: 'Held the money in suspense for a person to check.',
  already_recorded: 'Already recorded, so nothing changed.',
  ignored_as_old: 'Out of date, so ignored.',
  outcome_unknown: 'Unknown is not failed, so it will ask again.',
  waiting: 'Will check again.',
  not_received: 'Safe to send again with the same reference.',
  failed: 'Marked as failed. No money recorded.',
  kept_payment: 'Kept the payment and flagged it.',
  refused: 'Not trusted, so nothing recorded.',
};
