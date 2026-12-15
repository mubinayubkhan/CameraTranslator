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
    if (!env.OVERPASS_API_KEY) return json({ error: "server_not_configured" }, 503);

    let input;
    try { input = await request.json(); }
    catch { return json({ error: "invalid_json" }, 400); }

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
