import math, random
exec(open('test_calib.py').read().split("errs_all = []")[0])
random.seed(3)
rows_out = []
for t in range(14):
    tr = (random.uniform(0,360), random.uniform(-1,5), random.uniform(-3,3))
    est = (tr[0]+random.uniform(-9,9), tr[1]+random.uniform(-2,2), tr[2]+random.uniform(-3,3))
    true = euler(*tr); base = euler(*est)
    Y,U,V = render(true, S_mount, cloud=random.random()<0.5, noise=random.choice([5,8,12]))
    res,n,_ = run_calibration(Y,U,V, base, S_mount)
    e0 = pose_err(base, true)
    if res.get('accepted') and res['yaw_obs']:
        e1 = pose_err(apply_offsets(base, res['yaw'], res['pitch'], res['roll']), true)
        rows_out.append((e0[1], e1[1], e1[2], e1[3], res['yaw_sigma']))
        print(f"  kurs {e0[1]:5.2f}° -> {e1[1]:.3f}°  pochyl {e1[2]:.3f}°  przech {e1[3]:.3f}°  (σ zgłoszona {res['yaw_sigma']:.2f}°)")
    else:
        print(f"  kurs {e0[1]:5.2f}° -> ODRZUCONO / kurs nieobserwowalny (bezpiecznie, brak korekty)")
import numpy as np
a = np.array(rows_out)
print(f"\nzaakceptowano {len(a)}/14; błąd kursu po kalibracji: mediana {np.median(a[:,1]):.3f}°, maks {a[:,1].max():.3f}°; pochylenie maks {a[:,2].max():.3f}°; przechylenie maks {a[:,3].max():.3f}°")
print(f"odsetek przypadków z błędem ≤ 2σ: {np.mean(a[:,1] <= 2*a[:,4])*100:.0f}%")
