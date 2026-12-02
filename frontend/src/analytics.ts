const measurementId = import.meta.env.VITE_JONPC_GA4_ID;
const marketingParameters = new Set(["utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term", "utm_id", "srsltid"]);

type CommerceItem = { sku: string; name: string; priceCents: number; quantity: number };

type AnalyticsWindow = Window & { dataLayer?: unknown[] };
let started = false;

function tag(...parameters: unknown[]): void;
function tag() {
  const browser = window as AnalyticsWindow;
  // The Google tag snippet queues commands as arguments objects.
  // eslint-disable-next-line prefer-rest-params
  (browser.dataLayer ??= []).push(arguments);
}

export function startAnalytics() {
  if (started || !/^G-[A-Z0-9]+$/.test(measurementId ?? "") || window.location.hostname !== "jonpc.com.au") return;
  const navigatorPrivacy = navigator as Navigator & { globalPrivacyControl?: boolean };
  if (navigatorPrivacy.globalPrivacyControl || navigator.doNotTrack === "1" || window.location.hash.startsWith("#/admin")) return;
  const currentUrl = new URL(window.location.href);
  const referrer = document.referrer ? new URL(document.referrer) : null;
  // Automatic collection can read the browser URL even when a page_location is set.
  if (!hasOnlyMarketingParameters(currentUrl) || (referrer && !hasOnlyMarketingParameters(referrer))) return;

  started = true;
  currentUrl.hash = "";
  tag("js", new Date());
  tag("config", measurementId, {
    page_location: currentUrl.href,
    page_referrer: referrer ? referrer.origin + (referrer.origin === currentUrl.origin ? referrer.pathname : "/") : "",
    allow_google_signals: false,
    allow_ad_personalization_signals: false,
  });
  const script = document.createElement("script");
  script.async = true;
  script.src = `https://www.googletagmanager.com/gtag/js?id=${measurementId}`;
  script.referrerPolicy = "origin";
  document.head.append(script);
}

function hasOnlyMarketingParameters(url: URL) {
  return [...url.searchParams].every(([key, value]) => marketingParameters.has(key) && /^[a-z0-9_.+-]{1,200}$/i.test(value));
}

export function recordCommerceEvent(event: "view_item" | "add_to_cart" | "begin_checkout", items: CommerceItem[]) {
  if (!started || items.length === 0) return;
  tag("event", event, {
    currency: "AUD",
    value: items.reduce((total, item) => total + item.priceCents * item.quantity, 0) / 100,
    items: items.map(item => ({
      item_id: item.sku,
      item_name: item.name,
      price: item.priceCents / 100,
      quantity: item.quantity,
    })),
  });
}
