"""Port 1:1 Identifier.kt"""
import math
from port import *

def mask_angle(ts, az, upto):
    sa, ca = math.sin(az*DEG), math.cos(az*DEG); mx = -90
    for j in range(len(ts.dist)):
        if ts.dist[j] >= upto: break
        a = ts.sample(sa, ca, j)
        if not math.isnan(a) and a > mx: mx = a
    return mx

def observe_structure(ts, s, maxd):
    f = ts.frame
    d, az = f.inverse(s['lat'], s['lon'])
    if d > maxd or d < 15: return None
    if s.get('kind') == 'BRIDGE':
        _, a1 = f.inverse(s['lat1'], s['lon1']); _, a2 = f.inverse(s['lat2'], s['lon2'])
        half = angle_diff(a2, a1)/2; az = norm_deg(a1 + half); azh = abs(half)
        ground = max(ts.elev(s['lat1'], s['lon1']), ts.elev(s['lat2'], s['lon2']))
    else:
        azh = math.atan(s['hw']/d)*RAD; ground = ts.elev(s['lat'], s['lon'])
    azh = max(azh, 0.01)
    top = ground + s['h']
    elTop = f.app_el(d, top); elBase = f.app_el(d, ground - 3 if s.get('kind')=='BRIDGE' else ground)
    mask = mask_angle(ts, az, d - max(30, d*0.01))
    margin = elTop - mask
    vis = 'VISIBLE' if margin >= 0 else ('MARGINAL' if margin > -0.1 else 'HIDDEN')
    return dict(s=s, az=az, azh=azh, d=d, elTop=elTop, elBase=elBase, elVisLow=max(elBase, mask), margin=margin, vis=vis)

SOLID_SKIP = ('TURBINE', 'MAST', 'BRIDGE')
def apply_occlusion(obs):
    obs.sort(key=lambda o: o['d'])
    for i, far in enumerate(obs):
        for near in obs[:i]:
            if near['s'].get('kind') in SOLID_SKIP or near['vis'] == 'HIDDEN': continue
            if near['d'] > far['d'] * 0.9: continue
            if abs(angle_diff(far['az'], near['az'])) < near['azh'] * 0.8 and far['elTop'] < near['elTop'] - 0.02:
                far['vis'] = 'HIDDEN'; far['occluder'] = near['s']['name']; break
    return obs

def observe_place(ts, p, maxd):
    d, az = ts.frame.inverse(p['lat'], p['lon'])
    if d > maxd or d < 200: return None
    g = ts.elev(p['lat'], p['lon']); el = ts.frame.app_el(d, g + 8)
    return dict(p=p, az=az, d=d, el=el, vis=el >= mask_angle(ts, az, d - max(150, d*0.03)))

def identify(ts, az, el, structs, places, sAz, sEl, gps, tol, maxRange):
    hit = ts.raycast(az, el)
    near = ts.raycast(az, el - sEl) if hit else None
    far = ts.raycast(az, el + sEl) if hit else None
    rMin = float('nan') if not hit else min(near['dist'] if near else hit['dist'], hit['dist'])
    rMax = float('nan') if not hit else max(far['dist'] if far else float('inf'), hit['dist'])
    cosEl = math.cos(el*DEG); tol2 = tol*tol; raw = []
    front = None
    for o in structs:
        if o['vis'] == 'HIDDEN' or o['s'].get('kind') in SOLID_SKIP: continue
        if abs(angle_diff(az, o['az'])) <= o['azh'] and o['elVisLow'] <= el <= o['elTop']:
            if front is None or o['d'] < front: front = o['d']
    def pen(dist):
        k = 0.15 if (hit and hit['dist'] < dist*0.85 - 100) else 1.0
        if front is not None and dist > front * 1.1: k *= 0.35
        return k
    for o in structs:
        if o['vis'] == 'HIDDEN': continue
        dAzR = angle_diff(az, o['az'])
        if abs(dAzR) > 20: continue
        g = math.degrees(math.atan2(gps, o['d'])); span = o['elTop'] - o['elBase']
        hU = (0.35 if o['s']['est'] else 0.05)*span
        sA2 = sAz*sAz + g*g + tol2; sE2 = sEl*sEl + hU*hU + tol2
        dAz = max(0, abs(dAzR) - o['azh'])*cosEl
        dEl = el - o['elTop'] if el > o['elTop'] else (o['elVisLow'] - el if el < o['elVisLow'] else 0)
        l = math.exp(-0.5*(dAz*dAz/sA2 + dEl*dEl/sE2)) * o['s']['prior'] * (1 if o['vis']=='VISIBLE' else 0.5)
        l *= math.sqrt(max(0.02, min(1, max(0, o['elTop']-o['elVisLow'])/0.15))) * pen(o['d'])
        if l >= 1e-6: raw.append((o['s']['name'], l, o))
    s = sum(r[1] for r in raw) + math.exp(-0.5*2.5**2)
    cands = sorted([(n, l/s, o) for n, l, o in raw], key=lambda x: -x[1])[:6]
    best = cands[0] if cands and cands[0][1] >= 0.35 else None
    est = None
    if best and best[1] >= 0.5: est = ('OBIEKT', best[2]['d'])
    elif hit and math.isfinite(rMax) and (rMax-rMin)/hit['dist'] < 0.5: est = ('TEREN', hit['dist'])
    elif cands and cands[0][1] >= 0.2: est = ('PRAWDOPODOBNY OBIEKT', cands[0][2]['d'])
    elif hit: est = ('TEREN (PRZYBLIŻONY)', hit['dist'])
    sAzE = math.sqrt(sAz*sAz + tol2)
    clen = min(maxRange, rMax*1.3 + 1000) if (hit and math.isfinite(rMax)) else maxRange
    cor = []
    for po in places:
        dA = angle_diff(po['az'], az)
        if abs(dA) > 60: continue
        along = po['d']*math.cos(dA*DEG); off = po['d']*math.sin(dA*DEG)
        if along <= 0 or along > clen: continue
        hw = along*math.tan(2.5*sAzE*DEG) + 300 + 100*po['p']['rank']
        if abs(off) > hw: continue
        likely = abs(along - est[1]) < max(1500, est[1]*0.15) if est else False
        cor.append((po['p']['name'], along, likely))
    cor.sort(key=lambda c: c[1])
    return dict(cands=cands, best=best, est=est, hit=hit, rMin=rMin, rMax=rMax, corridor=cor)
