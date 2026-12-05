"""Box truss cut from square-section tube, with fork-and-pin couplings."""
from geometry import Model
from math import sqrt

def vertical(kind):
    m=Model('block/scaffold_vertical'+kind)
    for x in (2.5,11.5):
        for z in (2.5,11.5):
            m.box('load chord',(x,0,z,x+2,16,z+2),'metal')
    for y in (0,7.45,14.9):
        for rail in (2.75,11.75):
            m.box('welded end rail',(4.5,y,rail,11.5,y+1.1,rail+1.5),'edge')
            m.box('welded end rail',(rail,y,4.5,rail+1.5,y+1.1,11.5),'edge')
    for side in (3.35,12.35):
        for i in range(2):
            y=4.0+i*8
            for axis in ('x','z'):
                cx=side if axis=='x' else 8
                cz=8 if axis=='x' else side
                height=10.85
                m.box('diagonal load web',(cx-.31,y-height/2,cz-.31,cx+.31,y+height/2,cz+.31),
                      'metal',rotation={'axis':axis,'angle':45 if i==0 else -45,'origin':[cx,y,cz]})
    for y,attached in [(0,kind in ('_bot','_mid')),(14.76,kind in ('_top','_mid'))]:
        for x in (2.5,11.5):
            for z in (2.5,11.5):
                if attached:
                    m.box('splice collar',(x-.29,y,z-.29,x+2.29,y+1.24,z+2.29),'pin')
                else:
                    m.box('end flange',(x-.49,y,z-.49,x+2.49,y+.51,z+2.49),'edge')
    return m

def horizontal(axis):
    # Permute the Y-oriented module. Axis sign is immaterial to this symmetric truss.
    import copy
    src=vertical('_mid')
    m=Model('block/scaffold_'+axis)
    order=(0,2,1) if axis=='ns' else (1,0,2)
    for base in src.elements:
        e=copy.deepcopy(base)
        for key in ('from','to'): e[key]=[e[key][i] for i in order]
        if 'rotation' in e:
            r=e['rotation']
            r['origin']=[r['origin'][i] for i in order]
            r['axis']='xyz'[order.index('xyz'.index(r['axis']))]
            r['angle']=-r['angle']
        m.elements.append(e)
    return m

def corner(directions):
    m=Model('block/scaffold_'+directions)
    # Vertical chords match the corner collision; two distinct beam sockets reach the cell edges.
    for x in (2.5,11.5):
        for z in (2.5,11.5):
            m.box('corner column',(x,0,z,x+2,16,z+2),'metal')
    for lo in (2.5,11.5):
        for y in (2.5,11.5):
            for d in directions:
                if d in 'ns':
                    z,Z=(0,11.5) if d=='n' else (4.5,16)
                    b=(lo,y,z,lo+2,y+2,Z)
                else:
                    x,X=(0,11.5) if d=='w' else (4.5,16)
                    b=(x,y,lo,X,y+2,lo+2)
                m.box('return chord '+d,b,'metal')
    for y in (.3,14.8):
        for p in (3,12.1):
            m.box('gusset rail',(4.5,y,p,11.5,y+1,p+.9),'edge')
            m.box('gusset rail',(p,y,4.5,p+.9,y+1,11.5),'edge')
    return m

def hanger():
    m=Model('block/scaffold_hang')
    m.box('hanger tie',(3.09,1.02,7.29,12.91,2.06,8.71),'metal')
    for x in (5.68,9.64):
        for z in (7.38,8.32):
            m.box('clevis ear',(x,0,z,x+.68,1.17,z+.30),'edge')
        m.box('captive clevis pin',(x+.12,.18,7.19,x+.56,.56,8.81),'pin')
    return m
