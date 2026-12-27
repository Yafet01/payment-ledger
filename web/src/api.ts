export type PaymentEvent = {
  id: number;
  source: 'request' | 'callback' | 'status_check' | 'statement';
  status: 'PENDING' | 'SUCCESSFUL' | 'FAILED' | 'NOT_FOUND' | 'NO_ANSWER';
  amount: number | null;
  outcome: string;
  times: number;
  at: string;
};

export type Payment = {
  id: string;
  amount: number;
  payer: string;
  state: 'CREATED' | 'PENDING' | 'UNKNOWN' | 'SUCCEEDED' | 'FAILED' | 'REVIEW';
  createdAt: string;
  checking: boolean;
  events: PaymentEvent[];
};

export type Books = {
  expiresAt: string;
  balances: Record<string, number>;
  payments: Payment[];
  entries: {
    id: number;
    kind: string;
    at: string;
    subject: string;
    postings: { account: string; amount: number }[];
  }[];
  reviews: { id: number; subject: string; reason: string; action: string; needsPerson: boolean; runId: number | null }[];
  lastRun: { id: number; at: string; lines: number; ledgerBalance: number; providerBalance: number } | null;
};

export type Statement = { balance: number; lines: { txId: string; reference: string | null; amount: number; fee: number }[] };

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function call<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, init);
  const text = await response.text();
  if (!response.ok) {
    let reason = 'The server had a problem. Please try again.';
    try {
      reason = JSON.parse(text).detail ?? reason;
    } catch {
      // not JSON, so there is no better reason to show
    }
    throw new ApiError(response.status, reason);
  }
  return (text ? JSON.parse(text) : undefined) as T;
}

export const openSandbox = () => call<{ id: string }>('/api/sandboxes', { method: 'POST' });
export const readBooks = (sandbox: string) => call<Books>(`/api/sandboxes/${sandbox}`);
export const readStatement = (sandbox: string) => call<Statement>(`/provider/accounts/${sandbox}/statement`);
export const reconcile = (sandbox: string) =>
  call<void>(`/api/sandboxes/${sandbox}/reconciliations`, { method: 'POST' });
export const deposit = (sandbox: string) => call<void>(`/provider/accounts/${sandbox}/deposits`, { method: 'POST' });
export const pay = (sandbox: string, key: string, amount: number, payer: string) =>
  call<{ id: string }>(`/api/sandboxes/${sandbox}/payments`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify({ amount, payer }),
  });
