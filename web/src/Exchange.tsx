import { useState } from 'react';
import type { Payment, PaymentEvent, Statement } from './api';
import { answers, failureOf, outcomes, time, ugx } from './words';

type Line = Statement['lines'][number];

type Row = {
  direction: 'out' | 'in';
  label: string;
  lost?: boolean;
  at?: string;
  note?: string;
  reply?: boolean;
  /** What the provider really did, which the ledger cannot see. */
  theirs?: string;
};

/** Shown before the first payment, so a new visitor sees what the page does. */
export const example: Payment = {
  id: 'example',
  amount: 5000,
  payer: '256700000004',
  state: 'SUCCEEDED',
  createdAt: '',
  checking: false,
  events: [
    { id: 1, source: 'request', status: 'NO_ANSWER', amount: null, outcome: 'outcome_unknown', times: 1, at: '' },
    { id: 2, source: 'status_check', status: 'SUCCESSFUL', amount: 5000, outcome: 'settled', times: 1, at: '' },
  ],
};

export const exampleLine: Line = { txId: 'example', reference: example.id, amount: 5000, fee: 50 };

/** What the provider did with the request it accepted. Its statement is the only proof that money moved. */
function took(payment: Payment, line?: Line) {
  if (line) {
    return `Took ${line.amount < payment.amount ? 'only ' : ''}${ugx(line.amount)}`;
  }
  const answered = payment.events.some((e) => e.status === 'SUCCESSFUL' || e.status === 'FAILED');
  if (!answered) {
    return 'Got the request';
  }
  return failureOf(payment)?.number === 7 ? 'The customer said no' : 'Took no money';
}

/** What is wrong with a callback, if anything. */
function flaw(e: PaymentEvent, failure?: number) {
  if (failure === 8 && e.status === 'FAILED') return 'Not true, it has the money';
  if (failure === 11 && e.status === 'SUCCESSFUL') return 'Not true, no money moved';
  if (failure === 5 && e.status === 'PENDING') return 'Sent old news, late';
  return e.times > 1 ? `Sent it ${e.times} times` : undefined;
}

/** Turns what the ledger recorded into messages that cross, or fail to cross, between the two sides. */
function messages(payment: Payment, line?: Line): Row[] {
  const collect: Row = { direction: 'out', label: `Collect ${ugx(payment.amount)}`, at: payment.createdAt, note: 'Saved before sending', theirs: took(payment, line) };
  const failure = failureOf(payment)?.number;
  const rows = [collect];
  // A callback can be recorded before the reply to the request that caused it.
  let requested = false;
  let checked = false;
  payment.events.forEach((e) => {
    const note = outcomes[e.outcome] ?? '';
    const paid = e.status === 'SUCCESSFUL' && e.amount ? ` ${ugx(e.amount)}` : '';
    const lost = e.status === 'NO_ANSWER';
    if (e.source === 'callback' || e.source === 'statement') {
      const times = e.times > 1 ? ` (${e.times} times)` : '';
      rows.push({
        direction: 'in',
        label: `${e.source === 'callback' ? 'Callback' : 'Statement'}: ${answers[e.status]}${paid}${times}`,
        at: e.at,
        note: e.times > 1 ? `${note}, repeats ignored` : note,
        theirs: e.source === 'callback' ? flaw(e, failure) : 'Listed it',
      });
      return;
    }
    if (e.source === 'request') {
      const first = !requested;
      requested = true;
      if (first && lost && failure === 10) {
        rows[0] = { ...collect, lost: true, at: e.at, note, theirs: 'Was down, turned it away' };
        return;
      }
      if (!first) {
        rows.push({ direction: 'out', label: `${collect.label} again`, theirs: took(payment, line) });
      }
    } else {
      if (!checked && (failure === 3 || failure === 9)) {
        rows.push({ direction: 'in', label: 'Callback', lost: true, note: 'It never came, so the ledger asks', theirs: 'Never sent it' });
      }
      checked = true;
      rows.push({ direction: 'out', label: 'What happened to it?' });
    }
    const label = e.source === 'request' && e.status === 'PENDING' ? 'Accepted' : `${answers[e.status]}${paid}`;
    const silent = e.source === 'request' ? 'Replied too late' : 'Would not say';
    rows.push({
      direction: 'in',
      reply: true,
      lost,
      label: label[0].toUpperCase() + label.slice(1),
      at: e.at,
      note,
      theirs: lost ? silent : undefined,
    });
  });
  return rows;
}

export function Exchange({ payment, line, live }: { payment: Payment; line?: Line; live: boolean }) {
  const open = ['CREATED', 'PENDING', 'UNKNOWN'].includes(payment.state);
  return (
    <ol className="exchange">
      {messages(payment, line).map((row, i) => (
        // Messages are only ever added at the end, so the position is a stable key.
        <Message key={i} row={row} live={live} />
      ))}
      {open && payment.events.length > 0 && (
        <li className="message waiting">
          <p className="note">{payment.checking ? 'Will ask again shortly' : 'Stopped asking, the statement will tell'}</p>
        </li>
      )}
    </ol>
  );
}

function Message({ row, live }: { row: Row; live: boolean }) {
  // Decided once, so a message is drawn when it arrives and never replayed.
  const [arriving] = useState(live);
  const classes = ['message', row.direction, row.lost && 'lost', arriving && 'arriving', row.reply && 'reply'];
  return (
    <li className={classes.filter(Boolean).join(' ')}>
      <div className="wire">
        <span className="hidden">{row.direction === 'out' ? 'Ledger to provider: ' : 'Provider to ledger: '}</span>
        <span className="label">{row.label}</span>
        {row.lost && <span className="hidden"> (never arrived)</span>}
        <span className="line" aria-hidden="true" />
      </div>
      <p className="note">
        {row.at && <time>{time(row.at)}</time>} {row.note}
      </p>
      {row.theirs && (
        <p className="theirs">
          <span className="hidden">The provider: </span>
          <span>{row.theirs}</span>
        </p>
      )}
    </li>
  );
}
