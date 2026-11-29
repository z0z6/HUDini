import math, random, datetime as dt
import numpy as np
from astropy.coordinates import EarthLocation, AltAz, get_sun
from astropy.time import Time
import astropy.units as u
from astropy.utils import iers
iers.conf.auto_download = False
from port import norm_deg, DEG, RAD

def sun_noaa(ms, lat, lon):
    jd = ms/86400000.0 + 2440587.5; t = (jd-2451545.0)/36525.0
    l0 = norm_deg(280.46646 + t*(36000.76983 + t*0.0003032))
    m = 357.52911 + t*(35999.05029 - 0.0001537*t); e = 0.016708634 - t*(0.000042037 + 0.0000001267*t)
    mr = m*DEG
    c = math.sin(mr)*(1.914602 - t*(0.004817+0.000014*t)) + math.sin(2*mr)*(0.019993-0.000101*t) + math.sin(3*mr)*0.000289
    om = (125.04 - 1934.136*t)*DEG
    lam = (l0 + c - 0.00569 - 0.00478*math.sin(om))*DEG
    eps0 = 23 + (26 + (21.448 - t*(46.815 + t*(0.00059 - t*0.001813)))/60)/60
    eps = (eps0 + 0.00256*math.cos(om))*DEG
    decl = math.asin(math.sin(eps)*math.sin(lam)); y = math.tan(eps/2)**2; l0r = l0*DEG
    eot = 4*RAD*(y*math.sin(2*l0r) - 2*e*math.sin(mr) + 4*e*y*math.sin(mr)*math.cos(2*l0r) - 0.5*y*y*math.sin(4*l0r) - 1.25*e*e*math.sin(2*mr))
    day = ms - math.floor(ms/86400000.0)*86400000; tst = day/60000.0 + eot + 4*lon
    ha = (tst/4 - 180)*DEG; phi = lat*DEG
    el = math.asin(math.sin(phi)*math.sin(decl) + math.cos(phi)*math.cos(decl)*math.cos(ha))*RAD
    az = norm_deg(math.atan2(math.sin(ha), math.cos(ha)*math.sin(phi) - math.tan(decl)*math.cos(phi))*RAD + 180)
    return az, el

def refr(h, p=1010, T=10):
    if h < -2: return 0
    return 1.02/math.tan((h + 10.3/(h+5.11))*DEG)/60 * (p/1010)*(283/(273+T))

random.seed(5); worst_az = worst_el = worst_ref = 0; n = 0
for _ in range(60):
    lat = random.uniform(45, 56); lon = random.uniform(14, 25)
    when = dt.datetime(2026, 1, 1, tzinfo=dt.timezone.utc) + dt.timedelta(days=random.uniform(0, 1460), hours=random.uniform(0, 24))
    ms = int(when.timestamp()*1000)
    loc = EarthLocation(lat=lat*u.deg, lon=lon*u.deg, height=100*u.m)
    t = Time(when)
    aa0 = get_sun(t).transform_to(AltAz(obstime=t, location=loc))                       # bez refrakcji
    if aa0.alt.deg < 10: continue
    aa1 = get_sun(t).transform_to(AltAz(obstime=t, location=loc, pressure=1010*u.hPa, temperature=10*u.deg_C, relative_humidity=0.5, obswl=0.55*u.micron))
    az, el = sun_noaa(ms, lat, lon)
    worst_az = max(worst_az, abs(((az - aa0.az.deg + 180) % 360) - 180)); worst_el = max(worst_el, abs(el - aa0.alt.deg))
    dr = abs((el + refr(el)) - aa1.alt.deg)
    if dr > 0.03: print("  duża różnica przy alt", round(aa0.alt.deg,2), round(dr,3), "astropy refr", round(aa1.alt.deg-aa0.alt.deg,3))
    worst_ref = max(worst_ref, dr); n += 1
print(f"{n} pozycji Słońca (2026-2029, Polska): maks. błąd azymutu {worst_az:.4f}°, elewacji {worst_el:.4f}°, elewacji z refrakcją {worst_ref:.4f}°")
assert worst_az < 0.02 and worst_ref < 0.03
print("OK")
