import { useState } from 'react';
import type { Payment } from './api';
import { answers, failureOf, outcomes, time, ugx } from './words';

type Row = { direction: 'out' | 'in'; label: string; lost?: boolean; at?: string; note?: string; reply?: boolean };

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

/** Turns what the ledger recorded into messages that cross, or fail to cross, between the two sides. */
function messages(payment: Payment): Row[] {
  const collect: Row = { direction: 'out', label: `Collect ${ugx(payment.amount)}`, at: payment.createdAt, note: 'Saved before sending.' };
  if (payment.events.length === 0) {
    return [collect];
  }
  const failure = failureOf(payment)?.number;
  const rows: Row[] = [];
  let checked = false;
  payment.events.forEach((e, i) => {
    const note = outcomes[e.outcome] ?? '';
    const paid = e.status === 'SUCCESSFUL' && e.amount ? ` ${ugx(e.amount)}` : '';
    const lost = e.status === 'NO_ANSWER';
    if (e.source === 'callback' || e.source === 'statement') {
      const times = e.times > 1 ? ` (${e.times} times)` : '';
      rows.push({
        direction: 'in',
        label: `${e.source === 'callback' ? 'Callback' : 'Statement'}: ${answers[e.status]}${paid}${times}`,
        at: e.at,
        note: e.times > 1 ? `${note} The repeats were ignored.` : note,
      });
      return;
    }
    if (e.source === 'request') {
      const out = i === 0 ? collect : { ...collect, at: undefined, note: undefined, label: `${collect.label} again` };
      if (lost && failure === 10) {
        rows.push({ ...out, lost: true, at: e.at, note });
        return;
      }
      rows.push(out);
    } else {
      if (!checked && (failure === 3 || failure === 9)) {
        rows.push({ direction: 'in', label: 'Callback', lost: true, note: 'It never came, so the ledger asks.' });
      }
      checked = true;
      rows.push({ direction: 'out', label: 'What happened to it?' });
    }
    const label = e.source === 'request' && e.status === 'PENDING' ? 'Accepted' : `${answers[e.status]}${paid}`;
    rows.push({ direction: 'in', reply: true, lost, label: label[0].toUpperCase() + label.slice(1), at: e.at, note });
  });
  return rows;
}

export function Exchange({ payment, live }: { payment: Payment; live: boolean }) {
  const open = ['CREATED', 'PENDING', 'UNKNOWN'].includes(payment.state);
  return (
    <ol className="exchange">
      {messages(payment).map((row, i) => (
        // Messages are only ever added at the end, so the position is a stable key.
        <Message key={i} row={row} live={live} />
      ))}
      {open && payment.events.length > 0 && (
        <li className="message waiting">
          <p className="note">{payment.checking ? 'Will ask again shortly.' : 'Stopped asking. The statement will tell.'}</p>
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
    </li>
  );
}
