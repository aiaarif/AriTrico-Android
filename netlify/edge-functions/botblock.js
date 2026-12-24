// Netlify Edge Function: refuse known scrapers, AI crawlers and script clients.
const BLOCK = /(gptbot|chatgpt|oai-searchbot|claudebot|claude-web|anthropic|perplexity|ccbot|bytespider|amazonbot|applebot-extended|facebookbot|meta-externalagent|cohere|diffbot|imagesift|omgili|youbot|petalbot|semrush|ahrefs|mj12bot|dotbot|scrapy|python-requests|python-urllib|aiohttp|httpx|curl\/|wget|libwww|go-http-client|okhttp|axios|node-fetch|headless|phantomjs|puppeteer|playwright|selenium|httrack|webcopy|sitesucker|teleport)/i;
export default async (request, context) => {
  const ua = request.headers.get("user-agent") || "";
  if (new URL(request.url).pathname === "/robots.txt") return context.next();
  if (!ua || BLOCK.test(ua)) {
    return new Response("Forbidden", { status: 403, headers: { "content-type": "text/plain", "x-robots-tag": "noindex, noai" } });
  }
  return context.next();
};
export const config = { path: "/*" };
