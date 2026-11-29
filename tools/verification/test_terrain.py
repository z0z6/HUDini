import math, time
import numpy as np
from port import *

OBS = (49.50, 20.00)
f0 = ObserverFrame(OBS[0], OBS[1], 0)
def place(az, d):
    return f0.destination(az, d)
# góry syntetyczne: (lat, lon, wysokość, sigma[m])
MA = place(90.0, 20000) + (1500.0, 1500.0)
MB = place(90.4, 50000) + (2400.0, 2500.0)   # za A, wyższa – czy wystaje?
MC = place(91.5, 45000) + (1300.0, 2000.0)   # za A i niższa – powinna być zasłonięta
MD = place(200.0, 30000) + (1200.0, 2500.0)  # samotna – widoczna
MOUNTS = [MA, MB, MC, MD]
f_flat = ObserverFrame(OBS[0], OBS[1], 0)
def elev(lat, lon):
    h = 200.0
    for (la, lo, H, s) in MOUNTS:
        d, _ = f_flat.inverse(la, lo) if False else (0, 0)
        # odległość w metrach (lokalnie płasko – wystarczy do kształtu góry)
        dy = (lat - la) * 111320; dx = (lon - lo) * 111320 * math.cos(la * DEG)
        h += (H - 200) * math.exp(-(dx*dx + dy*dy) / (2 * s * s)) if H > 200 else 0
    return h

hobs = elev(*OBS) + 1.6
for k in (0.0, 0.13):
    fr = ObserverFrame(OBS[0], OBS[1], hobs, k)
    ts = TerrainScene(fr, elev, 80000)
    print(f"== k={k}: próbek na promień: {len(ts.dist)}")
    # --- niezależny test widoczności: prosta w ECEF (tylko k=0) ---
    for name, (la, lo, H, s) in zip("ABCD", MOUNTS):
        ob = ts.observe_peak(la, lo, elev(la, lo))
        if k == 0.0:
            P0 = to_ecef(OBS[0], OBS[1], hobs); P1 = to_ecef(la, lo, elev(la, lo))
            # najwyższy "prześwit" terenu ponad linią wzroku (poza otoczeniem szczytu)
            worst = -1e9
            for t in np.linspace(0.002, 1 - max(80, ob['dist']*0.015)/ob['dist'], 3000):
                X = P0 + (P1 - P0) * t
                lat, lon = ecef_to_latlon(*X)
                # wysokość punktu linii nad elipsoidą
                n = A / math.sqrt(1 - E2 * math.sin(lat*DEG)**2)
                hline = math.hypot(X[0], X[1]) / math.cos(lat*DEG) - n
                worst = max(worst, elev(lat, lon) - hline)
            indep = "WIDOCZNY" if worst <= 0 else f"ZASŁONIĘTY (teren {worst:.0f} m nad linią)"
        else:
            indep = "-"
        print(f"  góra {name}: az {ob['az']:.2f}° el {ob['el']:+.3f}° odl {ob['dist']/1000:.1f} km margines {ob['margin']:+.3f}° -> {ob['vis']:8s} | niezależnie: {indep}")
        if k == 0.0:
            assert (ob['vis'] != 'HIDDEN') == (worst <= 5), name

    # --- dalmierz: promień nieco poniżej szczytu A trafia w zbocze A ---
    oa = ts.observe_peak(MA[0], MA[1], elev(MA[0], MA[1]))
    for del_el in (-0.3, -1.0, -3.0):
        hit = ts.raycast(oa['az'], oa['el'] + del_el)
        hh = elev(hit['lat'], hit['lon'])
        el_back = fr.app_el(fr.inverse(hit['lat'], hit['lon'])[0], hh)
        print(f"  LRF el={oa['el']+del_el:+.2f}°: {hit['dist']/1000:.3f} km, h={hit['h']:.1f} m (DEM {hh:.1f}), kąt zwrotny {el_back:+.4f}°")
        assert abs(el_back - (oa['el'] + del_el)) < 0.01 and abs(hit['h'] - hh) < 0.5
    sky = ts.raycast(oa['az'], oa['el'] + 2.0)
    print(f"  LRF nad szczytem: {'NIEBO' if sky is None else sky}")

    t = time.time(); sk = ts.skyline(2.0); dt = time.time() - t
    print(f"  skyline az 90: {sk.angle_at(90.0):+.3f}° (szczyt A {oa['el']:+.3f}°), czas Python 180 promieni: {dt:.1f}s")
print("OK")
