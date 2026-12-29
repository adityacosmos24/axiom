import sys, numpy as np
# usage: laps_gate.py TXT_MODEL FITTED_NPY GATE_X GATE_Y  -> laps crossing a north-south gate at x=GATE_X near y=GATE_Y
txt, npy, gx, gy = sys.argv[1], sys.argv[2], float(sys.argv[3]), float(sys.argv[4])
ids=np.array(sorted(int(l.split()[-1][1:5]) for l in open(txt+'/images.txt') if l.strip().endswith('.jpg') and not l.startswith('#')))
Z=np.load(npy); t=(ids-1)/3.0
cross=[]
for k in range(len(Z)-1):
    if ids[k+1]-ids[k]>3: continue
    a,b=Z[k],Z[k+1]; da,db=a[0]-gx,b[0]-gx
    if da!=db and (da*db<0 or db==0) and abs((a[1]+b[1])/2-gy)<12:
        f=da/(da-db); cross.append((t[k]+f*(t[k+1]-t[k]), int(np.sign(b[0]-a[0]))))
main=max(set(c[1] for c in cross), key=[c[1] for c in cross].count)
ct=np.array([c[0] for c in cross if c[1]==main]); lt=np.diff(ct)
print('line crossings (s):', np.round(ct,2).tolist())
for i,x in enumerate(lt):
    m=(t>=ct[i])&(t<=ct[i+1]); idx=np.where(m)[0]
    L=sum(np.linalg.norm(Z[j+1]-Z[j]) for j in idx[:-1] if ids[j+1]-ids[j]==1)
    print(f' lap {i+1}: {x:6.2f} s  {L:4.0f} m  {L/x*3.6:4.1f} km/h' + ('  <- best' if x==lt.min() else ''))
print(f'{len(lt)} laps, best {lt.min():.2f} s, median {np.median(lt):.2f} s')
