import math
from port import *
from ident_port import *
OBS = (52.98, 21.30)       # okolice Narwi (płaski teren)
f0 = ObserverFrame(OBS[0], OBS[1], 0)
pl = lambda az, d: f0.destination(az, d)
def elev(lat, lon):        # łagodnie pofalowana równina ~100-115 m + dolina rzeki
    return 108 + 4*math.sin(lat*400) + 3*math.cos(lon*300) - 8*math.exp(-((lon-21.33)*70)**2)
def S(name, az, d, h, hw, prior, est, kind=None):
    la, lo = pl(az, d); return dict(name=name, lat=la, lon=lo, h=h, hw=hw, prior=prior, est=est, kind=kind)
structs = [
    S("Kościół (Szelków)", 45.0, 3400, 35, 12, 1.0, True),
    S("Wieża ciśnień (Szelków)", 46.6, 3700, 30, 6, 1.0, True),
    S("Wieża widokowa", 45.4, 7200, 25, 4, 1.0, True),
    S("Turbina wiatrowa", 44.2, 9000, 150, 60, 0.8, False, "TURBINE"),
    S("Dzwonnica (Sypniewo)", 45.75, 11000, 25, 4, 0.9, True),
    S("Kaplica za kościołem", 45.1, 8000, 12, 4, 0.35, True),
]
b1 = pl(60.0, 5000); b2 = pl(63.0, 5050)
structs.append(dict(name="Most na rzece Narew", kind='BRIDGE', lat=(b1[0]+b2[0])/2, lon=(b1[1]+b2[1])/2, lat1=b1[0], lon1=b1[1], lat2=b2[0], lon2=b2[1], h=6, hw=130, prior=0.8, est=True))
places = []
for n, az, d, r in [("Szelków", 45.5, 3600, 3), ("Orłowo", 44.5, 6300, 3), ("Sypniewo", 45.7, 11200, 3), ("Młynarze", 46.0, 15200, 3), ("Różan", 61.0, 6000, 4), ("Gościejewo", 120, 4000, 3)]:
    la, lo = pl(az, d); places.append(dict(name=n, lat=la, lon=lo, rank=r))

fr = ObserverFrame(OBS[0], OBS[1], elev(*OBS) + 1.6)
ts = TerrainScene(fr, elev, 40000)
SO = apply_occlusion([o for o in (observe_structure(ts, s, 30000) for s in structs) if o])
PO = [o for o in (observe_place(ts, p, 40000) for p in places) if o]
print("Obiekty w scenie:")
for o in SO: print(f"  {o['s']['name']:24s} az {o['az']:6.2f}±{o['azh']:.2f}° el {o['elBase']:+.3f}..{o['elTop']:+.3f}° odl {o['d']/1000:5.2f} km {o['vis']} {('zasłania: ' + o['occluder']) if 'occluder' in o else ''}")
def aim(o, frac=0.8): return o['az'], o['elVisLow'] + frac*(o['elTop']-o['elVisLow'])
byname = {o['s']['name']: o for o in SO}
tests = [
  ("celownik na kościół, po kalibracji", *aim(byname["Kościół (Szelków)"]), 0.3, 0.3, "Kościół (Szelków)"),
  ("celownik na wieżę ciśnień",           *aim(byname["Wieża ciśnień (Szelków)"]), 0.3, 0.3, "Wieża ciśnień (Szelków)"),
  ("celownik na turbinę",                 *aim(byname["Turbina wiatrowa"], 0.6), 0.3, 0.3, "Turbina wiatrowa"),
  ("celownik na środek mostu",            byname["Most na rzece Narew"]['az'], byname["Most na rzece Narew"]['elTop'] - 0.01, 0.3, 0.3, "Most na rzece Narew"),
  ("celownik na dzwonnicę 11 km",         *aim(byname["Dzwonnica (Sypniewo)"]), 0.3, 0.3, "Dzwonnica (Sypniewo)"),
  ("pusty horyzont az 50°",               50.0, byname["Kościół (Szelków)"]['elVisLow'] - 0.02, 0.3, 0.3, None),
  ("kościół BEZ kalibracji (σ 4°)",       *aim(byname["Kościół (Szelków)"]), 4.0, 1.0, None),
]
for name, az, el, sa, se, expect in tests:
    r = identify(ts, az, el, SO, PO, sa, se, 5, 0.1, 30000)
    top = ", ".join(f"{n} {p*100:.0f}%" for n, p, _ in r['cands'][:3])
    est = f"{r['est'][0]} {r['est'][1]/1000:.2f} km" if r['est'] else "brak"
    cor = " · ".join(f"{'*' if lk else ''}{n} {a/1000:.1f}" for n, a, lk in r['corridor'])
    print(f"\n== {name}\n   kandydaci: {top or '-'}\n   wynik: {r['best'][0] if r['best'] else 'NIEPEWNE'} | współrzędne: {est}\n   kierunek: {cor}")
    if expect: assert r['best'] and r['best'][0] == expect, name
assert byname["Kaplica za kościołem"]['vis'] == 'HIDDEN'
print("\nOK")
