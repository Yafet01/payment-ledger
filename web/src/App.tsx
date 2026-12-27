import { useCallback, useEffect, useRef, useState, type CSSProperties, type FormEvent } from 'react';
import * as api from './api';
import type { Books, Payment, Statement } from './api';
import { Exchange, example, exampleLine } from './Exchange';
import { accounts, failureOf, failures, kinds, payerFor, reasons, states, time, ugx } from './words';

const STORED = 'sandbox';
const CODE = 'https://github.com/Yafet01/payment-ledger';
const groups = [...new Set(failures.map((f) => f.group))];

export function App() {
  const [sandbox, setSandbox] = useState(() => localStorage.getItem(STORED));
  const [books, setBooks] = useState<Books | null>(null);
  const [statement, setStatement] = useState<Statement | null>(null);
  const [failure, setFailure] = useState(failures[0].number);
  const [amount, setAmount] = useState('5000');
  // null follows the newest payment
  const [chosen, setChosen] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState('');
  // After an action, keep reading for a while: a late callback can arrive when nothing looks active.
  const watchUntil = useRef(0);
  const [watching, setWatching] = useState(false);

  // Kept until the server answers, so pressing Send again after a lost reply cannot pay twice.
  const unanswered = useRef<{ payer: string; amount: string; key: string } | null>(null);

  const forget = useCallback(() => {
    localStorage.removeItem(STORED);
    unanswered.current = null;
    setSandbox(null);
    setBooks(null);
    setStatement(null);
  }, []);

  const refresh = useCallback(async (id: string) => {
    try {
      const [nextBooks, nextStatement] = await Promise.all([api.readBooks(id), api.readStatement(id)]);
      setBooks(nextBooks);
      setStatement(nextStatement);
      return nextBooks;
    } catch (error) {
      if (error instanceof api.ApiError && error.status === 404) {
        forget();
      }
      return null;
    }
  }, [forget]);

  useEffect(() => {
    if (sandbox) {
      void refresh(sandbox);
    }
  }, [sandbox, refresh]);

  useEffect(() => {
    if (!sandbox || !watching) {
      return;
    }
    const timer = setInterval(async () => {
      const latest = await refresh(sandbox);
      const active = latest?.payments.some((p) => p.checking);
      if (!active && Date.now() > watchUntil.current) {
        setWatching(false);
      }
    }, 1000);
    return () => clearInterval(timer);
  }, [sandbox, watching, refresh]);

  async function act(action: (id: string) => Promise<unknown>) {
    setBusy(true);
    setProblem('');
    try {
      let id = sandbox;
      if (!id) {
        id = (await api.openSandbox()).id;
        localStorage.setItem(STORED, id);
        setSandbox(id);
      }
      await action(id);
      await refresh(id);
      watchUntil.current = Date.now() + 20_000;
      setWatching(true);
    } catch (error) {
      if (error instanceof api.ApiError && error.status === 404) {
        forget();
        setProblem('Your demo data had expired. Try again to start afresh.');
        return;
      }
      setProblem(error instanceof api.ApiError ? error.message : 'Could not reach the server. Please try again.');
    } finally {
      setBusy(false);
    }
  }

  function send(event: FormEvent) {
    event.preventDefault();
    const payer = payerFor(failure);
    if (unanswered.current?.payer !== payer || unanswered.current.amount !== amount) {
      unanswered.current = { payer, amount, key: crypto.randomUUID() };
    }
    const { key } = unanswered.current;
    void act(async (id) => {
      await api.pay(id, key, Number(amount), payer);
      unanswered.current = null;
      setChosen(null);
      // On a phone most of the exchange is below the form, out of sight.
      const stage = document.getElementById('stage');
      if (stage && stage.getBoundingClientRect().top > window.innerHeight / 2) {
        stage.scrollIntoView();
      }
    });
  }

  const forPeople = books?.reviews.filter((r) => r.needsPerson) ?? [];
  const payments = books?.payments ?? [];
  const shown = payments.find((p) => p.id === chosen) ?? payments[0];

  return (
    <>
      <nav aria-label="Project">
        <span className="name">Payment ledger</span>
        <a href={CODE}>Code</a>
        <a href={`${CODE}/blob/main/docs/case-study.md`}>Case study</a>
      </nav>

      <header>
        <h1>Break a payment, then check the books</h1>
        <p>
          Mobile-money providers go quiet, repeat themselves and get things wrong. Finish the sentence and watch this
          ledger still end up with the right money. It is all simulated.
        </p>
      </header>

      <main>
        <form onSubmit={send}>
          <p className="sentence">
            <label>
              Send UGX{' '}
              <input
                inputMode="numeric"
                aria-label="Amount in UGX"
                required
                value={editing ? amount : grouped(amount)}
                onFocus={() => setEditing(true)}
                onBlur={() => setEditing(false)}
                onChange={(e) => {
                  const next = e.target.value.replace(/[,\s]/g, '');
                  const valid = /^\d+$/.test(next) && Number(next) >= 500 && Number(next) <= 5_000_000;
                  e.target.setCustomValidity(valid ? '' : 'Enter a whole amount from 500 to 5,000,000');
                  setAmount(next);
                }}
              />
              ,
            </label>{' '}
            <label>
              but{' '}
              <select
                aria-label="What goes wrong"
                aria-describedby="detail"
                value={failure}
                onChange={(e) => setFailure(Number(e.target.value))}
              >
                {groups.map((group) => (
                  <optgroup key={group} label={group}>
                    {failures
                      .filter((f) => f.group === group)
                      .map((f) => (
                        <option key={f.number} value={f.number}>
                          {f.name[0].toLowerCase() + f.name.slice(1)}
                        </option>
                      ))}
                  </optgroup>
                ))}
              </select>
            </label>
          </p>
          <div className="go">
            <button className="primary" disabled={busy}>
              Send this payment
            </button>
            <p id="detail">{failures.find((f) => f.number === failure)?.detail}</p>
          </div>
          <p role="alert" className="problem">
            {problem}
          </p>
        </form>

        <Stage
          payment={shown}
          books={books}
          statement={statement}
          live={watching && !chosen}
          busy={busy}
          onReconcile={() => act(api.reconcile)}
          onDeposit={() => act(api.deposit)}
        />

        {forPeople.length > 0 && (
          <section aria-labelledby="people">
            <h2 id="people">For a person to check</h2>
            <ul className="sheet reviews">
              {forPeople.map((r) => (
                <li key={r.id}>
                  <strong>{reasons[r.reason] ?? r.reason}</strong>
                  <span>{r.action}</span>
                  <Id value={r.subject} />
                </li>
              ))}
            </ul>
          </section>
        )}

        {payments.length > 1 && (
          <section aria-labelledby="payments">
            <h2 id="payments">Your payments</h2>
            <ul className="sheet payments">
              {payments.map((p) => (
                <li key={p.id}>
                  <button
                    type="button"
                    aria-pressed={p.id === shown?.id}
                    onClick={() => {
                      setChosen(p.id);
                      document.getElementById('stage')?.scrollIntoView({ block: 'nearest' });
                    }}
                  >
                    <span className="number">{ugx(p.amount)}</span>
                    <span>{failureOf(p)?.name}</span>
                    <State payment={p} books={books} />
                  </button>
                </li>
              ))}
            </ul>
          </section>
        )}

        {books && books.entries.length > 0 && <Journal books={books} />}
      </main>

      <footer>
        <p>
          Your payments are private to this browser and are deleted after 24 hours. Built with Java, Spring Boot and
          PostgreSQL by <a href="https://yafet-tedros.is-a.dev">Yafet Tedros Weldeab</a>.
        </p>
      </footer>
    </>
  );
}

/** Our books on the left, the provider's on the right, and the network that loses things in between. */
function Stage(props: {
  payment?: Payment;
  books: Books | null;
  statement: Statement | null;
  live: boolean;
  busy: boolean;
  onReconcile: () => void;
  onDeposit: () => void;
}) {
  const { books, statement } = props;
  const payment = props.payment ?? example;
  const line = statement?.lines.find((l) => l.reference === payment.id);
  // Fees only show on the statement, so compare the payment itself.
  const booked = (books?.entries ?? [])
    .filter((e) => e.kind !== 'fee' && (e.subject === payment.id || e.subject === line?.txId))
    .flatMap((e) => e.postings)
    .filter((p) => p.account === 'provider_float')
    .reduce((sum, p) => sum + p.amount, 0);
  const isExample = payment === example;

  const ours = books?.balances.provider_float ?? 0;
  const theirs = statement?.balance ?? 0;
  const used = Boolean(books?.payments.length || statement?.lines.length);
  const match = used && ours === theirs;
  const run = books?.lastRun;
  const fixed = books?.reviews.filter((r) => r.runId === run?.id) ?? [];

  return (
    <section id="stage" className="stage" aria-label="Messages between the ledger and the provider">
      <div className="band heads">
        <h2>Our ledger</h2>
        <p>
          {isExample ? 'Example: ' : ''}
          {failureOf(payment)?.name ?? 'Payment'}
        </p>
        <h2>The provider</h2>
      </div>

      <Exchange key={payment.id} payment={payment} line={isExample ? exampleLine : line} live={props.live} />

      <div className="band outcome">
        <p>
          <State payment={payment} books={books} />
          <span>Booked {ugx(isExample ? payment.amount : booked)}</span>
        </p>
        <p>This payment</p>
        <p>{isExample || line ? `${ugx(line?.amount ?? payment.amount)} moved` : 'No money moved'}</p>
      </div>

      <div
        className={match ? 'band totals match' : 'band totals'}
        // Both totals share one size, chosen so the longer one fits its column.
        style={{ '--longest': Math.max(ugx(ours).length, ugx(theirs).length) } as CSSProperties}
      >
        <div>
          <h3>We say we hold</h3>
          <p className="figure">{ugx(ours)}</p>
        </div>
        <div className="verdict">
          <p aria-live="polite">
            {!used && 'Send a payment to start'}
            {match && <strong>The books match</strong>}
            {used && !match && (
              <>
                <strong>They differ by {ugx(Math.abs(ours - theirs))}</strong>
                <span>Only the statement shows fees and missed money</span>
              </>
            )}
          </p>
          {used && (
            <button className={match ? undefined : 'primary'} disabled={props.busy} onClick={props.onReconcile}>
              Reconcile with the statement
            </button>
          )}
          {run && (
            <div className="run">
              <p>
                Last run {time(run.at)}, {run.lines} statement {run.lines === 1 ? 'line' : 'lines'}
                {fixed.length === 0 && ', no mismatches'}
              </p>
              <ul>
                {fixed.map((r) => (
                  <li key={r.id}>
                    {reasons[r.reason] ?? r.reason}: {r.action[0].toLowerCase() + r.action.slice(1)}
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
        <div>
          <h3>It really holds</h3>
          <p className="figure">{ugx(theirs)}</p>
          <button disabled={props.busy} onClick={props.onDeposit}>
            Add unexpected money
          </button>
        </div>
      </div>
    </section>
  );
}

function State({ payment, books }: { payment: Payment; books: Books | null }) {
  // The ledger keeps "paid" as history, but the statement has since shown that no money came.
  const disproved = books?.reviews.some((r) => r.subject === payment.id && r.reason === 'not_on_statement');
  const state = disproved ? 'REVIEW' : payment.state;
  return <span className={`state ${state.toLowerCase()}`}>{states[state]}</span>;
}

function Journal({ books }: { books: Books }) {
  return (
    <section aria-labelledby="journal">
      <h2 id="journal">Ledger entries</h2>
      <p className="note">
        Every entry adds up to zero, and none can be edited. The database refuses both.
      </p>
      <div className="sheet scroll" tabIndex={0} role="region" aria-labelledby="journal">
        <table>
          <thead>
            <tr>
              <th scope="col" className="extra">Time</th>
              <th scope="col" className="entry">Entry</th>
              <th scope="col" className="extra">For</th>
              {Object.values(accounts).map((name) => (
                <th scope="col" key={name} className="number">
                  {name}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {books.entries.map((entry) => (
              <tr key={entry.id}>
                <td className="number time extra">{time(entry.at)}</td>
                <th scope="row">{kinds[entry.kind] ?? entry.kind}</th>
                <td className="extra">
                  <Id value={entry.subject} />
                </td>
                {Object.keys(accounts).map((code) => (
                  <td key={code} className="number">
                    {signed(entry.postings.find((p) => p.account === code)?.amount)}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr>
              <td className="extra" />
              <th scope="row">Balance</th>
              <td className="extra" />
              {Object.keys(accounts).map((code) => (
                <td key={code} className="number">
                  {signed(books.balances[code]) || '0'}
                </td>
              ))}
            </tr>
          </tfoot>
        </table>
      </div>
    </section>
  );
}

const grouped = (amount: string) => (/^\d+$/.test(amount) ? Number(amount).toLocaleString('en-GB') : amount);

const signed = (amount?: number) =>
  amount ? `${amount > 0 ? '+' : '\u2212'}${Math.abs(amount).toLocaleString('en-GB')}` : '';

const Id = ({ value }: { value: string }) => (
  <code title={value}>{value.slice(0, 8)}</code>
);
