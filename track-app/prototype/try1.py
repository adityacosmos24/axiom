import time,sys,numpy as np
from track import Track; from sim import simulate; from sensors import sense; from solver import solve,dense
tr=Track(); T=simulate(tr,1)
f=(T['vx']>6); print("slip deg p99,max",np.percentile(np.degrees(np.abs(np.arctan2(T['vy'],T['vx'])))[f],99),"delta p99",np.percentile(np.degrees(np.abs(T['delta'][f])),99))
for pl,g in (("pocket",None),("mount",None),("pocket","rx25")):
  S=sense(T,tr,1,pl,g); a=time.time(); o=solve(S,tr)
  gt=np.stack([np.interp(o['t'],T['t'],T[k]) for k in 'xy'],1); m=(o['t']>9)&(o['t']<o['t'][-1]-1)
  d=o['p'][:,:2]-gt; h=np.interp(o['t'],T['t'],T['psi']); lat=-d[:,0]*np.sin(h)+d[:,1]*np.cos(h); lon=d[:,0]*np.cos(h)+d[:,1]*np.sin(h)
  rms=lambda z:np.sqrt(np.mean(z[m]**2)).round(3)
  sp=np.hypot(*o['v'][:,:2].T)-np.interp(o['t'],T['t'],T['vx'])
  raw=np.stack([np.interp(o['t'],S['gps_t'],S['gps_xy'][:,i]) for i in (0,1)],1)-gt
  print(pl,g,"iters",o['iterations'],"s",round(time.time()-a,1),"lat",rms(lat),"lon",rms(lon),"speed",rms(sp),"raw2d",rms(np.hypot(*raw.T)),"fused2d",rms(np.hypot(*d.T)),"sigma",o['sigma'].mean().round(2),"delay",round(o['delay'],3))
