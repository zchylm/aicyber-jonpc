#!/usr/bin/env bash
# Run from any directory. Never use an existing database or local payment keys.
set -euo pipefail
umask 077
root=$(cd "$(dirname "$0")/../../.." && pwd)
mode=${1:-unit}
results="$root/skills/jonpc-verification/scripts/check_results.py"
case "$mode" in
  unit|db|web|ui) ;;
  all)
    failed=0
    for check in unit db ui; do
      echo "== JON.PC $check =="
      if ! bash "$0" "$check"; then echo "BLOCKED OR FAILED: $check" >&2; failed=1; fi
    done
    exit "$failed"
    ;;
  *) echo 'Expected unit, db, web, ui or all' >&2; exit 2 ;;
esac
work=$(mktemp -d /tmp/jonpc-check.XXXXXXXX)
cleanup() {
  if [[ -f "$work/pg/postmaster.pid" ]]; then
    pg_ctl -D "$work/pg" -w -m fast stop || { echo "Inspect $work before cleanup" >&2; exit 1; }
  fi
  rm -rf -- "$work"
}
trap cleanup EXIT
if [[ "$mode" == web || "$mode" == ui ]]; then
  # Only the disposable build uses this frozen catalogue and a non-routable API.
  [[ -x "$root/frontend/node_modules/.bin/tsc" ]] || { echo "Run npm ci in frontend first" >&2; exit 1; }
  rsync -a --exclude='.env*' --exclude='dist/' --exclude='.prerender/' --exclude=node_modules "$root/frontend/" "$work/frontend/"
  ln -s "$root/frontend/node_modules" "$work/frontend/node_modules"
  cp "$root/skills/jonpc-verification/scripts/fixture.mjs" "$work/"
  cp "$root/skills/jonpc-verification/fixtures/catalogue.json" "$work/"
  # The SEO check compares published delivery coverage with the backend postcode set.
  controller=backend/src/main/java/com/aicyber/backend/order/controller/DeliveryDetailsController.java
  mkdir -p "$work/$(dirname "$controller")"
  cp "$root/$controller" "$work/$controller"
  cd "$work/frontend"
  export VITE_API_BASE_URL=https://shop.invalid VITE_BASE_PATH=/ VITE_JONPC_INTERNAL_DEMO=false
  export VITE_JONPC_BANK_TRANSFER=true VITE_JONPC_STRIPE=true VITE_JONPC_STRIPE_TEST_MODE=false
  export VITE_JONPC_GA4_ID=G-TESTONLY
  npm run lint
  NODE_OPTIONS="--import=../fixture.mjs" npm run build
  npm run check:seo
  export CI=1 JONPC_TEST_BASE_URL=http://127.0.0.1:17895
  if [[ "$mode" == web ]]; then
    npm run test:storefront -- --list
    echo 'Build only. Browser tests listed, not executed.'
  else
    npm run test:storefront -- --forbid-only
    python3 "$results" playwright ../output/seo-regression-fix/ui-tests.json
  fi
  exit 0
fi
rsync -a --exclude='*-private.properties' --exclude='.DS_Store' "$root/backend/src" "$root/backend/pom.xml" "$work/"
cd "$work"
mkdir -p src/test/resources/mockito-extensions
echo mock-maker-subclass > src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker
echo 'probe=harmless' > src/main/resources/application-local-private.properties
export JON_PC_DB_URL=jdbc:postgresql://127.0.0.1:1/disabled JON_PC_DB_PASSWORD=unused
run_tests() {
  local suites=$1
  shift
  env -i PATH="$PATH" HOME="$HOME" JAVA_HOME="${JAVA_HOME:-}" LANG=en_US.UTF-8 \
    JON_PC_DB_URL="$JON_PC_DB_URL" JON_PC_DB_USERNAME=verify JON_PC_DB_PASSWORD="$JON_PC_DB_PASSWORD" \
    JON_PC_JWT_SECRET=isolated-test-only-012345678901234567890123456789 \
    JON_PC_STRIPE_SECRET_KEY=sk_test_fixture JON_PC_STRIPE_WEBHOOK_SECRET=whsec_fixture \
    JON_PC_STRIPE_FRONTEND_URL=http://127.0.0.1:5174 JON_PC_BANK_NAME=Fixture \
    JON_PC_BANK_ACCOUNT_NAME=Test JON_PC_BANK_ACCOUNT_NUMBER=00000000 JON_PC_BANK_BSB=000000 \
    mvn ${JONPC_OFFLINE:+-o} -Djonpc.email.provider=local -Djonpc.email.dispatch-enabled=false \
      -Djonpc.agent.runner-enabled=false -Dtest="$suites" "$@"
  python3 "$results" junit target/surefire-reports "$suites"
}
if [[ "$mode" == unit ]]; then
  python3 -B "$root/skills/jonpc-verification/scripts/test_results.py"
  run_tests OrderHistoryServiceTest,StripePropertiesTest,JonPcKnowledgeContextServiceTest,ChatServiceTest,ConfiguratorRecommendationServiceTest,ConfiguratorValidationServiceTest,ConfiguratorCompatibilityServiceTest,ConfiguratorRequestServiceTest,ConfiguratorCatalogTest,SavedBuildServiceTest,ResendWebhookVerifierTest,EmailTemplateFactoryTest,CustomerMailTest,EmailOutboxServiceTest,GstCalculatorTest,InvoicePdfRendererTest,CheckoutSafetyTest,StripeSignedEventTest package
  for artifact in target/*.jar; do
    jar tf "$artifact" > entries
    if grep -E -- '(^|/)[^/]*-private\.properties$' entries; then
      echo 'Private configuration found in JAR' >&2
      exit 1
    fi
    grep -q 'BOOT-INF/classes/application.properties$' entries
    echo "Verified $artifact without private properties"
  done
  exit 0
fi

# A private socket handles setup. JDBC uses loopback with a random password.
port=$((20000 + RANDOM))
JON_PC_DB_PASSWORD=$(openssl rand -hex 24)
printf '%s\n' "$JON_PC_DB_PASSWORD" > password
initdb -D "$work/pg" -U verify -A scram-sha-256 --auth-local=trust --pwfile="$work/password" -E UTF8 --no-locale
pg_ctl -D "$work/pg" -l "$work/pg.log" -o "-h 127.0.0.1 -k $work -p $port" -w start
# Rehearse the real V41 -> V44 SQL on a separate, disposable fixture database.
createdb -U verify -h "$work" -p "$port" jonpc_preflight
fixture_db() {
  psql -X -q -v ON_ERROR_STOP=1 -U verify -h "$work" -p "$port" -d jonpc_preflight "$@"
}
migrations="$root/backend/src/main/resources/db/migration"
checks="$root/skills/jonpc-verification"
for version in {1..36} 39 40 41; do
  fixture_db -1 -f "$migrations/V${version}__"*.sql
done
fixture_db -f "$checks/scripts/preflight.sql"
fixture_db -f "$checks/fixtures/migration.sql"
if fixture_db -f "$checks/scripts/preflight.sql" > result 2>&1; then
  echo "Conflicting synthetic orders passed preflight" >&2
  exit 1
fi
grep -Fq 'overlap=1 payment=1 stock=1 discount=1 lines=0 invoices=1' result || { cat result; exit 1; }
fixture_db -f "$checks/fixtures/migration-control.sql"
fixture_db -f "$checks/scripts/preflight.sql"
fixture_db -1 -f "$migrations/V42__protect_active_checkouts.sql"
fixture_db -1 -f "$migrations/V43__invoice_line_unit_rounding.sql"
fixture_db -1 -f "$migrations/V44__index_email_events_by_message.sql"
test "$(fixture_db -Atc "SELECT count(*) FROM system_sale_reservations WHERE expires_at = 'infinity'")" = 1
# The old constraint rejects an odd line net distributed over two units.
fixture_db -c "UPDATE sales_invoice_lines SET quantity=2, unit_price_ex_gst_cents=87 WHERE description_snapshot='test'"
fixture_db -f "$checks/scripts/preflight.sql"
if fixture_db -c "UPDATE sales_invoice_lines SET unit_price_ex_gst_cents=88 WHERE description_snapshot='test'" > result 2>&1; then
  echo "Out-of-range unit rounding accepted" >&2
  exit 1
fi
grep -Fq 'sales_invoice_lines_amounts_check' result
echo "V41 to V44 preflight checks passed"
createdb -U verify -h "$work" -p "$port" jonpc_verify
JON_PC_DB_URL="jdbc:postgresql://127.0.0.1:$port/jonpc_verify"
run_tests AdminSecurityIntegrationTest,AdminInventoryIntegrationTest,AdminInvoiceIntegrationTest,CustomBuildReviewIntegrationTest,AuthControllerIntegrationTest,StorefrontAccountIntegrationTest,EmailVerificationServiceIntegrationTest,EmailVerificationDisabledIntegrationTest,PasswordResetServiceIntegrationTest,InvoiceSecurityIntegrationTest,EmailProviderSelectionIntegrationTest,EmailOutboxIntegrationTest,BankTransferWorkflowIntegrationTest,StripePaymentWorkflowServiceIntegrationTest,MockPaymentWorkflowServiceIntegrationTest,OrderCancellationIntegrationTest,DeliveryDetailsValidationIntegrationTest,CartCheckoutIntegrationTest,SystemSaleAllocationIntegrationTest test
run_tests CheckoutConcurrencyIntegrationTest -Djonpc.isolatedTests=true test
