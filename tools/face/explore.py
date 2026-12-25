import pandas as pd, numpy as np
d=pd.read_csv("/tmp/left.csv"); T=list(d.test.unique()); print("columns:")
def grid(tag,rules):
    print("########",tag,"| per kind of album: % of nameable faces, (% wrong among given)"); print(" "*26+" | ".join(t[:16].ljust(16) for t in T))
    for n,f in rules:
        r=[]
        for t in T:
            a=d[d.test==t]; g=f(a); ok=a.ok_tenth.values==1; r.append(("%5.1f (%4.1f)"%(100*(g&ok).sum()/a.known.sum(),100*(g&~ok).sum()/max(1,g.sum()))).ljust(16))
        print(n.ljust(26)+" | ".join(r))
S=lambda a:a.s_tenth.values; M=lambda a:a.m_tenth.values
grid("s and margin",[(f"s {s:.2f} m {m:.2f}",lambda a,s=s,m=m:(S(a)>=s)&(M(a)>=m)) for s in (.18,.22,.26,.30,.34,.38,.42,.46) for m in (0,.05,.1,.15)])
grid("s + w margin",[(f"s+{w}m {b:.2f}",lambda a,w=w,b=b:S(a)+w*M(a)>=b) for w in (.3,.5,1) for b in (.25,.3,.35,.4,.45,.5,.55,.6)])
grid("clear ones: s+.5m",[(f"clear {b:.2f}",lambda a,b=b:(a.clear.values==1)&(S(a)+.5*M(a)>=b)) for b in (.3,.4,.5)]+[(f"weak {b:.2f}",lambda a,b=b:(a.clear.values==0)&(S(a)+.5*M(a)>=b)) for b in (.3,.4,.5)])
for lo,hi in ((0,.05),(.05,.1),(.1,.2),(.2,1)): grid(f"quality {lo}-{hi}",[(f"s+.5m {b:.2f}",lambda a,b=b:(a.q.values>=lo)&(a.q.values<hi)&(S(a)+.5*M(a)>=b)) for b in (.3,.4,.5)])
for lo,hi in ((3,5),(5,15),(15,60),(60,9999)): grid(f"pictures known {lo}-{hi}",[(f"s+.5m {b:.2f}",lambda a,b=b:(a.n.values>=lo)&(a.n.values<hi)&(S(a)+.5*M(a)>=b)) for b in (.3,.4,.5)])
