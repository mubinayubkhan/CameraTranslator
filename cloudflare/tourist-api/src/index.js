const CACHE_TTL_SECONDS = 3600;
const MAX_SPAN_DEGREES = 0.18;
const ALLOWED_CATEGORIES = new Set(["All", "Attractions", "Nature", "Food & drink", "Culture", "Halal food", "Mosques"]);

function json(body, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
      ...extraHeaders,
    },
  });
}

function queryFor(box, category) {
  const [south, west, north, east] = box;
  const bbox = `${south},${west},${north},${east}`;
  const selectors = {
    Attractions: `nwr["tourism"~"attraction|museum|gallery|zoo|theme_park|viewpoint|aquarium|artwork"](${bbox});nwr["historic"](${bbox});`,
    Nature: `nwr["leisure"~"park|garden|nature_reserve|beach_resort"](${bbox});nwr["natural"~"beach|cave|peak|waterfall"](${bbox});`,
    "Food & drink": `nwr["amenity"~"restaurant|cafe|bar|pub|food_court"](${bbox});nwr["diet:halal"~"yes|only"](${bbox});nwr["diet:vegetarian"~"yes|only"](${bbox});nwr["diet:vegan"~"yes|only"](${bbox});`,
    "Halal food": `nwr["diet:halal"~"yes|only"](${bbox});`,
    Mosques: `nwr["amenity"="place_of_worship"]["religion"="muslim"](${bbox});nwr["building"="mosque"](${bbox});`,
    Culture: `nwr["historic"](${bbox});nwr["tourism"~"museum|gallery|artwork"](${bbox});`,
    All: `nwr["tourism"~"attraction|museum|gallery|zoo|theme_park|viewpoint|aquarium|artwork"](${bbox});nwr["historic"](${bbox});nwr["leisure"~"park|garden|nature_reserve|beach_resort"](${bbox});nwr["natural"~"beach|cave|peak|waterfall"](${bbox});nwr["amenity"~"restaurant|cafe|bar|pub"](${bbox});nwr["diet:halal"~"yes|only"](${bbox});nwr["amenity"="place_of_worship"]["religion"="muslim"](${bbox});nwr["building"="mosque"](${bbox});`,
  };
  return `[out:json][timeout:25];(${selectors[category]});out center;`;
}

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") return new Response(null, {
      status: 204,
      headers: {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Allow-Methods": "POST, OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type",
      },
    });
    if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);

    let input;
    try { input = await request.json(); }
    catch { return json({ error: "invalid_json" }, 400); }


    // Nationwide OpenStreetMap business/place search (Portugal + Spain).
    if (input?.action === "business_search") {
      const query = String(input.query || "").trim().slice(0, 160);
      if (query.length < 2) return json({ error: "query_too_short" }, 400);
      const cacheKey = new Request(
        `https://tourist-explorer-cache.invalid/business-search/v1/${encodeURIComponent(query.toLowerCase())}`
      );
      const cache = caches.default;
      const cached = await cache.match(cacheKey);
      if (cached) {
        const headers = new Headers(cached.headers);
        headers.set("X-Business-Search-Cache", "HIT");
        return new Response(cached.body, { status: cached.status, headers });
      }
      const upstreamUrl = new URL("https://nominatim.openstreetmap.org/search");
      upstreamUrl.searchParams.set("q", query);
      upstreamUrl.searchParams.set("countrycodes", "es,pt");
      upstreamUrl.searchParams.set("format", "jsonv2");
      upstreamUrl.searchParams.set("addressdetails", "1");
      upstreamUrl.searchParams.set("extratags", "1");
      upstreamUrl.searchParams.set("namedetails", "1");
      upstreamUrl.searchParams.set("limit", "8");
      let upstream;
      try {
        upstream = await fetch(upstreamUrl.toString(), {
          headers: { "Accept": "application/json", "User-Agent": "CameraTranslator-TouristExplorer/1.5 (Android app)" },
        });
      } catch {
        return json({ error: "business_search_unavailable" }, 502);
      }
      if (!upstream.ok) return json({ error: "business_search_upstream_error", upstream_status: upstream.status }, 502);
      let results;
      try { results = await upstream.json(); }
      catch { return json({ error: "business_search_invalid_response" }, 502); }
      const response = json({ results: Array.isArray(results) ? results : [] });
      const cachedResponse = new Response(response.clone().body, {
        status: 200,
        headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "public, max-age=86400" },
      });
      ctx.waitUntil(cache.put(cacheKey, cachedResponse));
      const headers = new Headers(response.headers);
      headers.set("X-Business-Search-Cache", "MISS");
      return new Response(response.body, { status: 200, headers });
    }

    // Trustpilot lookups are on-demand and cached independently from Overpass.
    if (input?.action === "trustpilot_details" || input?.action === "trustpilot_reviews") {
      if (!env.OPENWEB_NINJA_API_KEY) return json({ error: "trustpilot_not_configured" }, 503);
      const rawDomain = String(input.domain || "").trim().toLowerCase();
      const domain = rawDomain.replace(/^https?:\/\//, "").replace(/^www\./, "").split(/[/?#]/)[0];
      if (!domain || domain.length > 253 ||
          !/^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\.[a-z]{2,}$/i.test(domain)) {
        return json({ error: "invalid_domain" }, 400);
      }
      const locale = /^[a-z]{2}-[A-Z]{2}$/.test(String(input.locale || ""))
        ? String(input.locale) : "es-ES";
      const endpoint = input.action === "trustpilot_reviews" ? "company-reviews" : "company-details";
      const cacheKey = new Request(
        `https://tourist-explorer-cache.invalid/trustpilot/v1/${endpoint}/${encodeURIComponent(domain)}/${locale}`
      );
      const cache = caches.default;
      const cached = await cache.match(cacheKey);
      if (cached) {
        const headers = new Headers(cached.headers);
        headers.set("X-Trustpilot-Cache", "HIT");
        return new Response(cached.body, { status: cached.status, headers });
      }
      const upstreamUrl = new URL(`https://api.openwebninja.com/trustpilot-company-and-reviews/${endpoint}`);
      upstreamUrl.searchParams.set("company_domain", domain);
      upstreamUrl.searchParams.set("locale", locale);
      if (endpoint === "company-reviews") {
        upstreamUrl.searchParams.set("page", "1");
        upstreamUrl.searchParams.set("sort", "most_relevant");
        upstreamUrl.searchParams.set("date_posted", "any");
      }
      let upstream;
      try {
        upstream = await fetch(upstreamUrl.toString(), {
          method: "GET",
          headers: { "x-api-key": env.OPENWEB_NINJA_API_KEY, "Accept": "application/json" },
        });
      } catch {
        return json({ error: "trustpilot_unreachable" }, 502);
      }
      const raw = await upstream.text();
      if (!upstream.ok) {
        return json({
          error: "trustpilot_upstream_error",
          upstream_status: upstream.status,
          message: raw.slice(0, 300),
        }, upstream.status === 429 ? 429 : 502);
      }
      let payload;
      try { payload = JSON.parse(raw); }
      catch { return json({ error: "trustpilot_invalid_response" }, 502); }
      const result = endpoint === "company-details"
        ? payload?.data?.company
        : payload?.data;
      if (!result) return json({ error: "trustpilot_company_not_found" }, 404);
      if (endpoint === "company-details") {
        const returnedDomain = String(result.domain || "").toLowerCase().replace(/^www\\./, "");
        if (returnedDomain !== domain) return json({ error: "trustpilot_domain_mismatch" }, 409);
      } else {
        const returnedDomain = String(payload?.data?.reviews?.[0]?.company_domain || "").toLowerCase().replace(/^www\\./, "");
        if (returnedDomain && returnedDomain !== domain) return json({ error: "trustpilot_domain_mismatch" }, 409);
      }
      const response = json(endpoint === "company-details"
        ? { company: result }
        : { reviews: result.reviews || [], total_reviews: result.total_reviews || 0,
            rating_distribution: result.rating_distribution || {}, review_language_distribution: result.review_language_distribution || {} });
      const ttl = endpoint === "company-details" ? 86400 : 21600;
      const cacheResponse = new Response(response.clone().body, {
        status: 200,
        headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": `public, max-age=${ttl}` },
      });
      ctx.waitUntil(cache.put(cacheKey, cacheResponse));
      const headers = new Headers(response.headers);
      headers.set("X-Trustpilot-Cache", "MISS");
      return new Response(response.body, { status: 200, headers });
    }

    if (!env.OVERPASS_API_KEY) return json({ error: "server_not_configured" }, 503);

    const box = input?.bbox;
    const category = input?.category;
    if (!Array.isArray(box) || box.length !== 4 ||
        !box.every((n) => typeof n === "number" && Number.isFinite(n))) {
      return json({ error: "invalid_bbox" }, 400);
    }
    const [south, west, north, east] = box;
    if (south < -90 || north > 90 || west < -180 || east > 180 ||
        south >= north || west >= east ||
        north - south > MAX_SPAN_DEGREES || east - west > MAX_SPAN_DEGREES) {
      return json({ error: "bbox_out_of_range", message: "Zoom in to a smaller map area." }, 400);
    }
    if (!ALLOWED_CATEGORIES.has(category)) return json({ error: "invalid_category" }, 400);

    const cacheKey = new Request(
      `https://tourist-explorer-cache.invalid/v2/${box.map((n) => n.toFixed(4)).join(",")}/${encodeURIComponent(category)}`
    );
    const cache = caches.default;
    const cached = await cache.match(cacheKey);
    if (cached) {
      const headers = new Headers(cached.headers);
      headers.set("X-Tourist-Cache", "HIT");
      return new Response(cached.body, { status: cached.status, headers });
    }

    const upstreamUrl = `https://api.overpass.ch/v1/${env.OVERPASS_API_KEY}/interpreter`;
    let upstream;
    try {
      upstream = await fetch(upstreamUrl, {
        method: "POST",
        headers: {
          "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
          "Accept": "application/json",
          "User-Agent": "CameraTranslator-TouristExplorer/1.4",
        },
        body: new URLSearchParams({ data: queryFor(box, category) }),
      });
    } catch {
      return json({ error: "upstream_unreachable", message: "Place data service could not be reached." }, 502);
    }

    const raw = await upstream.text();
    if (!upstream.ok) {
      let detail = raw.slice(0, 500);
      try {
        const parsed = JSON.parse(raw);
        detail = parsed.message || parsed.error || detail;
      } catch {}
      return json({
        error: "upstream_error",
        upstream_status: upstream.status,
        message: detail,
        retry_after: upstream.headers.get("Retry-After"),
      }, upstream.status === 429 || upstream.status === 503 ? 503 : 502);
    }

    let payload;
    try { payload = JSON.parse(raw); }
    catch { return json({ error: "invalid_upstream_response", message: "Place provider returned non-JSON data." }, 502); }
    if (payload.remark) {
      return json({ error: "overpass_query_error", message: String(payload.remark).slice(0, 500) }, 502);
    }
    if (!Array.isArray(payload.elements)) {
      return json({ error: "invalid_upstream_response" }, 502);
    }

    const response = json({ elements: payload.elements });
    const cacheResponse = new Response(response.clone().body, {
      status: 200,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "Cache-Control": `public, max-age=${CACHE_TTL_SECONDS}`,
      },
    });
    ctx.waitUntil(cache.put(cacheKey, cacheResponse));
    const headers = new Headers(response.headers);
    headers.set("X-Tourist-Cache", "MISS");
    return new Response(response.body, { status: 200, headers });
  },
};
