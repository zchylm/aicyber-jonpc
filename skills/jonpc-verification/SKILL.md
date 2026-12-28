---
name: jonpc-verification
description: Verify JON.PC storefront, transactional email, checkout, delivery, payment retries, stock and Founder reservations, invoices, customer-facing checkout changes and backend release packaging. Use after relevant edits and before a launch recommendation.
---

# JON.PC verification

Start by reading the relevant diff and identifying the buyer action, expected state,
and observable failure. Reproduce with a failing test where possible. Preserve
unrelated work. Do not use production credentials, send mail, make live payments,
or run migrations on a shared database to verify a local change.

## Run from the repository root

For a routine edit, use a focused test class, test name or browser scenario
with the isolation rules below. The modes are broader checks. Run the
smallest relevant mode when wider coverage is warranted, using
`bash skills/jonpc-verification/scripts/verify.sh MODE`. Use `all` for a final
release candidate. Never mark an unrun group as passed.

| Change | First checks | Expand when needed |
|---|---|---|
| Invoice GST or rounding | Amounts, mixed quantities and rounding regressions | A schema or settlement change also needs disposable PostgreSQL, payment replay, allocation, PDF and mail amount checks. Reuse unrelated UI results during development. |
| Checkout return | Success, cancellation and expired sign-in on the return page | Include backend status, ownership and duplicate settlement if the API or auth contract changed. |
| Email wording | Render affected HTML and text with fixtures | Add PDF, deep link or outbox checks when their inputs or behaviour change. Real delivery requires a separate controlled check. |
| Documentation or instructions | Review the diff and referenced paths | Run affected commands only if their execution changed. |

| MODE | Use for | Evidence |
| --- | --- | --- |
| `unit` | Backend, email templates, packaging | Selected Java tests, including mail captured in memory, plus a private-properties marker check on the repackaged JAR |
| `db` | Payment, stock, quotes, orders, mail retries | Fresh temporary PostgreSQL, Flyway migrations, integration tests and a race for the last Founder slot and last unit |
| `web` | Frontend, navigation, SEO | ESLint, TypeScript, production build, SEO and browser test discovery only |
| `ui` | Customer-facing interactions | All web checks plus Playwright against a temporary preview, including 320, 390 and 1440 px |
| `all` | Every release candidate | Run unit, db and ui independently. Nonzero status blocks release even if other groups pass. |

Use JDK 17 (release image) or 21, Maven, Python 3, rsync, PostgreSQL server tools, OpenSSL,
Node 22 and Playwright Chromium. Run `npm ci` and `npx playwright install chromium`
from `frontend` when dependencies are missing. With a warm Maven cache set
`JONPC_OFFLINE=1`. The database runner requires a non-root user and discards
inherited database settings. The front-end runner uses the frozen 12-SKU
catalogue under `fixtures/` and never publishes its build. Check the live catalogue
separately. The verification workflow in `.github/workflows/verify-jonpc.yml`
runs via the storefront workflow on PRs, pushes to main or `codex/verify-jonpc-*`,
and manual dispatch. It has read-only repository permissions. CI runs unit, db and ui
independently. Missing selected Java suites, skipped tests, flaky browser tests and
empty results fail verification. The isolated build uses a dummy analytics ID.

## Release boundaries

- Compare the current branch with the freshly fetched target branch. If they
  diverge, integrate only the approved changes on the target version. Never
  overwrite newer work with a stale workspace. Keep unrelated edits intact.
- Push the reviewed candidate to a verification branch, record the tested SHA,
  and inspect all three jobs. A verification push cannot deploy to Azure. Review
  any code changes after the run and reverify the resulting commit.
- Azure deployment requires a successful verification run on main and a separate test of
  the publishable frontend build. The frontend checks do not certify
  external payment, email, backup or migration readiness. Hold the merge until
  the required staging checks below pass. Keep the prior revision for recovery.
- Report the before/after change, observed evidence, remaining risks and which
  of local, remote, staging and production actually changed. Escalate access
  blockers and consequential choices with their specific impact.

Run `git diff --check` and review the exact release diff. Record the commit, local
changes, commands, observed test counts, skipped or blocked checks, and required
follow-up. Never report a simulation as a real purchase. A green automation run
still requires the staging and release checks below. A blocked check stays open.

## Email checks

- Submit a custom build with a different recommended GPU. Both messages must
  show the selected components, omit private notes and avoid promising a quote.
- Test a two-model invoice with quantities, discount and delivery. The HTML and
  plain text must agree with the PDF and charged total. Check the signed-in
  link to the correct request or order and denial for a second account.
- Interrupt after invoice issuance and before the first send. Confirm a single
  outbox key per attempt. Retry a transient failure, replay the worker and check
  the matching attempt only. Check that manual resend creates a separate attempt.
  Provider acceptance and inbox delivery are separate observations.
  Replay a bounce before the send response and after it. A delayed or duplicate
  notification must not hide the failure or change a different attempt.
- In staging, use a controlled mailbox for delivery, failure and bounce checks.
  Never send customer messages from this test suite.

## Customer and operations checks

- Refreshing a product may restore the default 32 GB selection. A saved order
  must preserve its chosen SKU, memory, quantity and quoted subtotal.
- Test pickup to metro delivery (+A$25), the reverse, and an address-only edit.
  Preserve the buyer's name and phone. Never reuse a pickup location as home.
  Compare the order snapshot, amount, invoice and dispatch details.
- Resume the same pending payment on reopen. Back leaves it unchanged. Edit
  requires explicit confirmation. Never offer edit while settling or reviewing.
  At 320, 390 and 1440 px, check long order IDs, focus, touch targets, overflow,
  one discount line and one obvious primary action.
- Retry, switch provider, simulate a lost response, replay webhooks out of order,
  and check the receipt amount and currency. Confirm one invoice, allocation and
  order transition. A conflicting late receipt requires reconciliation.
- Race two buyers for the last unit and last Founder place. Report a transfer
  before its deadline, pass the deadline, then approve or reject. Unreported
  expired transfers release their holds. Inspect unresolved PROCESSING payments
  daily until resolved. Never release a reported payment on a timer alone.

## Before deploying V42 through V44

Run `psql -X -v ON_ERROR_STOP=1 -f skills/jonpc-verification/scripts/preflight.sql`
against an authorised V41 restore using read-only credentials. The transaction
checks overlapping attempts, processing amounts and currencies, holds, invoice
rounding and totals. Review discrepancies with provider records before migration.
Never use the synthetic control fixture to repair orders. Rehearse all three migrations
on a disposable restore, verify the retained backup and recheck concurrent changes
before cutover. A clean empty test database cannot prove production data quality.

On staging verify a signed Stripe test webhook and a delayed payment end to end.
Inspect the actual release image and retained builds privately, without logging
secret values. Keep release approval separate from local verification.
