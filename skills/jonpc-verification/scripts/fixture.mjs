import { readFile } from 'node:fs/promises';

// Preloaded only by the isolated verification build. Fail on unexpected endpoints.
globalThis.fetch = async url => {
  if (String(url) !== 'https://shop.invalid/api/systems/preview') throw new Error('Unexpected verification request');
  return new Response(await readFile(new URL('./catalogue.json', import.meta.url)));
};
