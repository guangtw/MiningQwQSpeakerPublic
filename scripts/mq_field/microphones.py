"""MQ/FIELD live input family. Units, metal finishes and lettering match the cabinets."""
from math import cos, sin, pi, tau, radians, sqrt, hypot
from geometry import Model, ASSETS, FACES, EXTERIOR, label, fastener, rim
from spot import X, Y, Z, install, radial
from stock import ribbon, circle, piece
import json

UP = (X,(0,0,-1),Y)
TOP = (X,Z,(0,-1,0))
BACK = ((-1,0,0),Y,(0,0,-1))
DEVICES = ('stage_microphone','mic_stand','mic_receiver','mic_mixer')

def lathe(m, name, profile, count, at=(0,0,0)):
    """The material belongs to the segment starting at each station."""
    for (r,z,mat),(rr,zz,_) in zip(profile,profile[1:]):
        # These profiles walk from the centre of the bottom cap up the outside.
        # stock.ribbon expects the opposite winding for its single visible face.
        ribbon(m,name,at,circle(rr),circle(r),zz,z,count,mat,.018,tangent_ends=False)

def bezel(m,name,x,y,z,r,n,edge='metal',face='rubber',h=.12):
    lathe(m,name,[(0,-h,face),(.8*r,-h,edge),(r,-.72*h,edge),(r,0,None)],n,(x,y,z))

def weave(m,far):
    # A dark acoustic windscreen is visible between the two interlaced sets of wire.
    # Follow the spherical shoulder instead of projecting a square pattern onto the head.
    rows = 9 if far else 22
    cols = 12 if far else 30
    gauge = .046 if far else .027
    rim_z = 8.66
    def pos(row,i):
        t = row/rows
        angle = max(0,t-.42)/.58*1.455
        r = 1.09*cos(angle)
        z = rim_z + min(t,.42)*2.14 + 1.09*sin(angle)
        a = tau*(i+.5*(row%2))/cols
        return r*cos(a),r*sin(a),z
    profile = [(hypot(*p[:2])-.054,p[2],'edge' if far else 'rubber')
               for p in (pos(j,0) for j in range(rows+1))]
    lathe(m,'micro windscreen',profile+[(0,10.65,None)],cols)
    for j in range(rows):
        for i in range(cols):
            a,b,c = pos(j,i)
            for step in (0,1):
                d,e,f = pos(j+1,i+step-1+j%2)
                q = hypot(a+d,b+e)
                u,v = (a+d)/q,(b+e)/q
                w = (d-a,e-b,f-c)
                l = hypot(*w)
                # Build a local frame with its wide face pointing out of the dome.
                rise = (d-a)*u+(e-b)*v
                t = (f-c)/hypot(f-c,rise)
                slope = -rise/hypot(f-c,rise)
                x = tuple(k/l for k in w)
                y = (-x[1]*slope+x[2]*t*v, x[0]*slope-x[2]*t*u, -x[0]*t*v+x[1]*t*u)
                offset = .011 if (j+step)%2 else 0
                piece(m,'micro basket braid',((a+d)/2+offset*u,(b+e)/2+offset*v,(c+f)/2),
                      x,tuple(-v for v in y),l+.009,gauge,gauge,'foil' if step else 'pin',
                      ('north',) if far else ('north','up','down'))
    lathe(m,'micro crown',[(.155,10.622,'mesh'),(.154,10.653,'metal'),(0,10.659,None)],cols)

def transmitter(far):
    m=Model('wireless')
    n=16 if far else 44
    lathe(m,'transmitter body',[(0,0,'bolt'),(.5,0,'rubber'),(.56,.075,'rubber'),
        (.575,.4,'smoke_copper'),(.578,.49,'bolt'),(.578,.58,'coat'),(.617,3.22,'rubber'),
        (.623,3.29,'edge'),(.642,3.35,'baffle'),(.705,6.85,'rubber'),(.705,6.94,'metal'),
        (.746,6.98,'edge'),(.746,7.43,'foil'),(.72,7.49,'rubber'),(.72,7.56,'edge'),
        (.8,7.61,'mesh'),(.97,8.12,'bolt'),(1.11,8.38,'metal'),(1.146,8.43,'edge'),
        (1.146,8.61,'foil'),(1.09,8.68,'bolt'),(.96,8.69,None)],n)
    for i in range(n):
        radial(m,'collar knurl',i,n,.748,7.034,2.6/n,.045,.34,'metal',('up','down','east'))
    panel=Model('power panel')
    panel.box('switch gasket',(-.407,4.50,-.697,.407,6.56,-.53),'rubber',EXTERIOR)
    panel.box('transmitter window',(-.32,5.54,-.72,.32,6.42,-.69),'glass',EXTERIOR)
    panel.box('transmit lens',(-.226,5.597,-.74,.22,5.724,-.721),'cavity',('north',))
    for i in range(4):
        panel.box('battery ladder',(-.239+i*.129,6.13,-.734,-.154+i*.129,6.31,-.72),'ink',('north',))
    for y in (5.805,5.96):
        panel.box('frequency readout',(-.22,y,-.731,.18,y+.044,-.72),'pin',('north',))
    bezel(panel,'mute switch',0,5,-.695,.273,n,'metal','bolt',.092)
    panel.box('mute index',(-.038,5.015,-.80,.038,5.18,-.786),'amber',EXTERIOR)
    install(m,panel,(0,0,0),TOP)
    # A keyed tail contact and an insulating bushing at the battery end.
    bezel(m,'charge ring',0,0,.01,.43,n,'pin','rubber',.057)
    for x in (-.147,.147):
        bezel(m,'charge contact',x,0,-.05,.072,n//2,'copper','copper',.018)
    weave(m,far)
    return m

def handheld(distant=False):
    m=Model('block/stage_microphone',distant)
    install(m,transmitter(distant),(8,2.72,8),UP)
    return m

def stand(distant=False):
    m=Model('block/mic_stand',distant)
    foot=Model('counterweight')
    n=20 if distant else 60
    lathe(foot,'weighted plinth',[(0,.025,'rubber'),(3.69,.025,'rubber'),(3.69,.19,'bolt'),
         (3.96,.19,'coat'),(4.02,.285,'edge'),(4.02,.52,'metal'),(3.93,.63,'baffle'),
         (3.48,.88,'coat'),(1.36,1.035,'rubber'),(1.28,1.04,'edge'),(1.14,1.17,'coat'),
         (1.14,1.29,'metal'),(1.03,1.41,'bolt'),(.78,1.41,None)],n)
    lathe(foot,'telescopic column',[(.93,1.32,'edge'),(.93,1.89,'metal'),(.72,2.13,'rubber'),
         (.52,2.13,'coat'),(.52,10.84,'bolt'),(.68,10.84,'edge'),(.68,11.10,'smoke_copper'),
         (.68,11.19,'bolt'),(.72,11.19,'coat'),(.72,12.57,'edge'),(.61,12.74,'bolt'),
         (.37,12.74,'pin'),(.37,19.17,'rubber'),(.55,19.17,'edge'),(.55,19.73,'metal'),
         (.68,19.73,'coat'),(.68,20.14,'bolt'),(0,20.14,None)],n//2)
    for i in range(n):
        radial(foot,'micro clutch knurl',i,n,.718,11.33,2.9/n,.054,1.12,'edge',('up','west','east'))
    install(m,foot,(8,0,8),UP)
    name=Model('plate')
    label(name,-1.11,-.19,-.075,2.22)
    install(m,name,(8,.988,5.64),(X,(0,.07493,.997189),(0,-.997189,.07493)))
    for sign in (-1,1):
        ear=Model('tilt lock')
        bezel(ear,'ratchet cap',0,0,.06,.718,n,'edge','coat',.42)
        bezel(ear,'lock washer',0,0,-.343,.41,n//2,'metal','rubber',.107)
        fastener(ear,0,0,-.507,.233,-.391)
        install(m,ear,(8+.54*sign,20.39,8),((0,0,sign),Y,(-sign,0,0)))
    m.box('swivel block',(7.52,19.82,7.55,8.48,21.33,8.45),'coat')
    angle=radians(22)
    c,s=cos(angle),sin(angle)
    # A lined cradle surrounds the handle below the switch and points at the performer.
    head=transmitter(distant)
    lathe(head,'cradle',[(.6,2.98,'rubber'),(.84,2.98,'edge'),(.912,3.13,'coat'),
        (.912,4.17,'edge'),(.84,4.33,'rubber'),(.61,4.33,None)],n)
    head.box('clip tongue',(-.43,-1.35,3.18,.43,-.786,4.13),'edge')
    install(m,head,(8,21.83-3.67*s,8+3.67*c),((-1,0,0),(0,c,s),(0,s,-c)))
    return m

def socket(m,x,y,far):
    n=12 if far else 32
    m.box('XLR flange',(x-.93,y-.9,-.09,x+.93,y+.90,.05),'rubber',EXTERIOR)
    lathe(m,'micro connector',[(0,-.11,'cavity'),(.61,-.11,'bolt'),(.61,-.275,'pin'),
         (.68,-.32,'metal'),(.769,-.27,'edge'),(.77,-.086,None)],n,(x,y,0))
    for i in range(3):
        a = tau*i/3+pi/2
        bezel(m,'micro XLR contact',x+.307*cos(a),y+.307*sin(a),-.118,.096,n//2,'foil','copper',.14)
    for s in (-1,1):
        fastener(m,x+s*.7,y+s*.68,-.132,.092,-.022)

def feet(m,back):
    for x in (2.1,13.9):
        for z in (3.38,back):
            m.box('rubber isolator',(x-.79,0,z-.49,x+.79,.36,z+.49),'rubber')

def wheel(m,x,y,z,r,h,mark,far,master=False):
    dial=Model('dial')
    n=12 if far else 32
    lathe(dial,'micro encoder',[(0,-h,'edge'),(.72*r,-h,'metal' if not master else 'smoke_copper'),
            (.87*r,-h*.922,'rubber'),(r,-h*.83,'coat'),(r,-.088,'edge'),
            (1.06*r,-.052,'rubber'),(1.06*r,.02,None)],n)
    if not far:
        for i in range(0,n,2):
            radial(dial,'micro finger flute',i,n,r,-h*.8,.122*r,.041,h*.55,'edge',('up','west','east'))
        for i in range(-6,7):
            a = pi/2+i*pi/8
            u,v=cos(a),sin(a)
            piece(dial,'micro gain scale',(1.258*r*u,1.258*r*v,-.025),(v,-u,0),(u,v,0),
                  .044,.174 if i%3==0 else .088,.033,'ink' if i%3==0 else 'foil',('north',))
    dial.box('micro knob index',(-.053,.125*r,-h-.024,.053,.83*r,-h+.017),
             'ink' if not master else 'copper',EXTERIOR)
    c,s=cos(mark),sin(mark)
    install(m,dial,(x,y,z),((c,s,0),(-s,c,0),Z))

def receiver(distant=False):
    m=Model('block/mic_receiver',distant)
    feet(m,11.72)
    m.box('wireless chassis',(.9,.32,3.38,15.1,3.60,12.56),'coat')
    m.box('extruded faceplate',(.54,.48,3.02,15.46,3.54,3.42),'baffle',EXTERIOR)
    rim(m,'chassis return',(.59,.52,2.935,15.41,3.493,3.07),.092,'edge')
    for side in (-1,1):
        x=8+side*6.924
        for y in (1.04,2.965):
            fastener(m,x,y,2.926,.165,3.12)
        m.box('rack ear',(x-.24,.82,2.86,x+.24,3.21,2.96),'metal')
        # A ball joint, the knurled coax collar and an insulated, tapered antenna.
        aerial=Model('antenna')
        n=14 if distant else 32
        lathe(aerial,'micro antenna',[(.449,-.26,'metal'),(.449,.20,'foil'),(.39,.27,'edge'),
            (.39,.78,'bolt'),(.33,.85,'rubber'),(.33,1.44,'coat'),(.24,1.62,'baffle'),
            (.154,8.23,'rubber'),(.17,8.28,'smoke_copper'),(.17,8.435,'edge'),(.13,8.49,'bolt'),
            (0,8.49,None)],n)
        for i in range(n):
            radial(aerial,'micro coax knurl',i,n,.389,.31,1.21/n,.05,.40,'pin',('up','east'))
        c,s=cos(.245),side*sin(.245)
        install(m,aerial,(8+side*5.403,3.58,11.324),((c,-s,0),(0,0,-1),(s,c,0)))
        for i in range(10 if not distant else 5):
            z=4.2+i*(.63 if not distant else 1.26)
            m.box('side intake',(8+side*7.112-.031,1.42,z,8+side*7.112+.031,2.75,z+.241),'cavity')
    top=Model('vent')
    for x in range(17 if not distant else 9):
        a=4.01+x*(.473 if not distant else .946)
        for z in (5.19,8.36):
            top.box('slot recess',(a,z,-.024,a+.185,z+2.38,.01),'cavity',EXTERIOR)
            if not distant: top.box('vent louvre',(a,z,-.06,a+.055,z+2.38,-.02),'edge',EXTERIOR)
    for x in (1.56,14.44):
        for y in (4.28,11.86):
            fastener(top,x,y,-.072,.15,.064)
    install(m,top,(0,3.60,0),TOP)
    for i in range(4):
        x=13.065-2.53*i
        m.box('wireless bezel',(x-1.165,1.104,2.89,x+1.165,2.943,3.03),'rubber',EXTERIOR)
        m.box('wireless glass',(x-1.064,1.212,2.851,x+1.064,2.826,2.90),'glass',EXTERIOR)
        for j in range(7):
            for k in range(2):
                m.box('RF AF ladder',(x+.76-j*.177,1.464+k*.332,2.829,x+.88-j*.177,1.67+k*.332,2.85),
                      'edge',('north',))
        for k in range(3):
            m.box('diversity signal',(x-.734+.162*k,1.467,2.824,x-.64+.162*k,1.678+k*.24,2.857),'copper',EXTERIOR)
        for k in range(1+i):
            m.box('channel index',(x+.627-.264*k,2.36,2.827,x+.78-.264*k,2.599,2.853),'ink',EXTERIOR)
        m.box('pilot window',(x-.447,.74,2.917,x+.447,.945,3.03),'cavity')
        m.box('pilot lens',(x-.322,.786,2.894,x+.322,.902,2.926),'copper')
    wheel(m,2.871,1.82,3.01,.698,.713,.08,distant)
    label(m,1.85,2.776,2.928,2.07)
    rear=Model('back')
    for i in range(4): socket(rear,-3.01-i*2.369,1.95,distant)
    rear.box('mains inlet',(-14.22,1.2,-.135,-12.33,2.814,.018),'rubber')
    for x in (-13.71,-13.07):
        rear.box('power blade',(x,1.777,-.204,x+.135,2.27,-.134),'pin')
    install(m,rear,(0,0,12.56),BACK)
    return m

def fader(m,x,y,master,far):
    m.box('fader well',(x-.165,1.447,-.039,x+.165,6.54,.01),'rubber',EXTERIOR)
    m.box('runner slot',(x-.082,1.514,-.052,x+.082,6.492,-.03),'cavity',('north',))
    for i in range(11):
        v=1.607+i*.459
        w=.33 if i%5==0 else .186
        m.box('gain tick',(x-.749-w,v,-.02,x-.749,v+.043,0),'ink' if i%5==0 else 'foil',('north',))
    m.box('fader stem',(x-.073,y-.114,-.376,x+.073,y+.114,-.043),'metal')
    m.box('fader sled',(x-.618,y-.59,-.417,x+.618,y+.59,-.208),'rubber')
    for s in (-1,1):
        c,t=cos(.188),s*sin(.188)
        piece(m,'finger saddle',(x,y+.319*s,-.5),X,(0,c,-t),1.28,.604,.179,
              'smoke_copper' if master else 'pin',EXTERIOR)
        if not far:
            for j in range(3):
                h=.232+j*.147
                piece(m,'grip rib',(x,y+h*s,-.474-.166*h),X,(0,c,-t),1.117,.044,.031,'edge',EXTERIOR)
    m.box('unity stripe',(x-.621,y-.056,-.493,x+.621,y+.056,-.409),'ink',EXTERIOR)

def mixer(distant=False):
    m=Model('block/mic_mixer',distant)
    feet(m,12.737)
    m.box('base pan',(.92,.342,1.172,15.08,1.26,14.75),'bolt')
    angle=.119
    c,s=cos(angle),sin(angle)
    # The control surface is raked. Fill the shallow wedge with a second folded sheet.
    piece(m,'raked console',(8,2.748,8),X,(0,s,c),14.27,13.68,1.52,'coat',FACES)
    m.box('jack tray',(.944,.716,10.281,15.056,2.736,14.77),'coat')
    plate=Model('mix plate')
    for side in (-1,1):
        x=8+side*7.081
        plate.box('armoured cheek',(x-.326,.166,-.233,x+.326,13.766,1.634),'edge')
        plate.box('side rubber insert',(x-.188,.314,-.284,x+.188,13.594,-.226),'rubber')
        for y in (.699,6.892,13.19):
            fastener(plate,x,y,-.326,.124,-.216)
    plate.box('wrist return',(1.209,.153,-.198,14.791,.469,.216),'edge')
    plate.box('jack return',(1.209,13.441,-.141,14.791,13.764,.21),'edge')
    for i in range(5):
        master=i==4
        x=13.484-i*2.489-(.70 if master else 0)
        plate.box('channel rail',(x-1.206,.59,-.024,x-1.136,13.274,.01),'edge',EXTERIOR)
        fader(plate,x,6.12,master,distant)
        for j in range(2):
            a=x-.868+j*.986
            plate.box('button bezel',(a,6.834,-.092,a+.761,7.573,.021),'rubber',EXTERIOR)
            plate.box('mute key' if j else 'cue key',(a+.045,6.89,-.234,a+.716,7.521,-.084),
                      'edge' if j else 'metal',EXTERIOR)
            plate.box('switch inlay',(a+.148,7.307,-.246,a+.611,7.404,-.231),
                      'smoke_copper' if j else 'edge',('north',))
        if master:
            label(plate,x-1.08,.812,-.061,2.17)
            wheel(plate,x,9.05,0,.839,.983,-.21,distant,True)
            plate.box('stereo meter',(x-.932,10.395,-.119,x+.932,13.239,.007),'glass',EXTERIOR)
            for j in range(2):
                for k in range(10):
                    a=x-.723+j*.821
                    v=10.544+k*.252
                    plate.box('VU segment',(a,v,-.141,a+.624,v+.155,-.117),
                              'edge',('north',))
        else:
            for j in range(i+1):
                a=x+.27-.237*j
                plate.box('channel index',(a,.867,-.02,a+.14,1.163,.006),'ink',('north',))
            wheel(plate,x,8.777,0,.612,.84,(i-1)*.24,distant)
            wheel(plate,x,10.821,0,.612,.84,(i-2)*.31,distant,True)
            # An open jack with a recessed insulator, inner contact and rolled rim.
            lathe(plate,'micro line jack',[(0,-.035,'cavity'),(.259,-.035,'bolt'),
                  (.269,-.174,'smoke_copper'),(.297,-.231,'metal'),(.348,-.261,'foil'),
                  (.499,-.261,'pin'),(.579,-.184,'metal'),(.584,-.051,'rubber'),
                  (.644,.006,None)],12 if distant else 34,(x,12.637,0))
    install(m,plate,(0,2.748-6.96*s,8-6.96*c),(X,(0,s,c),(0,-c,s)))
    rear=Model('patch')
    for i in range(4): socket(rear,-2.598-i*2.491,1.757,distant)
    for i in range(6):
        a=-14.11+i*.369
        rear.box('exhaust slot',(a,1.066,-.038,a+.197,2.472,.002),'cavity',EXTERIOR)
    install(m,rear,(0,0,14.776),BACK)
    return m

def save_routes():
    for name in DEVICES[1:]:
        data={'variants': {'facing='+f: dict(model='miningqwq:block/'+name,y=90*i)
                           for i,f in enumerate(('north','east','south','west'))}}
        (ASSETS/'blockstates'/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n',encoding='utf-8')
    path=ASSETS/'models/block/stage_microphone.json'
    data=json.loads(path.read_bytes())
    for hand in ('right','left'):
        data['display']['firstperson_'+hand+'hand']=dict(rotation=[-17,149,-8],translation=[-.6,3.4,-1.2],scale=[.91]*3)
        data['display']['thirdperson_'+hand+'hand']=dict(rotation=[64,180,0],translation=[0,1.43,-.6],scale=[.81]*3)
    data['display']['gui']=dict(rotation=[19,144,-27],translation=[0,0,0],scale=[1.26]*3)
    path.write_text(json.dumps(data,indent=2)+'\n',encoding='utf-8')
