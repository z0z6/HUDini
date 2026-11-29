# Port TerrainScene.identify (tylko część probabilistyczna) – sprawdzenie sensowności pewności
import math
from port import ang_sep
def identify(az, el, peaks, sig, gps, tol, hit_dist=None):
    best=None; bestL=0; sumL=0; second=None
    for p in peaks:
        if p['vis']=='HIDDEN': continue
        sep = ang_sep(az, el, p['az'], p['el'])
        if sep > 15: continue
        g = math.degrees(math.atan2(gps, p['dist']))
        s2 = sig*sig + g*g + tol*tol
        l = math.exp(-0.5*sep*sep/s2) * (1.0 if p['vis']=='VISIBLE' else 0.5)
        if hit_dist is not None and abs(hit_dist-p['dist'])/p['dist'] < 0.1: l *= 1.5
        sumL += l
        if l > bestL: second, best, bestL = best, p, l
    conf = bestL/(sumL+math.exp(-0.5*2.5**2)) if best else 0
    return (best['name'] if best and conf >= 0.25 else None), conf
P = [dict(name='A', az=100.0, el=2.0, dist=20000, vis='VISIBLE'),
     dict(name='B', az=101.0, el=2.1, dist=35000, vis='VISIBLE'),
     dict(name='C', az=104.0, el=1.0, dist=50000, vis='MARGINAL')]
for sig, label in [(0.3,'po kalibracji'), (3.0,'sam kompas')]:
    for az in (100.0, 100.4, 100.6, 104.0, 107.0):
        n, c = identify(az, 2.0, P, sig, 5, 0.1)
        print(f"  σ={sig:>3} ({label:13s}) celownik az {az}: -> {n}  pewność {c*100:.0f}%")
