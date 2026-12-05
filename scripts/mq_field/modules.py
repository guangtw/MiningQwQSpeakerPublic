"""Short-throw HF module, dual-bass cabinet, flown array, display tile and remote."""
from geometry import Model, rim, label
from transducers import cloth, driver, horn
from equipment import cabinet

def bass(distant=False):
    m=Model('block/subwoofer',distant)
    for x in (-7.55,20.9):
        for z in (.9,11.9):
            m.box('stack socket foot',(x,0,z,x+2.65,.9,z+2.2),'rubber')
            m.box('stack locator',(x+.38,15.62,z+.36,x+2.27,16,z+1.84),'edge')
    board=cabinet(m,-8,.9,.08,24,15.62,14.7,.32,2.05)
    for cx in (.64,15.36):
        driver(m,board,cx,8.91,5.72,1.65,'bass_warm' if cx<8 else 'bass')
    # Port mouths stay completely open; their upper/lower/side walls run into the enclosure.
    for cx in (.64,15.36):
        board.opening(cx,(1.64+2.85)/2,10.0,1.04,0)
        rim(m,'flared rectangular bass duct',(cx-5.1,1.64,.74,cx+5.1,2.85,3.83),.18,'metal')
    board.install()
    cloth(m,-7.34,2.98,23.34,14.96,.29,.208,.018)
    label(m,6.2,1.64,.18,3.6)
    return m

def array(distant=False):
    m=Model('block/line_array_speaker',distant)
    board=cabinet(m,-8,.54,.25,24,15.58,13.8,1.85,2.42)
    for cx in (-.4,16.4):
        driver(m,board,cx,7.98,6.23,2.01,'line')
    horn(m,board,8,7.98,3.86,10.5,1.83,'metal')
    board.install()
    cloth(m,-7.34,1.20,23.34,14.92,.42,.198,.017)
    for x in (-6.65,21.6):
        for y in (.2,14.46):
            rim(m,'flight lug',(x,y,.43,x+1.52,y+1.34,1.49),.27,'metal')
            m.box('retaining pin',(x+.27,y+.55,1.08,x+1.24,y+.82,1.36),'pin')
    label(m,5.3,1.42,.29,5.4)
    return m

def tweeter(distant=False):
    m=Model('block/tweeter',distant)
    for x in (1.62,12.65):
        m.box('isolation rail',(x,0,2,x+1.72,.58,14.22),'rubber')
    board=cabinet(m,1,.58,1,15,12,15,.88,2.95)
    horn(m,board,8,6.46,11.84,8.19,2.54,'steel')
    board.install()
    cloth(m,1.66,1.24,14.34,11.34,1.16,.182,.015)
    label(m,5.53,1.31,1.08,4.9)
    return m

def screen():
    m=Model('block/web_screen')
    # The BER is at z = -0.016 in authored model units. The opaque depth surface is z=0.
    m.box('face',(.085,.085,0,15.915,15.915,.19),'glass')
    rim(m,'flush bezel',(0,0,0,16,16,.38),.085,'coat')
    # Put illuminated surface ahead of back cover; preserve a real seam at the chassis joint.
    m.box('rear chassis',(.13,.13,.19,15.87,15.87,1.03),'coat')
    for x in (1.36,12.66):
        for y in (1.58,12.39):
            rim(m,'mounting lug',(x,y,1.03,x+1.98,y+2.02,1.83),.31,'metal')
    for i in range(13):
        x=3.5+i*.70
        m.box('cooling fin',(x,7.12,1.03,x+.22,12.84,1.82),'edge')
    rim(m,'service pocket',(4.2,2.23,1.03,11.8,5.85,1.48),.27,'metal')
    for x in (5.2,6.8,9.7):
        rim(m,'patch socket',(x,3.15,1.03,x+1.02,4.19,1.38),.19,'pin')
    return m

def remote():
    m=Model('item/remote_controller')
    m.box('back shell',(4.9,1.05,7.48,11.1,14.78,9.18),'coat')
    m.box('recessed front',(5.18,1.28,7.15,10.82,14.49,7.48),'edge')
    m.box('status window',(5.72,10.11,7.03,10.28,13.68,7.15),'glass')
    for x in (6.38,8,9.62):
        for y in (4.05,5.68,7.31):
            m.box('key',(x-.52,y-.51,6.75,x+.52,y+.51,7.15),'rubber')
    m.box('transport rocker',(5.86,8.59,6.71,10.14,9.52,7.15),'metal')
    m.box('power jewel',(9.43,12.58,6.95,9.79,12.9,7.03),'amber')
    label(m,5.97,1.87,7.02,4.05)
    m.box('battery door',(5.45,1.85,9.18,10.55,7.65,9.31),'edge')
    return m
