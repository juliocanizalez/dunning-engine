create table webhook_event (
  event_id text primary key,
  type text not null,
  invoice_id text not null,
  received_at timestamptz not null
);

create index webhook_event_succeeded on webhook_event (invoice_id) where type = 'payment.succeeded';

create table dunning_case (
  id uuid primary key,
  invoice_id text not null unique,
  subscription_id text not null,
  amount_minor bigint not null check (amount_minor > 0),
  currency text not null,
  state text not null check (state in ('RETRYING', 'SUSPENDED', 'RECOVERED', 'CANCELLED')),
  attempts int not null check (attempts >= 0),
  next_attempt_at timestamptz,
  claimed_until timestamptz,
  opened_at timestamptz not null,
  updated_at timestamptz not null,
  check ((state = 'RETRYING') = (next_attempt_at is not null))
);

create index dunning_case_by_state on dunning_case (state, opened_at desc, id);

create index dunning_case_due on dunning_case (next_attempt_at) where state = 'RETRYING';

create table case_transition (
  id bigint generated always as identity primary key,
  case_id uuid not null references dunning_case (id),
  from_state text,
  to_state text not null,
  cause text not null,
  actor text not null,
  attempts int not null,
  occurred_at timestamptz not null
);

create index case_transition_by_case on case_transition (case_id, id);

create function reject_transition_change() returns trigger language plpgsql as $$
begin
  raise exception 'case_transition is append-only';
end
$$;

create trigger case_transition_append_only
  before update or delete on case_transition
  for each row execute function reject_transition_change();

create trigger case_transition_no_truncate
  before truncate on case_transition
  for each statement execute function reject_transition_change();
