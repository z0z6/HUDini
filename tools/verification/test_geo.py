import math, random
import numpy as np
from pyproj import Geod, Transformer
import mgrs as mgrslib, mercantile
from port import *

geod = Geod(ellps="WGS84")
ecef = Transformer.from_crs("EPSG:4979", "EPSG:4978", always_xy=True)

def enu(lat0, lon0, h0, lat, lon, h):
    x0,y0,z0 = ecef.transform(lon0, lat0, h0); x,y,z = ecef.transform(lon, lat, h)
    d = np.array([x-x0,y-y0,z-z0]); p, l = lat0*DEG, lon0*DEG
    E = np.array([-math.sin(l), math.cos(l), 0]); N = np.array([-math.sin(p)*math.cos(l), -math.sin(p)*math.sin(l), math.cos(p)]); U = np.array([math.cos(p)*math.cos(l), math.cos(p)*math.sin(l), math.sin(p)])
    return d.dot(E), d.dot(N), d.dot(U)

random.seed(1)
print("== 1. Azymut i odległość vs elipsoida (pyproj Geod), 5-150 km")
worst_az = worst_d = worst_el = worst_enu_az = 0
for _ in range(300):
    lat0 = random.uniform(-60, 70); lon0 = random.uniform(-170, 170)
    az0 = random.uniform(0, 360); d0 = random.uniform(5e3, 150e3)
    lon2, lat2, _ = geod.fwd(lon0, lat0, az0, d0)
    f = ObserverFrame(lat0, lon0, 1000.0)
    d, az = f.inverse(lat2, lon2)
    worst_az = max(worst_az, abs(angle_diff(az, az0))); worst_d = max(worst_d, abs(d-d0)/d0)
    h2 = random.uniform(0, 4000)
    e,n,u = enu(lat0, lon0, 1000.0, lat2, lon2, h2)
    el_exact = math.atan2(u, math.hypot(e,n))*RAD + 0.13*(d0/gaussian_radius(lat0))/2*RAD
    worst_el = max(worst_el, abs(f.app_el(d, h2) - el_exact))
    worst_enu_az = max(worst_enu_az, abs(angle_diff(az, math.atan2(e,n)*RAD)))
print(f"  maks. błąd azymutu vs geodezyjna: {worst_az:.4f}°")
print(f"  maks. błąd azymutu vs kierunek ENU: {worst_enu_az:.4f}°")
print(f"  maks. błąd względny odległości:   {worst_d*100:.3f} %")
print(f"  maks. błąd elewacji vs ECEF/ENU:  {worst_el:.5f}°")
assert worst_az < 0.05 and worst_el < 0.005 and worst_d < 0.005

print("== 2. destination() ↔ inverse() spójność")
f = ObserverFrame(49.2320, 19.9818, 1987)
mx=0
for az in range(0,360,7):
    for d in (100, 5000, 60000, 150000):
        la, lo = f.destination(az, d); dd, aa = f.inverse(la, lo)
        mx = max(mx, abs(dd-d), abs(angle_diff(aa,az))*d*DEG)
print(f"  maks. rozbieżność: {mx*1000:.1f} mm"); assert mx < 0.5

print("== 3. MGRS vs biblioteka mgrs (1000 losowych punktów + strefy specjalne)")
m = mgrslib.MGRS(); bad = 0
pts = [(random.uniform(-79.9, 83.9), random.uniform(-179.9, 179.9)) for _ in range(1000)]
pts += [(60.0, 5.5), (59.9, 10.7), (78.2, 15.6), (74.0, 25.0), (52.2297, 21.0122), (49.1795, 20.0881), (-33.86, 151.21)]
for lat, lon in pts:
    ours = mgrs_format(lat, lon).replace(" ", "")
    ref = m.toMGRS(lat, lon, MGRSPrecision=5)
    if isinstance(ref, bytes): ref = ref.decode()
    if ours != ref:
        # dopuszczalna różnica 1 m z zaokrąglenia
        if ours[:5] != ref[:5] or abs(int(ours[5:10]) - int(ref[5:10])) > 1 or abs(int(ours[10:]) - int(ref[10:])) > 1:
            bad += 1; print("  RÓŻNICA", lat, lon, ours, ref)
print(f"  niezgodności: {bad}/{len(pts)}  (np. Rysy: {mgrs_format(49.1795, 20.0881)})"); assert bad == 0

print("== 4. Kafle Web Mercator vs mercantile")
bad = 0
for _ in range(500):
    lat = random.uniform(-80, 80); lon = random.uniform(-179, 179); z = random.choice([10, 12])
    world = 256 * (1 << z)
    tx = int(math.floor(lon_to_px(lon, world)/256)); ty = int(math.floor(lat_to_px(lat, world)/256))
    t = mercantile.tile(lon, lat, z)
    if (tx, ty) != (t.x, t.y): bad += 1
print(f"  niezgodności: {bad}/500"); assert bad == 0
x0,y0,x1,y1 = tile_range(49.23, 19.98, 60000*1.1, 10); x2,y2,x3,y3 = tile_range(49.23, 19.98, 12000*1.15, 12)
print(f"  kafle Tatry 60 km z10: {(x1-x0+1)*(y1-y0+1)}, 12 km z12: {(x3-x2+1)*(y3-y2+1)}")
print(f"  terrarium (R=128,G=0,B=0) -> {decode_terrarium((128<<16))} m; (R=137,G=195,B=128) -> {decode_terrarium((137<<16)|(195<<8)|128)} m")
print("OK")
