import type { Payment, PaymentEvent } from './api';

/** The fake provider picks its behaviour from the payer's number. The ledger is never told. */
export const failures = [
  { number: 4, name: 'The request times out', detail: 'The money moves, but the reply never comes' },
  { number: 3, name: 'The callback is lost', detail: 'The provider never says it was paid' },
  { number: 1, name: 'The callback comes three times', detail: 'Only one of them may count' },
  { number: 5, name: 'Callbacks arrive out of order', detail: 'An old "still waiting" lands after "paid"' },
  { number: 8, name: 'It says failed, then paid', detail: 'The first message was wrong' },
  { number: 6, name: 'The wrong amount is paid', detail: 'The customer pays 10% too little' },
  { number: 10, name: 'The provider is down', detail: 'It refuses the first request' },
  { number: 9, name: 'The provider goes silent', detail: 'No callback, and it will not answer checks' },
  { number: 11, name: 'It says paid, but was not', detail: 'Only the statement shows the truth' },
  { number: 7, name: 'The customer declines', detail: 'An ordinary failed payment' },
  { number: 0, name: 'Nothing goes wrong', detail: 'For comparison' },
];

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

const sources: Record<PaymentEvent['source'], string> = {
  request: 'Asked the provider to collect',
  callback: 'Callback',
  status_check: 'Asked again',
  statement: 'Statement',
};

const answers: Record<PaymentEvent['status'], string> = {
  PENDING: 'still waiting',
  SUCCESSFUL: 'paid',
  FAILED: 'failed',
  NOT_FOUND: 'never received it',
  NO_ANSWER: 'no answer',
};

const outcomes: Record<string, string> = {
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

export function describe(event: PaymentEvent) {
  const accepted = event.source === 'request' && event.status === 'PENDING';
  const amount = event.status === 'SUCCESSFUL' && event.amount ? `, ${ugx(event.amount)}` : '';
  const repeats = event.times > 1 ? ` Then the same message came ${event.times - 1} more times and was ignored.` : '';
  return {
    heard: `${sources[event.source]}: ${accepted ? 'accepted' : answers[event.status]}${amount}`,
    did: (outcomes[event.outcome] ?? '') + repeats,
  };
}
