import pandas as pd, numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.preprocessing import StandardScaler
from sklearn.pipeline import make_pipeline
d=pd.read_csv("/tmp/left.csv"); K=["mean","top3","tenth","max","mt"]; d["ln"]=np.log(d.n)
T=list(d.test.unique()); print(d.groupby("test",sort=False).agg(n=("ok","size"),known=("known","mean"),first=("ok","mean"),clear=("clear","mean"),q=("q","mean")))
def rep(tag,sc,ok,known):
    """share of the nameable faces named with at most x wrong among the named"""
    o=np.argsort(-sc); c=np.cumsum(ok[o]); w=np.arange(1,len(o)+1)-c; r=[]
    for x in (.01,.03,.05,.1,.3,.5):
        g=np.where(w<=x*np.arange(1,len(o)+1))[0]; r.append(100*c[g[-1]]/known.sum() if len(g) else 0)
    return tag+" "+" ".join("%5.1f"%v for v in r)
print("columns: share of known faces found with 1 3 5 10 30 50 % wrong")
F0=["s","m","zx","zp","self"]
def feats(k): return [f"{f}_{k}" for f in F0]
sets={"mt only":feats("mt"),"tenth only":feats("tenth"),"mean only":feats("mean"),"mt q n":feats("mt")+["q","ln","clear"],"all q n":sum([feats(k) for k in K],[])+["q","ln","clear"],"s m":["s_mt","m_mt"],"s m zx":["s_mt","m_mt","zx_mt"],"s m zp":["s_mt","m_mt","zp_mt"],"s m zx zp":["s_mt","m_mt","zx_mt","zp_mt"],"zx zp m":["m_mt","zx_mt","zp_mt"]}
for t in T:
    a=d[d.test==t]; print("==",t,len(a))
    for k in K:
        ok=a[f"ok_{k}"].values; print("  %-6s first %.1f%%"%(k,100*ok.sum()/max(1,a.known.sum())))
        for f in F0: print(rep("    %-10s"%f,a[f"{f}_{k}"].values,ok,a.known.values))
        print(rep("    %-10s"%"zx+zp",(a[f"zx_{k}"]+a[f"zp_{k}"]).values,ok,a.known.values)); print(rep("    %-10s"%"min(zx,zp)",np.minimum(a[f"zx_{k}"],a[f"zp_{k}"]).values,ok,a.known.values))
    # learned on the other kinds of albums only
    fam=("family","bad"); tr=d[[not (x==t or (x.startswith(fam) and t.startswith(fam))) for x in d.test]]; w=1/tr.groupby("test").ok.transform("size")
    for n,fe in sets.items():
        m=make_pipeline(StandardScaler(),LogisticRegression(C=1,max_iter=2000)); m.fit(tr[fe],tr.ok,logisticregression__sample_weight=w*len(tr)); p=m.predict_proba(a[fe])[:,1]
        cal=[(lambda q:"%d/%.0f%%"%(q.sum(),100*a.ok.values[q].mean() if q.any() else 0))((p>=lo)&(p<hi)) for lo,hi in ((0,.1),(.1,.3),(.3,.6),(.6,.9),(.9,.97),(.97,1.01))]
        print(rep("  LR %-10s"%n,p,a.ok.values,a.known.values),"| right by p:"," ".join(cal))
    m=GradientBoostingClassifier(subsample=.5,random_state=0).fit(tr[sets["mt q n"]],tr.ok,sample_weight=w*len(tr)); print(rep("  GB %-10s"%"mt q n",m.predict_proba(a[sets["mt q n"]])[:,1],a.ok.values,a.known.values))
w=1/d.groupby("test").ok.transform("size")
for n in ("s m","s m zx zp","mt q n"):
    m=make_pipeline(StandardScaler(),LogisticRegression(C=1,max_iter=2000)); m.fit(d[sets[n]],d.ok,logisticregression__sample_weight=w*len(d)); s,l=m[0],m[1]; c=l.coef_[0]/s.scale_
    print(n,dict(zip(sets[n],c.round(4))),"const",round(float(l.intercept_[0]-(c*s.mean_).sum()),4))
