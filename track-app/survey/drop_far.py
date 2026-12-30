"""Cameras far from all the others in a COLMAP text model: a chunk that joined badly. Prints their image names, one per line.
usage: drop_far.py TXT_MODEL [FACTOR]   (far = more than FACTOR x the median distance from the median camera; default 10)"""
import sys, numpy as np
from scipy.spatial.transform import Rotation as R
names, C = [], []
for line in open(sys.argv[1] + '/images.txt'):
    p = line.split()
    if len(p) >= 10 and p[-1].endswith('.jpg') and not line.startswith('#'):
        qw, qx, qy, qz, tx, ty, tz = map(float, p[1:8])
        C.append(-R.from_quat([qx, qy, qz, qw]).inv().apply([tx, ty, tz])); names.append(p[-1])
C = np.array(C); d = np.linalg.norm(C - np.median(C, 0), axis=1)
k = float(sys.argv[2]) if len(sys.argv) > 2 else 10.0
print('\n'.join(n for n, x in zip(names, d) if x > k * np.median(d)))
