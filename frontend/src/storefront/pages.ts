import type { PreviewSystem } from "../api/systems";
import { defaultProductOption, productHref, productModelSku, productModels, productName, productPages, systemRam } from "../data/productPages";
import { gamingShipping } from "../data/gamingShipping";
import { returnPolicy } from "../data/returnPolicy";

export const siteOrigin = "https://jonpc.com.au";
export type StorefrontPage = { kind: "product"; sku: string } | { kind: "gaming" | "mini" | "custom" | "ai" | "returns" };
export type StorefrontSnapshot = { page: StorefrontPage; systems: PreviewSystem[] };

export const collections = {
  gaming: { path: "/gaming-pcs/", label: "Gaming PCs", eyebrow: "Strike & Storm series", description: "Compare prebuilt gaming PCs from JON.PC in Melbourne, Australia. Explore GeForce RTX desktops with 16GB or 32GB of RAM and a 3-year warranty." },
  mini: { path: "/mini-pcs/", label: "Mini PCs", eyebrow: "Edge series", description: "Explore JON.PC Edge Mini PCs for work and local AI. Compare processors, memory and storage, with online ordering and pickup in West Melbourne." },
  custom: { path: "/custom-pcs/", label: "Custom PCs", eyebrow: "Make it yours", description: "Build a custom gaming PC or workstation with JON.PC in West Melbourne. Choose your parts and budget, then get an availability check and a reviewed quote." },
  ai: { path: "/ai-solutions/", label: "AI Solutions", eyebrow: "Compute with a purpose", description: "Plan local AI compute with JON.PC in West Melbourne, from compact PCs to tower and rack infrastructure. Submit your requirements for engineering review and a tailored quote." },
};

export function pageOptions(page: StorefrontPage, systems: PreviewSystem[]) {
  return page.kind === "product" ? systems.filter(system => productModelSku(system.sku) === page.sku) : [];
}

export function pageProduct(page: StorefrontPage, systems: PreviewSystem[]) {
  return page.kind === "product" ? defaultProductOption(page.sku, pageOptions(page, systems)) : undefined;
}

export function gamingName(system: PreviewSystem) {
  return productName(system.name).replace(/ (?:RTX )?(\d{4})/, " RTX $1") + " Gaming PC";
}

export function gamingGraphics(system: PreviewSystem) {
  return system.specifications.GPU.replace(/ (\d+GB) GDDR\d+$/, " ($1 VRAM)");
}

export function gamingDescription(system: PreviewSystem) {
  const { CPU, Memory, Storage } = system.specifications;
  const processor = CPU.split(" (")[0];
  const ram = Memory.split(" (")[0];
  return `${system.description ?? ""} This prebuilt gaming PC pairs an ${processor} with an ${gamingGraphics(system)}. You get ${ram} system memory and a ${Storage} SSD.`.trim();
}

export function pageMetadata(page: StorefrontPage, systems: PreviewSystem[]) {
  if (page.kind === "returns") {
    return {
      path: returnPolicy.path,
      title: `${returnPolicy.label} | JON.PC`,
      description: "Read the JON.PC returns and refunds policy for faulty products, return shipping costs and change-of-mind returns.",
      image: "/social/jonpc-share.jpg",
      label: returnPolicy.label,
    };
  }
  if (page.kind !== "product") {
    const collection = collections[page.kind];
    const title = page.kind === "gaming" ? "Prebuilt Gaming PCs Melbourne | Strike & Storm | JON.PC"
      : page.kind === "custom" ? "Custom Gaming PCs & Workstations Melbourne | JON.PC"
      : `${collection.label} Melbourne | JON.PC`;
    return { path: collection.path, title, description: collection.description, image: "/social/jonpc-share.jpg", label: collection.label };
  }
  const system = pageProduct(page, systems);
  if (!system || !productPages[page.sku]) throw new Error(`Missing public product: ${page.sku}`);
  const name = productName(system.name);
  const ram = systemRam(system.sku);
  const title = ram ? gamingName(system) : `${name} Mini PC`;
  const description = ram
    ? `${title} with ${system.specifications.CPU.split(" (")[0]} and ${ram}GB DDR5 RAM. ${system.description ?? ""} Pickup in West Melbourne.`
    : `${name} from JON.PC in West Melbourne. ${system.recommendedFor ?? "Explore full system specifications"}. View specifications, current price and availability, and order online.`;
  return { path: productHref(page.sku), title: `${title} | JON.PC Melbourne`, description, image: productPages[page.sku].image, label: name };
}

export function pageStructuredData(page: StorefrontPage, systems: PreviewSystem[]) {
  const meta = pageMetadata(page, systems);
  const url = siteOrigin + meta.path;
  const system = pageProduct(page, systems);
  const ram = system && systemRam(system.sku);
  const collection = system ? collections[system.productRange === "Compact AI" ? "mini" : "gaming"] : null;
  const crumbs = [{ "@type": "ListItem", position: 1, name: "Home", item: siteOrigin + "/" },
    ...(collection ? [{ "@type": "ListItem", position: 2, name: collection.label, item: siteOrigin + collection.path }] : []),
    { "@type": "ListItem", position: collection ? 3 : 2, name: meta.label, item: url }];
  return {
    "@context": "https://schema.org",
    "@graph": [
      { "@type": "BreadcrumbList", itemListElement: crumbs },
      ...(system ? [{ "@type": "Product", "@id": url + "#product", sku: system.sku,
        name: ram ? `JON.PC ${gamingName(system)} – ${ram}GB RAM` : system.name,
        ...(ram ? { alternateName: meta.label, category: "Computers > Desktop Computers > Gaming PCs" } : {}),
        url, image: [new URL(meta.image, siteOrigin).href], description: ram ? gamingDescription(system) : system.description ?? meta.description,
        brand: { "@type": "Brand", name: "JON.PC" },
        additionalProperty: Object.entries(system.specifications).map(([name, value]) => ({ "@type": "PropertyValue", name, value })),
        offers: { "@type": "Offer", url, priceCurrency: "AUD", price: (system.priceCents / 100).toFixed(2),
          ...(ram ? { shippingDetails: gamingShipping } : {}),
          availability: `https://schema.org/${system.available && system.saleEnabled ? "InStock" : "OutOfStock"}`,
          itemCondition: "https://schema.org/NewCondition", seller: { "@id": siteOrigin + "/#business" } },
      }] : [{ "@type": page.kind === "gaming" || page.kind === "mini" ? "CollectionPage" : "WebPage", "@id": url,
        name: meta.label, url, description: meta.description,
        ...(page.kind === "gaming" || page.kind === "mini" ? { mainEntity: { "@type": "ItemList", itemListElement: [...productModels(systems)]
          .filter(([, options]) => (options[0].productRange === "Compact AI") === (page.kind === "mini"))
          .map(([sku, options], index) => ({ "@type": "ListItem", position: index + 1, url: siteOrigin + productHref(sku), name: productName(options[0].name) })) } } : {}),
      }]),
    ],
  };
}
