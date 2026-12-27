"""Choose how strongly the track edge pulls, on sessions kept apart from the test set."""
import os; os.environ["OPENBLAS_NUM_THREADS"]=os.environ["VECLIB_MAXIMUM_THREADS"]="1"
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from track import Track; from sim import simulate; from sensors import sense; from solver import solve
OPT=[(1.,1.,False),(1.,.7,True),(2.,1.2,True)]
def run(sd):
    tr=Track(); T=simulate(tr,sd); S=sense(T,tr,sd); r=[]
    for e in OPT:
        o=solve(S,tr,want_cov=False,edge=e,iters=20); t=o["t"]; ok=(t>12)&(t<t[-1]-1.5)
        p=o["p"][:,:2]; g=np.stack([np.interp(t,T["t"],T[k]) for k in "xy"],1); n=tr.project(p)[1]; nt=np.interp(t,T["t"],T["n"])
        k=np.argmax(np.where(ok,np.abs(nt),0))
        r.append((np.sqrt(np.mean(np.sum((p-g)[ok]**2,1))),abs(nt[k]),np.sign(nt[k])*n[max(0,k-5):k+6][np.argmax(np.sign(nt[k])*n[max(0,k-5):k+6])],100*np.mean((np.abs(n)>4)[ok]&(np.abs(nt)<3.8)[ok]),100*np.mean((np.abs(nt)>4)[ok])))
    return r
if __name__=="__main__":
    with ProcessPoolExecutor(5) as ex: A=np.array(list(ex.map(run,range(21,31))))
    print("edge, position rms, true widest, estimated widest, false off %, runs seen off")
    for i,e in enumerate(OPT): print(e,A[:,i].mean(0).round(2)[[0,1,2,3]],(A[:,i,2]>4).sum(),"/",(A[:,i,1]>4).sum())
