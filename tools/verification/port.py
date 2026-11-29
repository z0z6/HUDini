"""Wierny port 1:1 algorytmów TerraHUD (Kotlin) do Pythona – do weryfikacji."""
import math
import numpy as np

A = 6378137.0
F = 1 / 298.257223563
E2 = F * (2 - F)
DEG = math.pi / 180
RAD = 180 / math.pi


def gaussian_radius(lat):
    s = math.sin(lat * DEG)
    w = 1 - E2 * s * s
    m = A * (1 - E2) / (w * math.sqrt(w))
    n = A / math.sqrt(w)
    return math.sqrt(m * n)


def norm_deg(a):
    x = math.fmod(a, 360.0)
    if x < 0:
        x += 360
    return x


def angle_diff(a, b):
    d = math.fmod(a - b, 360.0)
    if d >= 180:
        d -= 360
    if d < -180:
        d += 360
    return d


def dir_from_azel(az, el):
    a, e = az * DEG, el * DEG
    ce = math.cos(e)
    return np.array([ce * math.sin(a), ce * math.cos(a), math.sin(e)])


def azel_from_dir(v):
    n = np.linalg.norm(v)
    return norm_deg(math.atan2(v[0], v[1]) * RAD), math.asin(max(-1, min(1, v[2] / n))) * RAD


def ang_sep(az1, el1, az2, el2):
    a, b = dir_from_azel(az1, el1), dir_from_azel(az2, el2)
    return abs(math.atan2(np.linalg.norm(np.cross(a, b)), a.dot(b))) * RAD


def to_ecef(lat, lon, h):
    p, l = lat * DEG, lon * DEG
    sp, cp = math.sin(p), math.cos(p)
    n = A / math.sqrt(1 - E2 * sp * sp)
    return np.array([(n + h) * cp * math.cos(l), (n + h) * cp * math.sin(l), (n * (1 - E2) + h) * sp])


B_ = A * (1 - F)
EP2 = E2 / (1 - E2)


def ecef_to_latlon(x, y, z):
    p = math.hypot(x, y)
    th = math.atan2(z * A, p * B_)
    st, ct = math.sin(th), math.cos(th)
    lat = math.atan2(z + EP2 * B_ * st ** 3, p - E2 * A * ct ** 3)
    return lat * RAD, math.atan2(y, x) * RAD


class ObserverFrame:
    def __init__(self, lat, lon, h, k=0.13):
        self.lat, self.lon, self.height, self.k = lat, lon, h, k
        self.radius = gaussian_radius(lat)
        self.o = to_ecef(lat, lon, 0.0)
        p, l = lat * DEG, lon * DEG
        sp, cp, sl, cl = math.sin(p), math.cos(p), math.sin(l), math.cos(l)
        self.E = np.array([-sl, cl, 0.0]); self.N = np.array([-sp * cl, -sp * sl, cp]); self.U = np.array([cp * cl, cp * sl, sp])

    def inverse(self, lat2, lon2):
        d = to_ecef(lat2, lon2, 0.0) - self.o
        e, n = d.dot(self.E), d.dot(self.N)
        chord = np.linalg.norm(d)
        arc = 2 * self.radius * math.asin(min(1.0, chord / (2 * self.radius)))
        return arc, norm_deg(math.atan2(e, n) * RAD)

    def destination_fast(self, sa, ca, sd, cd):
        e = self.radius * sd * sa; n = self.radius * sd * ca; u = -self.radius * (1 - cd)
        x = self.o + e * self.E + n * self.N + u * self.U
        return ecef_to_latlon(*x)

    def destination(self, az, dist):
        th = az * DEG
        d = dist / self.radius
        return self.destination_fast(math.sin(th), math.cos(th), math.sin(d), math.cos(d))

    def app_el_fast(self, sd, cd, delta, h):
        rt = self.radius + h
        ro = self.radius + self.height
        el = math.atan2(rt * cd - ro, rt * sd)
        return (el + self.k * delta * 0.5) * RAD

    def app_el(self, dist, h):
        d = dist / self.radius
        return self.app_el_fast(math.sin(d), math.cos(d), d, h)


# ---------------------------------------------------------------- MGRS
BANDS = "CDEFGHJKLMNPQRSTUVWX"
COLS = ["ABCDEFGH", "JKLMNPQR", "STUVWXYZ"]
ROWS = "ABCDEFGHJKLMNPQRSTUV"


def zone_for(lat, lon):
    z = int(math.floor((lon + 180) / 6)) + 1
    if z > 60: z = 60
    if 56 <= lat < 64 and 3 <= lon < 12: z = 32
    if 72 <= lat < 84:
        if 0 <= lon < 9: z = 31
        elif 9 <= lon < 21: z = 33
        elif 21 <= lon < 33: z = 35
        elif 33 <= lon < 42: z = 37
    return z


def to_utm(lat, lon):
    zone = zone_for(lat, lon)
    lon0 = ((zone - 1) * 6 - 180 + 3) * DEG
    phi, lam = lat * DEG, lon * DEG
    e2 = E2; e4 = e2 * e2; e6 = e4 * e2; ep2 = e2 / (1 - e2)
    sp, cp, tp = math.sin(phi), math.cos(phi), math.tan(phi)
    n = A / math.sqrt(1 - e2 * sp * sp)
    t = tp * tp
    c = ep2 * cp * cp
    aa = cp * (lam - lon0)
    m = A * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi
             - (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * math.sin(2 * phi)
             + (15 * e4 / 256 + 45 * e6 / 1024) * math.sin(4 * phi)
             - (35 * e6 / 3072) * math.sin(6 * phi))
    E = 0.9996 * n * (aa + (1 - t + c) * aa ** 3 / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * aa ** 5 / 120) + 500000
    N = 0.9996 * (m + n * tp * (aa ** 2 / 2 + (5 - t + 9 * c + 4 * c * c) * aa ** 4 / 24 +
                               (61 - 58 * t + t * t + 600 * c - 330 * ep2) * aa ** 6 / 720))
    if lat < 0: N += 10000000
    band = BANDS[max(0, min(len(BANDS) - 1, int(math.floor((lat + 80) / 8))))]
    return zone, band, E, N


def mgrs_format(lat, lon):
    zone, band, E, N = to_utm(lat, lon)
    col = int(math.floor(E / 100000))
    cl = COLS[(zone - 1) % 3][max(0, min(7, col - 1))]
    ri = int(math.floor(N / 100000)) % 20
    if zone % 2 == 0: ri = (ri + 5) % 20
    return "%02d%s %s%s %05d %05d" % (zone, band, cl, ROWS[ri], int(math.floor(E % 100000)), int(math.floor(N % 100000)))


# ---------------------------------------------------------------- teren
def lon_to_px(lon, world): return (lon + 180) / 360 * world


def lat_to_px(lat, world):
    l = max(-85.05112878, min(85.05112878, lat)) * DEG
    return (1 - math.log(math.tan(l) + 1 / math.cos(l)) / math.pi) / 2 * world


def tile_range(lat, lon, radius, zoom):
    dlat = radius / 111320
    dlon = radius / (111320 * max(0.01, math.cos(lat * DEG)))
    world = 256 * (1 << zoom)
    x0 = int(math.floor(lon_to_px(lon - dlon, world) / 256)); x1 = int(math.floor(lon_to_px(lon + dlon, world) / 256))
    y0 = int(math.floor(lat_to_px(lat + dlat, world) / 256)); y1 = int(math.floor(lat_to_px(lat - dlat, world) / 256))
    mx = (1 << zoom) - 1
    cl = lambda v: max(0, min(mx, v))
    return cl(x0), cl(y0), cl(x1), cl(y1)


def decode_terrarium(argb):
    r = (argb >> 16) & 0xff; g = (argb >> 8) & 0xff; b = argb & 0xff
    return (r * 256.0 + g + b / 256.0) - 32768.0


class TerrainScene:
    def __init__(self, frame, elev, max_dist, min_step=25.0, rel=0.008, start=30.0):
        self.frame, self.elev, self.max_dist = frame, elev, max_dist
        d = start; L = []
        while d < max_dist:
            L.append(d); d += max(min_step, d * rel)
        L.append(max_dist)
        self.dist = L
        self.delta = [x / frame.radius for x in L]
        self.sd = [math.sin(x) for x in self.delta]
        self.cd = [math.cos(x) for x in self.delta]

    def sample(self, sa, ca, j):
        lat, lon = self.frame.destination_fast(sa, ca, self.sd[j], self.cd[j])
        h = self.elev(lat, lon)
        if math.isnan(h): return float('nan')
        return self.frame.app_el_fast(self.sd[j], self.cd[j], self.delta[j], h)

    def angle_at_distance(self, sa, ca, d):
        de = d / self.frame.radius
        sd, cd = math.sin(de), math.cos(de)
        lat, lon = self.frame.destination_fast(sa, ca, sd, cd)
        h = self.elev(lat, lon)
        return self.frame.app_el_fast(sd, cd, de, h), lat, lon, h

    def skyline(self, step=0.2):
        n = int(360 / step)
        ang = np.zeros(n); dst = np.zeros(n)
        for i in range(n):
            az = i * step * DEG
            sa, ca = math.sin(az), math.cos(az)
            best, bd = -90, 0
            for j in range(len(self.dist)):
                a = self.sample(sa, ca, j)
                if not math.isnan(a) and a > best:
                    best, bd = a, self.dist[j]
            ang[i], dst[i] = best, bd
        return Skyline(step, ang, dst)

    def observe_peak(self, lat, lon, ele):
        d, az = self.frame.inverse(lat, lon)
        if d > self.max_dist or d < 50: return None
        h = ele if not math.isnan(ele) else self.elev(lat, lon)
        pa = self.frame.app_el(d, h)
        limit = d - max(80.0, d * 0.015)
        sa, ca = math.sin(az * DEG), math.cos(az * DEG)
        mx = -90
        for j in range(len(self.dist)):
            if self.dist[j] >= limit: break
            a = self.sample(sa, ca, j)
            if not math.isnan(a) and a > mx: mx = a
        margin = pa - mx
        vis = 'VISIBLE' if margin >= 0 else ('MARGINAL' if margin > -0.15 else 'HIDDEN')
        return dict(az=az, el=pa, dist=d, h=h, margin=margin, vis=vis)

    def raycast(self, az, el):
        sa, ca = math.sin(az * DEG), math.cos(az * DEG)
        prev = 0.0
        for j in range(len(self.dist)):
            a = self.sample(sa, ca, j)
            if math.isnan(a):
                prev = self.dist[j]; continue
            if a >= el:
                lo, hi = prev, self.dist[j]
                for _ in range(14):
                    mid = 0.5 * (lo + hi)
                    am = self.angle_at_distance(sa, ca, mid)[0]
                    if not math.isnan(am) and am >= el: hi = mid
                    else: lo = mid
                _, lat, lon, h = self.angle_at_distance(sa, ca, hi)
                return dict(lat=lat, lon=lon, h=h, dist=hi)
            prev = self.dist[j]
        return None


class Skyline:
    def __init__(self, step, ang, dst):
        self.step, self.angle, self.dist = step, ang, dst

    def angle_at(self, az):
        n = len(self.angle)
        p = norm_deg(az) / self.step
        i0 = int(math.floor(p)) % n
        i1 = (i0 + 1) % n
        f = p - math.floor(p)
        return self.angle[i0] + (self.angle[i1] - self.angle[i0]) * f


# ---------------------------------------------------------------- poza i kamera
def mul(r, v): return np.array(r).reshape(3, 3) @ np.array(v, dtype=float)


def yaw_vec(v, deg):
    c, s = math.cos(deg * DEG), math.sin(deg * DEG)
    return np.array([v[0] * c + v[1] * s, v[1] * c - v[0] * s, v[2]])


class Pose:
    def __init__(self, fwd, right, up):
        self.fwd, self.right, self.up = np.array(fwd), np.array(right), np.array(up)

    @property
    def heading(self): return norm_deg(math.atan2(self.fwd[0], self.fwd[1]) * RAD)

    @property
    def pitch(self): return math.asin(max(-1, min(1, self.fwd[2]))) * RAD

    @property
    def roll(self): return math.atan2(-self.right[2], self.up[2]) * RAD


def from_rot(r, rot, world_yaw):
    fwd = mul(r, (0, 0, -1))
    if rot == 1: right, up = mul(r, (0, -1, 0)), mul(r, (1, 0, 0))
    elif rot == 2: right, up = mul(r, (-1, 0, 0)), mul(r, (0, -1, 0))
    elif rot == 3: right, up = mul(r, (0, 1, 0)), mul(r, (-1, 0, 0))
    else: right, up = mul(r, (1, 0, 0)), mul(r, (0, 1, 0))
    return p_yaw(Pose(fwd, right, up), world_yaw)


def p_yaw(p, d):
    if d == 0: return p
    return Pose(yaw_vec(p.fwd, d), yaw_vec(p.right, d), yaw_vec(p.up, d))


def p_pitch(p, d):
    if d == 0: return p
    c, s = math.cos(d * DEG), math.sin(d * DEG)
    return Pose(p.fwd * c + p.up * s, p.right, p.up * c - p.fwd * s)


def p_roll(p, d):
    if d == 0: return p
    c, s = math.cos(d * DEG), math.sin(d * DEG)
    return Pose(p.fwd, p.right * c - p.up * s, p.up * c + p.right * s)


def apply_offsets(p, y, pi, r): return p_roll(p_pitch(p_yaw(p, y), pi), r)


class CameraModel:
    def __init__(self, vw, vh, f, bufW=None, bufH=None, bufScale=1.0):
        self.vw, self.vh, self.f = vw, vh, f
        self.cx, self.cy = vw / 2, vh / 2
        self.bufW = bufW if bufW else vw
        self.bufH = bufH if bufH else vh
        self.bufScale = bufScale

    def project(self, p, d):
        zc = d.dot(p.fwd)
        if zc <= 1e-3: return None
        return self.cx + self.f * d.dot(p.right) / zc, self.cy - self.f * d.dot(p.up) / zc

    def project_azel(self, p, az, el): return self.project(p, dir_from_azel(az, el))

    def unproject(self, p, sx, sy):
        v = p.fwd + p.right * ((sx - self.cx) / self.f) - p.up * ((sy - self.cy) / self.f)
        return v / np.linalg.norm(v)

    def buf_to_view(self, nx, ny):
        return ((nx * self.bufW - self.bufW / 2) * self.bufScale + self.vw / 2,
                (ny * self.bufH - self.bufH / 2) * self.bufScale + self.vh / 2)

    def view_to_buf(self, vx, vy):
        return (((vx - self.vw / 2) / self.bufScale + self.bufW / 2) / self.bufW,
                ((vy - self.vh / 2) / self.bufScale + self.bufH / 2) / self.bufH)

    @property
    def hfov(self): return 2 * math.atan(self.vw / (2 * self.f)) * RAD


def from_physical(vw, vh, focal, sw_mm, sh_mm, pw, ph, aw, ah, stw, sth, rotated, zoom, corr):
    pitch = sw_mm / pw
    f_active = focal / pitch
    sa = stw / sth; aa = aw / ah
    cropW = aw if sa >= aa else ah * sa
    f_stream = f_active * stw / cropW
    bw = sth if rotated else stw
    bh = stw if rotated else sth
    scale = max(vw / bw, vh / bh)
    return CameraModel(vw, vh, f_stream * scale * zoom * corr, bw, bh, scale)


# ---------------------------------------------------------------- wizja
WIN, MAXJ, JP = 3, 3, 2.5


def edge_score(Y, U, V, w, c, r):
    ya = yb = ua = ub = va = vb = 0.0; n = 0
    for dc in (-1, 0, 1):
        cc = max(0, min(w - 1, c + dc))
        for k in range(1, WIN + 1):
            ya += Y[r - k, cc]; yb += Y[r + k - 1, cc]
            ua += U[r - k, cc]; ub += U[r + k - 1, cc]
            va += V[r - k, cc]; vb += V[r + k - 1, cc]
            n += 1
    dY, dU, dV = (ya - yb) / n, (ua - ub) / n, (va - vb) / n
    return abs(dY) + 1.5 * (abs(dU) + abs(dV)) + 0.3 * max(0, dY)


def detect(Y, U, V, rowLo, rowHi, min_edge=10.0):
    h, w = Y.shape
    score = np.zeros((w, h)); active = [False] * w
    for c in range(w):
        lo = max(WIN, rowLo[c]); hi = min(h - WIN, rowHi[c])
        if lo > hi: continue
        active[c] = True
        for r in range(lo, hi + 1):
            score[c, r] = edge_score(Y, U, V, w, c, r)
    acc = np.zeros((w, h)); frm = np.zeros((w, h), dtype=int)
    acc[0] = score[0]
    for c in range(1, w):
        prev = acc[c - 1]
        for r in range(h):
            best, arg = -1e30, r
            for q in range(max(0, r - MAXJ), min(h - 1, r + MAXJ) + 1):
                v = prev[q] - JP * abs(q - r)
                if v > best: best, arg = v, q
            acc[c, r] = best + score[c, r]; frm[c, r] = arg
    r = int(np.argmax(acc[w - 1]))
    path = [0] * w
    for c in range(w - 1, -1, -1):
        path[c] = r; r = frm[c, r]
    out = [float('nan')] * w
    for c in range(w):
        if not active[c]: continue
        s = score[c, path[c]]
        if s >= min_edge and s >= 0.6 * score[c].max():
            r = path[c]
            # krawędź leży na granicy wierszy r-1 | r  (y = r); doprecyzowanie paraboliczne
            off = 0.0
            if 0 < r < h - 1:
                a, b, cc = score[c, r - 1], score[c, r], score[c, r + 1]
                den = a - 2 * b + cc
                if den < 0: off = max(-0.5, min(0.5, 0.5 * (a - cc) / den))
            out[c] = r + off
    return out


def median(a):
    if len(a) == 0: return float('nan')
    s = sorted(a); m = len(s) // 2
    return s[m] if len(s) % 2 == 1 else 0.5 * (s[m - 1] + s[m])


def mad(a, c): return median([abs(x - c) for x in a])


def trimmed_rms(res, keep=0.8):
    a = sorted(abs(v) for v in res)
    k = max(1, int(len(a) * keep))
    return math.sqrt(sum(v * v for v in a[:k]) / k)


def line_cost(r, x, sx, sxx):
    n = len(r); sy = sum(r); sxy = sum(a*b for a, b in zip(x, r))
    den = n * sxx - sx * sx
    sl = (n * sxy - sx * sy) / den if abs(den) > 1e-12 else 0.0
    e = (sy - sl * sx) / n
    res = [r[i] - e - sl * x[i] for i in range(n)]
    med = median(res)
    return trimmed_rms([v - med for v in res])


def solve(points, sky, toAzEl, y0, p0, r0, search=12.0, min_points=25):
    if len(points) < min_points: return dict(accepted=False)
    yaw, pitch, roll = y0, p0, r0
    n = len(points)
    st = {}

    def refresh():
        c = toAzEl(0.5, 0.5, yaw, pitch, roll)
        az, el, x = [], [], []
        for p in points:
            ae = toAzEl(p[0], p[1], yaw, pitch, roll)
            az.append(ae[0]); el.append(ae[1]); x.append(angle_diff(ae[0], c[0]) * DEG)
        st['az'], st['el'], st['x'] = az, el, x

    refresh()
    vals = [sky(a) for a in st['az']]
    relief = float(np.std(vals))
    yaw_obs = relief >= 0.25
    final = float('nan')
    yaw_sigma = float('nan')
    for pi, (rng, step) in enumerate([(search, 0.1), (1.0, 0.02), (0.25, 0.005)]):
        az, el, x = st['az'], st['el'], st['x']
        bestD, bestC, costs = 0.0, 1e30, []
        if yaw_obs:
            sx0 = sum(x); sxx0 = sum(v*v for v in x)
            d = -rng
            while d <= rng + 1e-9:
                r = [sky(az[i] + d) - el[i] for i in range(n)]
                cst = line_cost(r, x, sx0, sxx0); costs.append(cst)
                if cst < bestC: bestC, bestD = cst, d
                d += step
            if pi == 0 and bestC > 0.6 * median(costs):
                yaw_obs = False; bestD = 0.0
            if pi == 1 and yaw_obs:
                # krzywizna minimum: cost^2 ≈ c0^2 + a (d-d0)^2  ->  σ ≈ c0 / sqrt(m a) * 3 (korelacja kolumn)
                ds = [-rng + i * step for i in range(len(costs))]
                i0 = min(range(len(costs)), key=lambda i: costs[i])
                lo, hi = max(0, i0 - 15), min(len(costs), i0 + 16)
                X = np.array([(ds[i] - ds[i0]) ** 2 for i in range(lo, hi)])
                Yc = np.array([costs[i] ** 2 - costs[i0] ** 2 for i in range(lo, hi)])
                a_ = float((X * Yc).sum() / max(1e-12, (X * X).sum()))
                yaw_sigma = 3 * costs[i0] / math.sqrt(n * a_) if a_ > 1e-9 else float('inf')
                if yaw_sigma > 0.5: yaw_obs = False; bestD = 0.0
        r = [sky(az[i] + bestD) - el[i] for i in range(n)]
        e0 = median(r); m = mad(r, e0); thr = max(3 * 1.4826 * m, 0.05)
        sx = sy = sxx = sxy = 0.0; k = 0
        for i in range(n):
            if abs(r[i] - e0) > thr: continue
            sx += x[i]; sy += r[i]; sxx += x[i] ** 2; sxy += x[i] * r[i]; k += 1
        eps, slope = e0, 0.0
        den = k * sxx - sx * sx
        if k >= min_points // 2 and abs(den) > 1e-9:
            slope = (k * sxy - sx * sy) / den
            eps = (sy - slope * sx) / k
        yaw += bestD; pitch += eps
        if abs(slope) < 10: roll += -slope
        refresh()
        r = [sky(st['az'][i]) - st['el'][i] for i in range(n)]
        med = median(r); final = trimmed_rms([v - med for v in r])
    return dict(accepted=final < 0.3, yaw=yaw, pitch=pitch, roll=roll, resid=final, n=n, yaw_obs=yaw_obs, yaw_sigma=yaw_sigma)
