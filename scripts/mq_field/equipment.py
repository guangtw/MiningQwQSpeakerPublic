"""Original enclosure, controls and transducer layouts for the registered equipment."""
from geometry import Model, rim, label, screw_row
from transducers import driver, cloth, horn
from mounts import Baffle

def cabinet(m,x,y,z,X,Y,Z,taper,board_z):
    """Open baffle well, side grip cutouts and a sunken rear patch bay."""
    lip=.66
    rim(m,'front return',(x,y,z,X,Y,z+3.95),lip,'coat')
    for step in range(3):
        inset=taper*step/2
        lo=z+3.95+(Z-z-4.95)*step/3
        hi=z+3.95+(Z-z-4.95)*(step+1)/3
        left,right=x+inset,X-inset
        m.box('roof',(left,Y-.68,lo,right,Y,hi),'coat')
        m.box('sole',(left,y,lo,right,y+.68,hi),'coat')
        for side in (left,right-.55):
            if step!=1:
                m.box('cheek',(side,y+.68,lo,side+.55,Y-.68,hi),'coat')
                continue
            mid=(y+Y)/2
            for a,b in [(y+.68,mid-1.5),(mid+1.5,Y-.68)]:
                m.box('grip cutout shoulder',(side,a,lo,side+.55,b,hi),'coat')
            inside=side+1.15 if side==left else side-1.15
            m.box('grip recess',(inside,mid-1.52,lo,inside+.55,mid+1.52,hi),'cavity')
            m.box('grip bar',(side+.07,mid-.24,lo,side+.47,mid+.24,hi),'edge')
    a,b=x+taper,X-taper
    rim(m,'rear plate surround',(a,y,Z-1,b,Y,Z),.81,'coat')
    m.box('recessed service panel',(a+.8,y+.8,Z-1.42,b-.8,Y-.8,Z-.74),'edge')
    mid=(x+X)/2
    for u in (mid-.85,mid+.85):
        rim(m,'input jack',(u-.44,y+2,Z-.74,u+.44,y+2.88,Z-.39),.16,'pin')
    for i in range(5):
        m.box('amp cooling fin',(mid-2.2+i*.95,Y-4.6,Z-.74,mid-1.85+i*.95,Y-1.8,Z-.19),'metal')

    return Baffle(m,(x+.47,y+.47,X-.47,Y-.47),board_z)

def surround(distant=False):
    m=Model('block/surround_speaker',distant)
    for x in (-1.6,15.8):
        for z in (1.65,16.4):
            m.box('isolation foot',(x,0,z,x+1.8,.77,z+1.8),'rubber')
    board=cabinet(m,-2.5,.77,.3,18.5,29.1,19.6,1.65,2.53)
    driver(m,board,8,10.05,7.72,2.15,'full')
    horn(m,board,8,22.25,16.25,7.8,2.12)
    board.install()
    cloth(m,-1.84,1.43,17.84,28.44,.47,.200,.017)
    label(m,4.9,1.59,.35,6.2)
    screw_row(m,[-2.16,18.16],[1.20,14.4,28.66],.30)
    return m

def console():
    m=Model('block/music_console')
    for x in (.85,13.75):
        m.box('pedestal runner',(x,0,1.25,x+1.4,.85,15.2),'rubber')
        m.box('console standard',(x+.15,.85,3,x+1.25,15.6,13.9),'edge')
    m.box('lower crossbrace',(1.95,3.1,10.4,14,4.65,12.1),'metal')
    m.box('rear enclosure',(1.35,5.7,10.9,14.65,15.6,14.9),'coat')
    for i in range(7):
        m.box('rear thermal fin',(3+i*1.56,6.5,14.9,3.42+i*1.56,12.3,15.28),'metal')
    m.box('armrest',(.3,15.4,.3,15.7,16.82,1.23),'rubber')
    for i,(lo,hi,height) in enumerate([(1.23,6.6,16.54),(6.6,10.55,17.18),(10.55,13.38,17.85)]):
        m.box('control bank',(.68,14.95,lo,15.32,height,hi),'coat')
        for side in (.3,15.32):
            m.box('end cheek',(side,14.8,lo,side+.38,height+.28,hi),'edge')
    for i in range(8):
        x=1.47+i*1.38
        m.box('fader travel',(x-.09,16.54,1.82,x+.09,16.59,5.96),'cavity')
        pos=(2.7,3.4,4.55,2.28,4,3.8,4.88,3.08)[i]
        m.box('fader cap',(x-.45,16.59,pos,x+.45,16.97,pos+.52),'metal')
        m.box('fader witness',(x-.34,16.97,pos+.21,x+.34,17.0,pos+.30),'ink')
        for j in range(2):
            z=7.51+j*1.58
            m.box('encoder collar',(x-.39,17.18,z-.39,x+.39,17.32,z+.39),'metal')
            m.box('encoder',(x-.30,17.32,z-.30,x+.30,17.88,z+.30),'rubber')
            m.box('position index',(x-.065,17.88,z-.24,x+.065,17.91,z-.02),'ink')
        m.box('channel select',(x-.32,17.85,11.32,x+.32,18.18,12.11),'steel')
    for x,z in [(12.8,3.3),(14.24,4.65)]:
        m.box('master slot',(x-.10,16.54,1.65,x+.10,16.60,6.13),'cavity')
        m.box('master fader',(x-.46,16.6,z,x+.46,17.09,z+.64),'ink')
    m.box('meter bridge',(.65,15.4,13.38,15.35,24.2,15.8),'edge')
    m.box('meter recess',(1.12,18.67,13.12,14.88,23.62,13.38),'cavity')
    for i in range(8):
        x=1.77+i*1.10
        m.box('unlit meter window',(x,19.36,13.03,x+.54,22.99,13.12),'glass')
        for j in range(4):
            m.box('meter scale',(x+.58,19.55+j*.9,13.07,x+.76,19.61+j*.9,13.12),'ink')
    label(m,10.94,21.21,13.03,3.4)
    m.box('power indicator',(12.1,19.65,13.015,12.48,19.87,13.09),'amber')
    return m
