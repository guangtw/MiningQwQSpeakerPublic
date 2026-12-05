"""Contact tests on the exported, oriented solid stock (including the distant meshes)."""
from collections import defaultdict


AXES=((1,0,0),(0,1,0),(0,0,1))

def dot(a,b):
    return sum(x*y for x,y in zip(a,b))

def cross(a,b):
    return (a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0])

class Solid:
    def __init__(self,e):
        origin,x,y=e.get('frame',((0,0,0),AXES[0],AXES[1]))
        self.axes=(x,y,cross(x,y))
        mid=[(a+b)/2 for a,b in zip(e['from'],e['to'])]
        self.r=[(b-a)/2 for a,b in zip(e['from'],e['to'])]
        self.c=[origin[j]+sum(mid[k]*self.axes[k][j] for k in range(3)) for j in range(3)]
        self.span=[self.radius(axis) for axis in AXES]

    def radius(self,n):
        return sum(r*abs(dot(axis,n)) for axis,r in zip(self.axes,self.r))

    def touches(self,other):
        delta=[a-b for a,b in zip(self.c,other.c)]
        if any(abs(d)>a+b+1e-5 for d,a,b in zip(delta,self.span,other.span)): return False
        # Separating-axis theorem for two rectangular solids, including skew struts.
        tests=(*self.axes,*other.axes,*(cross(a,b) for a in self.axes for b in other.axes))
        return all(abs(dot(delta,n))<=self.radius(n)+other.radius(n)+1e-6 for n in tests)

def check_mounts(name,mesh):
    parts=defaultdict(list)
    for e in mesh:
        key=e['name']
        if key.startswith(('diaphragm ','waveguide wall')):
            assert {'north','south'} <= set(e['faces']), (name,key,'missing exposed back')
        if key.startswith('front return'): key='cabinet return'
        if key.startswith('baffle support cleat'): key='support cleat'
        if key.startswith('diaphragm '): key='diaphragm'
        if key.startswith('HF dome '): key='HF dome'
        if key.startswith('dust dome '): key='dust dome'
        parts[key].append(Solid(e))
    def every(source,*targets):
        assert parts[source],(name,source)
        candidates=[b for t in targets for b in parts[t]]
        for a in parts[source]:
            assert any(a.touches(b) for b in candidates),(name,source,a.c,targets)
    def some(source,target):
        assert any(a.touches(b) for a in parts[source] for b in parts[target]),(name,source,target)
    every('cabinet return','perforated structural baffle')
    every('support cleat','cabinet return')
    every('support cleat','perforated structural baffle')
    every('fastener shank','perforated structural baffle')
    every('fastener shank','LF threaded rear insert','HF rear insert')
    every('fastener shank','LF cast mounting flange','HF fastening ear')
    if parts['LF cast basket strut']:
        every('LF cast basket strut','LF basket rim')
        every('LF cast basket strut','LF front motor plate')
        every('LF threaded rear insert','LF basket rim')
        every('LF compressed gasket','perforated structural baffle')
        every('LF compressed gasket','LF cast mounting flange')
        every('LF basket rim','perforated structural baffle')
        every('LF ferrite motor','LF front motor plate')
        every('LF ferrite motor','LF rear motor plate')
        some('LF cast mounting flange','diaphragm')
        some('dust dome','diaphragm')
        some('LF spider suspension','LF spider shelf')
        some('LF spider shelf','LF cast basket strut')
        some('LF spider suspension','LF coil former')
        every('LF neck adhesive land','LF coil former')
        every('LF neck adhesive land','diaphragm')
    if parts['HF throat coupling']:
        every('HF fastening ear','HF load flange')
        every('HF sealing gasket','perforated structural baffle')
        every('HF load flange','HF sealing gasket')
        some('HF load flange','waveguide wall')
        some('waveguide wall','HF throat coupling')
        some('HF throat coupling','HF dome')
        every('HF throat coupling','HF compression chamber')
        every('HF magnet yoke','HF compression chamber')
        every('HF magnet yoke','HF rear cap')
