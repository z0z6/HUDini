import math, random
import numpy as np
from port import *

rng = np.random.default_rng(7)

def S_mount(az):  # linia horyzontu "górska" [deg]
    a = az * DEG
    return 2.0 + 1.6*math.sin(3*a) + 0.9*math.sin(7*a+1) + 0.35*math.sin(19*a+2) + 0.15*math.sin(41*a)
def S_flat(az): return 0.05

north = Pose([0,1,0],[1,0,0],[0,0,1])
def euler(h, p, r): return p_roll(p_pitch(p_yaw(north, h), p), r)
def pose_err(a, b):
    fe = math.acos(max(-1, min(1, a.fwd.dot(b.fwd)))) * RAD
    return fe, abs(angle_diff(a.heading, b.heading)), abs(a.pitch-b.pitch), abs(a.roll-b.roll)

# Kamera: widok 2400x1080, bufor 4:3 (FILL_CENTER), HFOV widoku 60°
vw, vh = 2400, 1080
bw, bh = 1440, 1080
scale = max(vw/bw, vh/bh)
f = (vw/2)/math.tan(30*DEG)
cam = CameraModel(vw, vh, f, bw, bh, scale)
print(f"Kamera: HFOV {cam.hfov:.1f}°, bufor {bw}x{bh}, skala {scale:.3f}")

# sprawdzenie from_physical (Pixel-like: 6.81 mm, matryca 9.8x7.4 mm, 4080x3072, strumień 1440x1080)
cm = from_physical(vw, vh, 6.81, 9.8, 7.4, 4080, 3072, 4080, 3072, 1440, 1080, False, 1.0, 1.0)
print(f"from_physical: HFOV widoku {cm.hfov:.2f}° (oczekiwane z geometrii: {2*math.atan(9.8/2/6.81)*RAD:.2f}° dla pełnej matrycy przed przycięciem)")

def render(true_pose, S, W=160, cloud=True, noise=8.0, foreground=True):
    H = round(W * bh / bw)
    Y = np.zeros((H, W)); U = np.zeros((H, W)); V = np.zeros((H, W))
    for yd in range(H):
        for xd in range(W):
            nx, ny = (xd+0.5)/W, (yd+0.5)/H
            vx, vy = cam.buf_to_view(nx, ny)
            az, el = azel_from_dir(cam.unproject(true_pose, vx, vy))
            s = S(az)
            if el > s:   # niebo: jaśniejsze i bardziej niebieskie u góry
                Y[yd,xd] = 185 + 2*(el - s); U[yd,xd] = 150; V[yd,xd] = 118
                if cloud and 0.55 < nx < 0.75 and el - s > 1.5 and el - s < 4.5:
                    Y[yd,xd] = 235; U[yd,xd] = 128; V[yd,xd] = 128   # chmura
            else:
                Y[yd,xd] = 95 - 3*(s - el); U[yd,xd] = 122; V[yd,xd] = 132
                if foreground and el < s - 2.5: Y[yd,xd] = 40      # ciemny pierwszy plan (las)
    Y += rng.normal(0, noise, Y.shape); U += rng.normal(0, noise/3, U.shape); V += rng.normal(0, noise/3, V.shape)
    return Y, U, V

def run_calibration(Y, U, V, base, S, y0=0.0, p0=0.0, r0=0.0):
    H, W = Y.shape
    pose = apply_offsets(base, y0, p0, r0)
    rowLo = [1]*W; rowHi = [0]*W
    for c in range(W):
        vx, vy = cam.buf_to_view((c+0.5)/W, 0.5)
        az, _ = azel_from_dir(cam.unproject(pose, vx, vy))
        vals = [S(az + a) for a in np.arange(-12, 12.0001, 0.5)]
        p1 = cam.project_azel(pose, az, max(vals) + 3)
        p2 = cam.project_azel(pose, az, min(vals) - 3)
        if p1 is None or p2 is None: continue
        top = int(math.floor(cam.view_to_buf(*p1)[1] * H)); bot = int(math.floor(cam.view_to_buf(*p2)[1] * H))
        rowLo[c] = max(0, top); rowHi[c] = min(H-1, bot)
    rows = detect(Y, U, V, rowLo, rowHi)
    pts = [((c+0.5)/W, rows[c]/H) for c in range(W) if not math.isnan(rows[c])]
    def toAzEl(nx, ny, yy, pp, rr):
        p = apply_offsets(base, yy, pp, rr)
        return azel_from_dir(cam.unproject(p, *cam.buf_to_view(nx, ny)))
    return solve(pts, S, toAzEl, y0, p0, r0), len(pts), rows

errs_all = []
cases = [
    ("góry, błąd czujników az+5° el-1.2° prz-2°", S_mount, (123, 2.0, 1.5), (118, 0.8, -0.5)),
    ("góry, błąd az-9° el+2° prz+3°",            S_mount, (250, 1.0, -1.0), (259, 3.0, 2.0)),
    ("góry, mały błąd az+1.5°",                  S_mount, (40, 3.0, 0.0), (38.5, 3.2, 0.4)),
    ("płaski horyzont (morze)",                  S_flat,  (10, 0.0, 0.5), (15, -1.0, -1.0)),
]
for name, S, tr, est in cases:
    true = euler(*tr); base = euler(*est)
    Y, U, V = render(true, S, cloud=(S is S_mount))
    res, npts, rows = run_calibration(Y, U, V, base, S)
    before = pose_err(base, true)
    after = pose_err(apply_offsets(base, res['yaw'], res['pitch'], res['roll']), true) if 'yaw' in res else None
    print(f"\n== {name}")
    print(f"  punkty linii nieba: {npts}/160, zaakceptowano: {res['accepted']}, azymut obserwowalny: {res.get('yaw_obs')}, błąd dopasowania {res.get('resid', float('nan')):.3f}°, σ kursu {res.get('yaw_sigma', float('nan')):.3f}°")
    print(f"  PRZED: oś {before[0]:.2f}°  kurs {before[1]:.2f}°  pochyl. {before[2]:.2f}°  przech. {before[3]:.2f}°")
    if after: print(f"  PO:    oś {after[0]:.3f}°  kurs {after[1]:.3f}°  pochyl. {after[2]:.3f}°  przech. {after[3]:.3f}°")
    if S is S_mount:
        assert res['accepted'] and after[1] < max(0.1, 2 * res['yaw_sigma']) and after[3] < 0.3, name
        errs_all.append((after[1], res['yaw_sigma']))
    else:
        assert not res['yaw_obs'] and after[2] < 0.2, name
print("\nOK")
