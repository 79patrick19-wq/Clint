"""Rassemble les titres des flux RSS publics des médias dans infos.json : titre, court extrait, source, heure et lien."""
import concurrent.futures as cf, datetime as dt, email.utils, html, json, re, sys, urllib.request
import xml.etree.ElementTree as ET

FLUX = {
    "une": {"franceinfo": "https://www.francetvinfo.fr/titres.rss", "Le Monde": "https://www.lemonde.fr/rss/une.xml", "France 24": "https://www.france24.com/fr/rss", "Le Figaro": "https://www.lefigaro.fr/rss/figaro_actualites.xml", "Libération": "https://www.liberation.fr/arc/outboundfeeds/rss-all/?outputType=xml"},
    "politique": {"franceinfo": "https://www.francetvinfo.fr/politique.rss", "Le Monde": "https://www.lemonde.fr/politique/rss_full.xml", "Le Figaro": "https://www.lefigaro.fr/rss/figaro_politique.xml", "Libération": "https://www.liberation.fr/arc/outboundfeeds/rss/category/politique/?outputType=xml", "BFMTV": "https://www.bfmtv.com/rss/politique/", "Europe 1": "https://www.europe1.fr/rss/politique.xml", "Le Point": "https://www.lepoint.fr/politique/rss.xml", "Valeurs actuelles": "https://www.valeursactuelles.com/politique/feed", "L'Humanité": "https://www.humanite.fr/sections/politique/feed", "L'Opinion": "https://feeds.feedburner.com/lopinion-politique"},
    "tech": {"Numerama": "https://www.numerama.com/feed/", "Next": "https://next.ink/feed/", "Frandroid": "https://www.frandroid.com/feed", "Le Monde": "https://www.lemonde.fr/pixels/rss_full.xml", "01net": "https://www.01net.com/feed/", "Clubic": "https://www.clubic.com/feed/news.rss"},
    "monde": {"franceinfo": "https://www.francetvinfo.fr/monde.rss", "Le Monde": "https://www.lemonde.fr/international/rss_full.xml", "RFI": "https://www.rfi.fr/fr/rss", "Courrier international": "https://www.courrierinternational.com/feed/all/rss.xml"},
    "economie": {"franceinfo": "https://www.francetvinfo.fr/economie.rss", "Le Monde": "https://www.lemonde.fr/economie/rss_full.xml", "Le Figaro": "https://www.lefigaro.fr/rss/figaro_economie.xml", "BFM Business": "https://www.bfmtv.com/rss/economie/"},
    "sport": {"franceinfo": "https://www.francetvinfo.fr/sports.rss", "Le Monde": "https://www.lemonde.fr/sport/rss_full.xml", "RMC Sport": "https://rmcsport.bfmtv.com/rss/fil-sport/"},
    "science": {"franceinfo": "https://www.francetvinfo.fr/sciences.rss", "Le Monde": "https://www.lemonde.fr/sciences/rss_full.xml", "Futura": "https://www.futura-sciences.com/rss/actualites.xml"},
    "nord": {"France 3 Hauts-de-France": "https://france3-regions.franceinfo.fr/hauts-de-france/rss", "Actu Nord": "https://actu.fr/hauts-de-france/rss.xml", "ici Nord": "https://www.francebleu.fr/rss/nord/rubrique/infos.xml"},
}
NOW = dt.datetime.now(dt.timezone.utc)


def propre(t, n):
    t = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", html.unescape(t or ""))).strip()
    return t if len(t) <= n else t[:n].rsplit(" ", 1)[0] + "…"


def date(t):
    for f in (email.utils.parsedate_to_datetime, lambda x: dt.datetime.fromisoformat(x.replace("Z", "+00:00"))):
        try:
            d = f(t.strip())
            return d if d.tzinfo else d.replace(tzinfo=dt.timezone.utc)
        except (ValueError, TypeError, AttributeError):
            pass


def lire(job):
    theme, source, url = job
    try:
        q = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (compatible; revue-de-presse-personnelle)"})
        with urllib.request.urlopen(q, timeout=20) as r:
            raw = r.read(4_000_000)
        if b"<!ENTITY" in raw:
            raise ValueError("entités refusées")
        out = []
        for i in ET.fromstring(raw.strip()).iter():
            if i.tag.split("}")[-1] not in ("item", "entry"):
                continue
            v = {}
            for c in i:
                k = c.tag.split("}")[-1]
                v.setdefault(k, (c.text or "").strip() or c.get("href", ""))
            d, lien, titre = date(v.get("pubDate") or v.get("published") or v.get("updated") or v.get("date")), v.get("link", ""), propre(v.get("title"), 180)
            if titre and d and lien.startswith("https://") and dt.timedelta(minutes=-90) < NOW - d < dt.timedelta(hours=72):
                out.append({"titre": titre, "extrait": propre(v.get("description") or v.get("summary"), 220), "source": source, "date": d.astimezone(dt.timezone.utc).strftime("%Y-%m-%dT%H:%MZ"), "lien": lien})
        out.sort(key=lambda x: x["date"], reverse=True)
        print(f"{'OK ' if out else 'VIDE'} {theme:10} {source:26} {len(out)}")
        return theme, out[:8]
    except Exception as e:
        print(f"KO  {theme:10} {source:26} {type(e).__name__} {str(e)[:90]}")
        return theme, []


jobs = [(t, s, u) for t, f in FLUX.items() for s, u in f.items()]
res = {t: [] for t in FLUX}
with cf.ThreadPoolExecutor(8) as ex:
    for theme, items in ex.map(lire, jobs):
        res[theme] += items
for t, l in res.items():
    vu, garde = set(), []
    for x in sorted(l, key=lambda x: x["date"], reverse=True):
        k = re.sub(r"\W", "", x["titre"].lower())[:60]
        if k not in vu:
            vu.add(k)
            garde.append(x)
    # Six titres au plus par média, pour qu'un gros flux n'écrase pas les autres.
    rang = {}
    for x in garde:
        rang[x["source"]] = x["n"] = rang.get(x["source"], 0) + 1
    res[t] = [{k: v for k, v in x.items() if k != "n"} for x in garde if x["n"] <= 6][:40]
print({t: len(l) for t, l in res.items()})
if sum(map(len, res.values())) < 20:
    sys.exit("Trop peu de titres : on garde la version précédente.")
json.dump({"maj": NOW.strftime("%Y-%m-%dT%H:%MZ"), "themes": res}, open(sys.argv[1], "w"), ensure_ascii=False, indent=0)
