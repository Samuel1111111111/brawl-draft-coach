"""
Genera data/meta.json para la app.

- Sin clave: copia data/base.json (clases, rangos, tags y tiers puestos a mano).
- Con BS_API_KEY (API oficial de Brawl Stars a través del proxy de RoyaleAPI):
    * nombres oficiales de todos los brawlers por su ID
    * mapas de la rotación actual
    * estadísticas REALES de competitivo: partidas recientes de los mejores jugadores,
      % de victorias por mapa / modo / brawler y enfrentamientos brawler contra brawler.
"""
import json, os, sys, time, datetime, urllib.request, urllib.parse
from collections import defaultdict

KEY = os.environ.get("BS_API_KEY", "").strip()
API = "https://bsproxy.royaleapi.dev/v1"
MODES = {"gemGrab": "gem", "brawlBall": "ball", "heist": "heist", "bounty": "bounty",
         "hotZone": "zone", "knockout": "ko"}
RANKED = {"soloRanked", "teamRanked"}

base = json.load(open("data/base.json"))
brawlers = {b["id"]: dict(b) for b in base["brawlers"]}
maps = list(base["maps"])
stats = None


def get(path):
    req = urllib.request.Request(API + path, headers={"Authorization": "Bearer " + KEY, "Accept": "application/json"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=20) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 429:
                time.sleep(2 + attempt * 3); continue
            if e.code == 404:
                return None
            body = e.read().decode("utf-8", "replace")[:300]
            print(f"ERROR {e.code} en {path}: {body}")
            if path == "/brawlers":
                sys.exit(1)
            return None
        except Exception:
            time.sleep(1)
    return None


def pretty(name):
    special = {"8-BIT": "8-Bit", "MR. P": "Mr. P", "R-T": "R-T", "EL PRIMO": "El Primo",
               "LARRY & LAWRIE": "Larry & Lawrie", "JAE-YONG": "Jae-Yong"}
    return special.get(name, name.title())


if KEY:
    items = get("/brawlers")["items"]
    for it in items:
        b = brawlers.setdefault(it["id"], {"id": it["id"], "cls": "D", "r": 2, "tier": "C", "tags": [], "pending": True})
        b["name"] = pretty(it["name"])
    official = {it["id"] for it in items}
    for bid in [b for b in brawlers if b not in official]:
        del brawlers[bid]
    print(len(items), "brawlers oficiales")

    try:
        map_ids = json.load(open("data/map_ids.json"))
    except Exception:
        map_ids = {}
    rotation = []
    for ev in get("/events/rotation") or []:
        e = ev.get("event", {})
        if e.get("map") and e.get("id"): map_ids[e["map"]] = e["id"]
        if e.get("map"): rotation.append({"map": e["map"], "mode": MODES.get(e.get("mode"), e.get("mode"))})

    tags = []
    for path in ["/rankings/global/players?limit=200"] + [f"/rankings/{c}/players?limit=100" for c in
                 ("ES", "MX", "US", "BR", "FR", "DE", "IT", "AR", "CO", "KR", "JP", "TR", "RU", "PL", "GB")]:
        r = get(path)
        for p in (r or {}).get("items", []):
            if p["tag"] not in tags: tags.append(p["tag"])
    print(len(tags), "jugadores")

    HIST = "data/history.json"
    try:
        history = json.load(open(HIST))
    except Exception:
        history = {}
    cutoff = (datetime.datetime.utcnow() - datetime.timedelta(days=14)).strftime("%Y%m%d")
    history = {k: v for k, v in history.items() if k[:8] >= cutoff}
    seen = set()
    per_map = defaultdict(lambda: defaultdict(lambda: [0, 0]))
    per_mode = defaultdict(lambda: defaultdict(lambda: [0, 0]))
    overall = defaultdict(lambda: [0, 0])
    pairs = defaultdict(lambda: [0, 0])
    map_mode = {}
    for i, tag in enumerate(tags):
        log = get("/players/" + urllib.parse.quote(tag) + "/battlelog")
        for it in (log or {}).get("items", []):
            b = it.get("battle", {})
            if b.get("type") not in RANKED: continue
            teams = b.get("teams")
            if not teams or len(teams) != 2 or b.get("result") not in ("victory", "defeat"): continue
            key = it.get("battleTime", "") + "|" + "|".join(sorted(p["tag"] for t in teams for p in t))
            if key in seen: continue
            seen.add(key)
            mine = 0 if any(p["tag"] == tag for p in teams[0]) else 1
            winner = mine if b["result"] == "victory" else 1 - mine
            ev = it.get("event") or {}
            mp = ev.get("map") or "?"
            if ev.get("id") and mp != "?": map_ids[mp] = ev["id"]
            mode = MODES.get(b.get("mode"))
            history[key] = [mp, mode, [[p["brawler"]["id"] for p in t] for t in teams], winner]
        if i % 50 == 0: print(i, "jugadores leídos,", len(seen), "partidas nuevas")
        time.sleep(0.05)

    json.dump(history, open(HIST, "w"), separators=(",", ":"))
    json.dump(map_ids, open("data/map_ids.json", "w"), ensure_ascii=False, indent=0)
    for mp, mode, teams, winner in history.values():
        if mode: map_mode[mp] = mode
        if True:
            for ti, t in enumerate(teams):
                won = 1 if ti == winner else 0
                for bid in t:
                    for d in (per_map[mp][bid], per_mode[mode][bid], overall[bid]):
                        d[0] += 1; d[1] += won
                    for q in teams[1 - ti]:
                        pr = pairs[f'{bid}:{q}']
                        pr[0] += 1; pr[1] += won

    n = len(history)
    print(n, "partidas de competitivo")
    if n >= 200:
        # Tiers: sobre todo lo que más eligen los mejores jugadores (pick rate) y, en menor medida,
        # el % de victorias con un ajuste fuerte hacia el 50 % cuando hay pocas partidas.
        import statistics as stt
        pick = {bid: g / n for bid, (g, w) in overall.items()}
        wr = {bid: (w + 25) / (g + 50) for bid, (g, w) in overall.items()}
        def z(d):
            vals = list(d.values()); mu = stt.mean(vals); sd = stt.pstdev(vals) or 1
            return {k: (v - mu) / sd for k, v in d.items()}
        zp, zw = z(pick), z(wr)
        score = {bid: 0.65 * zp[bid] + 0.35 * zw[bid] for bid in overall}
        ranked_ids = sorted(score, key=lambda x: -score[x])
        for k, bid in enumerate(ranked_ids):
            q = k / max(1, len(ranked_ids) - 1)
            if bid in brawlers:
                brawlers[bid]["tier"] = "S" if q < 0.08 else "A" if q < 0.25 else "B" if q < 0.55 else "C" if q < 0.85 else "D"
        print("Tier S:", [brawlers[b]["name"] for b in ranked_ids[:9] if b in brawlers])
        stats = {
            "battles": n,
            "maps": {mp: {"mode": map_mode.get(mp), "b": {str(k): v for k, v in d.items()}} for mp, d in per_map.items()},
            "modes": {md: {str(k): v for k, v in d.items()} for md, d in per_mode.items() if md},
            "pairs": {k: v for k, v in pairs.items() if v[0] >= 8},
        }

if stats:
    known = {m["en"] for m in maps}
    for mp, d in stats["maps"].items():
        if mp != "?" and d.get("mode") and mp not in known:
            maps.append({"mode": d["mode"], "name": mp, "en": mp, "open": 1, "bush": 1})
            known.add(mp)
    for m in maps:
        if m["en"] in map_ids: m["id"] = map_ids[m["en"]]
        if m["en"] in stats["maps"]:
            m["games"] = sum(v[0] for v in stats["maps"][m["en"]]["b"].values()) // 6
    stats["rotation"] = rotation

out = {
    "version": datetime.date.today().isoformat() + (" (datos reales)" if stats else ""),
    "brawlers": sorted(brawlers.values(), key=lambda b: b["id"]),
    "maps": maps,
}
if stats: out["stats"] = stats
os.makedirs("data", exist_ok=True)
json.dump(out, open("data/meta.json", "w"), ensure_ascii=False, separators=(",", ":"))
print("meta.json:", len(out["brawlers"]), "brawlers,", len(maps), "mapas,", "con estadísticas" if stats else "sin estadísticas")
