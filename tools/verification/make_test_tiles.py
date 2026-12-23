"""Sztuczny świat -> kafle MVT (schemat OpenMapTiles) kodowane biblioteką mapbox-vector-tile.
Uruchom: python3 make_test_tiles.py ../../app/src/test/resources/tiles"""
import math, os, sys, gzip
import mapbox_vector_tile, mercantile
from shapely.geometry import Polygon, LineString, Point, box
from shapely.affinity import scale

LAT0, LON0 = 49.60, 19.50
KX = 111320 * math.cos(math.radians(LAT0))
def ll(e, n): return LON0 + e / KX, LAT0 + n / 111320
def poly(pts): return Polygon([ll(*p) for p in pts])
def rect(e0, n0, e1, n1): return poly([(e0, n0), (e1, n0), (e1, n1), (e0, n1)])
def ell(e, n, a, b): return poly([(e + a * math.cos(t / 32 * math.pi), n + b * math.sin(t / 32 * math.pi)) for t in range(64)])
def line(*p): return LineString([ll(*q) for q in p])
def pt(e, n): return Point(*ll(e, n))

W = []  # (warstwa, geometria, tagi, minzoom)
def add(layer, g, minz=0, **t): W.append((layer, g, t, minz))

add("landcover", rect(-9000, -9000, 9000, 12000), **{"class": "farmland", "subclass": "farmland"})
# las z polaną (dziura w wielokącie)
forest = rect(-4000, 2000, -2200, 6000).difference(rect(-3200, 3800, -2800, 4200))
add("landcover", forest, **{"class": "wood", "subclass": "wood"})
add("landuse", rect(-1800, 2500, -600, 3500), **{"class": "residential"})
add("landuse", rect(-600, 7600, 400, 8200), **{"class": "residential"})
add("landuse", rect(-460, 2260, -340, 2340), **{"class": "cemetery"})
add("landuse", rect(3350, 4850, 3650, 5150), **{"class": "quarry"})
add("water", ell(1500, 3500, 600, 300), **{"class": "lake"})
add("water_name", pt(1500, 3500), **{"class": "lake", "name": "Jezioro Testowe"})
add("waterway", line((-8000, 4500), (0, 4600), (8000, 4400)), **{"class": "river", "name": "Rzeka Duża"})
add("transportation", line((300, -8000), (300, 11000)), **{"class": "primary"})
add("transportation_name", line((300, -8000), (300, 11000)), **{"class": "primary", "ref": "52"})
add("transportation", line((-1800, 3000), (-600, 3000)), minz=13, **{"class": "minor"})
add("transportation_name", line((-1800, 3000), (-600, 3000)), minz=13, **{"class": "minor", "name": "Leśna"})
add("park", rect(-4500, 1500, -2000, 6500), **{"class": "protected_area", "name": "Park Krajobrazowy Próbny"})
k = 0
for i in range(14):
    for j in range(10):
        e, n = -1760 + i * 82, 2540 + j * 96
        if abs(n - 3000) < 25 or (abs(e + 1200) < 60 and abs(n - 2900) < 70): continue
        k += 1
        add("building", rect(e, n, e + 12, n + 12), minz=13, render_height=6 + k % 4)
        add("housenumber", pt(e + 6, n + 6), minz=14, housenumber=str(k))
add("building", rect(-1212, 2882, -1188, 2918), minz=13, render_height=18)
add("poi", pt(-1200, 2900), minz=14, **{"class": "place_of_worship", "subclass": "place_of_worship", "name": "Kościół św. Jana"})
add("building", rect(-900, 3260, -840, 3290), minz=13, render_height=11)
add("poi", pt(-870, 3275), minz=14, **{"class": "school", "subclass": "school", "name": "Szkoła Podstawowa nr 1"})
add("poi", pt(-400, 2300), minz=14, **{"class": "cemetery", "subclass": "cemetery", "name": "Cmentarz parafialny"})
add("poi", pt(-1000, 2700), minz=14, **{"class": "bus", "subclass": "bus_stop", "name": "Dolna Centrum"})
add("building", rect(2790, 2590, 2810, 2605), minz=13, render_height=8)
add("building", rect(990, 6190, 1030, 6215), minz=13, render_height=12)
add("poi", pt(1010, 6200), minz=14, **{"class": "lodging", "subclass": "alpine_hut", "name": "Schronisko Próbne"})
add("place", pt(-1200, 3000), **{"class": "village", "name": "Dolna", "rank": 11})
add("place", pt(-100, 7900), **{"class": "village", "name": "Górna", "rank": 11})
add("mountain_peak", pt(-2500, 8800), **{"class": "saddle", "name": "Przełęcz Próbna", "ele": 1100})

def tile(z, x, y):
    b = mercantile.bounds(x, y, z)
    m = 0.02 * (b.east - b.west)
    clip = box(b.west - m, b.south - m, b.east + m, b.north + m)
    n = 2 ** z
    def tr(X, Y, Z=None):
        px = ((X + 180) / 360 * n - x) * 4096
        s = math.radians(Y)
        py = ((1 - math.asinh(math.tan(s)) / math.pi) / 2 * n - y) * 4096
        return px, py
    layers = {}
    from shapely.ops import transform
    for layer, g, tags, mz in W:
        if z < mz: continue
        c = g.intersection(clip)
        if c.is_empty: continue
        layers.setdefault(layer, []).append({"geometry": transform(lambda X, Y: tr(X, Y), c), "properties": tags})
    # y rośnie w dół już po naszym przekształceniu
    return mapbox_vector_tile.encode([{"name": k, "features": v} for k, v in layers.items()],
                                     default_options={"y_coord_down": True, "extents": 4096})

out = sys.argv[1]; os.makedirs(out, exist_ok=True)
w, s = ll(-4600, -900); e, nn = ll(4600, 9600)
total = 0
for z in (12, 14):
    for t in mercantile.tiles(w, s, e, nn, z):
        d = tile(z, t.x, t.y)
        # mtime=0: powtarzalny wynik
        p = gzip.compress(d, mtime=0)
        total += len(p)
        open(f"{out}/{z}_{t.x}_{t.y}.pbf.gz", "wb").write(p)
print(len(os.listdir(out)), "kafli,", total, "B")
