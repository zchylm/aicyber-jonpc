For JON.PC storefront, transaction, email or release changes and testing, follow [the project verification checklist](skills/jonpc-verification/SKILL.md).

## Verification scope

For routine edits, run the smallest tests that exercise the changed behaviour
and its affected callers, shared state and downstream results. Start with the
failing case. Expand if a test fails, shared contracts change, or the impact
cannot be bounded. A new regression belongs in the regular suite but does not
require running that entire suite after each edit.

Reuse results only when the relevant code, dependencies, fixtures, tests and
environment are unchanged. Label earlier evidence separately from new runs.
Record the scope, reason, result and remaining risk briefly. Show counts and
the first actionable failure instead of dumping successful logs.

Keep mandatory CI and full release-candidate verification intact. Recheck
the final integrated candidate before release. Never repeat external sends
or payment attempts simply to refresh evidence.

## Choosing additional tests

Start with the requested behaviour. Independently add focused checks when the
code, observed failures or shared state suggest a credible adjacent risk. Weigh
likelihood, customer impact and how hard the failure would be to detect or undo.
Prioritise money, account privacy, order integrity, stock and fulfilment.

For example, when testing a Stripe return after sign-out, consider a session
that expires during payment and a webhook that arrives before the buyer signs
back in. Check that only the owner can see the result and the order settles once.

If a defect is confirmed, reproduce it with a failing test where practical,
keep the regression test and verify the fix. Report material extra checks,
why they mattered, what was observed and what remains unverified. Stop expanding
when further cases add little evidence. Preserve required release checks and
existing approval boundaries. Leave unrelated changes out of the task.
