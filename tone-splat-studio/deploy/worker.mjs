/**
 * Tone-Splat web studio Worker entrypoint for Freebuff Sites.
 * Serves the built Vite SPA from env.ASSETS. Client routes (if added later) fall back to "/".
 */
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const isAsset = url.pathname.startsWith('/assets/') || /\.[a-zA-Z0-9]+$/.test(url.pathname);
    let response = await env.ASSETS.fetch(request);
    if (response.status === 404 && request.method === 'GET' && !isAsset) {
      const fallback = new URL('/', url);
      response = await env.ASSETS.fetch(new Request(fallback, request));
    }
    return response;
  },
};
