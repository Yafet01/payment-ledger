import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import * as api from './api';
import type { Books, Payment, Statement } from './api';
import { accounts, describe, failures, kinds, reasons, states, time, ugx } from './words';

const STORED = 'sandbox';

export function App() {
  const [sandbox, setSandbox] = useState(() => localStorage.getItem(STORED));
  const [books, setBooks] = useState<Books | null>(null);
  const [statement, setStatement] = useState<Statement | null>(null);
  const [failure, setFailure] = useState(failures[0].number);
  const [amount, setAmount] = useState('5000');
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
    const payer = `2567000000${String(failure).padStart(2, '0')}`;
    if (unanswered.current?.payer !== payer || unanswered.current.amount !== amount) {
      unanswered.current = { payer, amount, key: crypto.randomUUID() };
    }
    const { key } = unanswered.current;
    void act(async (id) => {
      await api.pay(id, key, Number(amount), payer);
      unanswered.current = null;
      // On a phone the payments are below the form, out of sight.
      const payments = document.getElementById('payments');
      if (payments && payments.getBoundingClientRect().top > window.innerHeight) {
        payments.scrollIntoView();
      }
    });
  }

  const forPeople = books?.reviews.filter((r) => r.needsPerson) ?? [];

  return (
    <>
      <header>
        <p className="name">Payment ledger</p>
        <h1>Break a payment, then check the books</h1>
        <p>
          A mobile-money provider can go quiet, repeat itself or get things wrong. Choose a failure, and see whether this
          ledger still ends up with the right money. Everything here is simulated.
        </p>
      </header>

      <main>
        <form onSubmit={send} className="panel">
          <fieldset>
            <legend>What should go wrong?</legend>
            {failures.map((f) => (
              <label key={f.number} className="choice">
                <input
                  type="radio"
                  name="failure"
                  checked={failure === f.number}
                  onChange={() => setFailure(f.number)}
                />
                <span>
                  <strong>{f.name}</strong>
                  {failure === f.number && <small>{f.detail}</small>}
                </span>
              </label>
            ))}
          </fieldset>
          <label className="amount">
            Amount in UGX
            <input
              type="number"
              min={500}
              max={5000000}
              step={1}
              required
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
            />
          </label>
          <button className="primary" disabled={busy}>
            Send this payment
          </button>
          <button type="button" disabled={busy} onClick={() => act(api.deposit)}>
            Pay in money nobody asked for
          </button>
          <p role="alert" className="problem">
            {problem}
          </p>
        </form>

        <div className="results">
          <Comparison
            books={books}
            statement={statement}
            busy={busy}
            onReconcile={() => act(api.reconcile)}
          />

          <section aria-labelledby="payments">
            <h2 id="payments">Payments</h2>
            {books?.payments.length ? (
              books.payments.map((p) => <PaymentStory key={p.id} payment={p} />)
            ) : (
              <p className="empty">None yet. Send one to see each step the ledger takes.</p>
            )}
          </section>

          {forPeople.length > 0 && (
            <section aria-labelledby="people">
              <h2 id="people">For a person to check</h2>
              <ul className="reviews">
                {forPeople.map((r) => (
                  <li key={r.id}>
                    <strong>{reasons[r.reason] ?? r.reason}</strong>
                    <span>
                      {r.action}. <Id value={r.subject} />
                    </span>
                  </li>
                ))}
              </ul>
            </section>
          )}

          {books && books.entries.length > 0 && <Journal books={books} />}
        </div>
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

function Comparison(props: {
  books: Books | null;
  statement: Statement | null;
  busy: boolean;
  onReconcile: () => void;
}) {
  const ours = props.books?.balances.provider_float ?? 0;
  const theirs = props.statement?.balance ?? 0;
  const used = Boolean(props.books?.payments.length || props.statement?.lines.length);
  const run = props.books?.lastRun;
  const fixed = props.books?.reviews.filter((r) => r.runId === run?.id) ?? [];
  const match = used && ours === theirs;
  let verdict = 'Send a payment to start';
  if (used) {
    verdict =
      match
        ? 'The books match'
        : `They differ by ${ugx(Math.abs(ours - theirs))}. Fees and missed money only show on the statement, so reconcile to settle it.`;
  }
  return (
    <section aria-labelledby="compare" className="compare">
      <h2 id="compare">Do the books match?</h2>
      <dl className={match ? 'final' : undefined}>
        <div>
          <dt>Our ledger</dt>
          <dd>{ugx(ours)}</dd>
        </div>
        <div>
          <dt>Provider’s record</dt>
          <dd>{ugx(theirs)}</dd>
        </div>
      </dl>
      <p className={used ? (match ? 'verdict match' : 'verdict differ') : 'verdict'} aria-live="polite">
        {verdict}
      </p>
      <button className={used && !match ? 'primary' : undefined} disabled={props.busy || !used} onClick={props.onReconcile}>
        Reconcile with the statement
      </button>
      {run && (
        <div className="run">
          <p>
            Last reconciled at {time(run.at)} against {run.lines} statement {run.lines === 1 ? 'line' : 'lines'}.{' '}
            {fixed.length === 0 && 'No mismatches found.'}
          </p>
          {fixed.length > 0 && (
            <ul>
              {fixed.map((r) => (
                <li key={r.id}>
                  {reasons[r.reason] ?? r.reason}. {r.action}.
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}

function PaymentStory({ payment }: { payment: Payment }) {
  return (
    <article className="payment">
      <h3>
        <span>{ugx(payment.amount)}</span>
        <span className={`state ${payment.state.toLowerCase()}`}>{states[payment.state]}</span>
        <Id value={payment.id} />
      </h3>
      <ol>
        <li>
          <time>{time(payment.createdAt)}</time>
          <span>
            <strong>Payment saved</strong> before anything is sent.
          </span>
        </li>
        {payment.events.map((e) => {
          const { heard, did } = describe(e);
          return (
            <li key={e.id}>
              <time>{time(e.at)}</time>
              <span>
                <strong>{heard}.</strong> {did}
              </span>
            </li>
          );
        })}
      </ol>
    </article>
  );
}

function Journal({ books }: { books: Books }) {
  return (
    <section aria-labelledby="journal">
      <h2 id="journal">Ledger entries</h2>
      <p className="note">
        Every entry adds up to zero, and none can be edited. The database refuses both.
      </p>
      <div className="scroll" tabIndex={0} role="region" aria-labelledby="journal">
        <table>
          <thead>
            <tr>
              <th scope="col">Entry</th>
              <th scope="col">For</th>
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
                <th scope="row">{kinds[entry.kind] ?? entry.kind}</th>
                <td>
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
              <th scope="row" colSpan={2}>
                Balance
              </th>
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

const signed = (amount?: number) =>
  amount ? `${amount > 0 ? '+' : '\u2212'}${Math.abs(amount).toLocaleString('en-GB')}` : '';

const Id = ({ value }: { value: string }) => (
  <code title={value}>{value.slice(0, 8)}</code>
);
