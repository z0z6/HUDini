# Weryfikacja algorytmów (Python)

`port.py` – wierny port 1:1 rdzenia obliczeniowego z Kotlina.
Testy porównują go z niezależnymi bibliotekami:

```
pip install numpy pyproj mgrs mercantile
python test_geo.py         # WGS84 vs pyproj, MGRS vs mgrs, kafle vs mercantile
python test_terrain.py     # linia wzroku vs prosta w ECEF, dalmierz
python test_calib.py       # autokalibracja na syntetycznym obrazie
python test_calib_mc.py    # 14 losowych scen (statystyka błędu)
python test_identify.py    # pewność identyfikacji
```
