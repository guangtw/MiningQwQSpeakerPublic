"""MQ/FIELD nine-cell stage light. All dimensions in sixteenths of one block."""
from math import cos, sin, pi, tau, radians, sqrt, exp
from geometry import Model, FACES, fastener, label, rim
from stock import piece, ribbon, circle, rounded_contour

X,Y,Z = (1,0,0),(0,1,0),(0,0,1)
ZERO = (0,0,0)
PIVOT = (8,7.2,8)

def install(m,assembly,origin,axes):
    """Compose an assembly's stock frames with the mounting frame, including the tilt."""
    def rotate(point,offset=ZERO):
        return [round(offset[i]+sum(point[j]*axes[j][i] for j in range(3)),7) for i in range(3)]
    for e in assembly.elements:
        at,x,y=e.get('frame',(ZERO,X,Y))
        e['frame']=[rotate(at,origin),rotate(x),rotate(y)]
        m.elements.append(e)

def turn(m,name,points,count):
    """Lathe a profile exactly as the array's cones, with finite thickness on each strip."""
    for (r,z,mat),(r2,z2,_) in zip(points,points[1:]):
        ribbon(m,name+' '+mat,ZERO,circle(r),circle(r2),z,z2,count,mat,.038)

def radial(m,name,i,n,r,z,width,height,length,mat,faces=FACES):
    a=tau*i/n
    u,v=cos(a),sin(a)
    piece(m,name,(r*u,r*v,z),(v,-u,0),(u,v,0),width,height,length,mat,faces)

# A square nine-cell wash head uses the same inset baffle, returns and designation
# rail as the array cabinets. The lens plane and pitch are also used in StageBeam.
PITCH = 2.75

def emitter(head,x,y,far):
    n = 16 if far else 36
    origin = (x,y,0)
    # Separate black gasket, turned metal seat and dark reflector around each optic.
    seat = [(1.345,-4.92,'bolt'),(1.31,-5.075,'edge'),(1.22,-5.12,'steel'),
            (1.16,-5.12,'rubber'),(1.085,-4.98,'cavity'),(1.01,-4.97,'foil'),
            (.955,-5.03,'glass')]
    for (r,z,mat),(s,d,_) in zip(seat,seat[1:]):
        ribbon(head,'emitter seat '+mat,origin,circle(r),circle(s),z,d,n,mat,
               .035,tangent_ends=False)
    # Thin convex TIR optics. Cool outer facets and a warm phosphor core under
    # a broad highlight give the unpowered lenses depth without a painted pupil.
    steps = 5 if far else 13
    for k in range(steps):
        a,b = 1-k/steps,1-(k+1)/steps
        ribbon(head,'optical crown',origin,circle(.99*a),circle(.99*b),
               -5.39+.38*a*a,-5.39+.38*b*b,n,'glass',.038,tangent_ends=False)
        for j,e in enumerate(head.elements[-n:]):
            t = tau*(j+.5)/n
            r = (a+b)*.5
            u,v = r*cos(t),r*sin(t)
            gloss = exp(-((u-.27+.36*(v-.51))/.43)**4-((v-.51)/.13)**2)
            bounce = exp(-((r-.80)/.105)**2)*max(0,-.78*u-.63*v)**2
            facet = (.5+.5*cos(12*t))*exp(-((r-.61)/.22)**2)
            phosphor = exp(-(r/.33)**3)
            light = 132*gloss+105*bounce+40*facet+32*(1-r)
            e['rgb'] = '%02x%02x%02x'%tuple(round(min(255,c+light+phosphor*w))
                                            for c,w in ((39,55),(51,53),(57,45)))

def optics(head,far):
    head.box('recessed baffle',(-5.09,-4.72,-4.94,5.09,4.72,-4.59),'bolt')
    rim(head,'front return',(-5.42,-4.96,-5.55,5.42,4.96,-3.54),.39,'coat')
    rim(head,'inner trim',(-5.06,-4.6,-5.39,5.06,4.6,-5.01),.085,'edge')
    rim(head,'gasket',(-5.055,-4.59,-5.06,5.055,4.59,-4.91),.11,'cavity')
    for row in (-1,0,1):
        for col in (-1,0,1):
            emitter(head,col*PITCH,row*PITCH,far)
    for side in (-1,1):
        x = side*4.53
        for y in (-4.16,4.16):
            fastener(head,x,y,-5.075,.148,-4.73)
        head.box('grille recess',(x-.30,-3.69,-4.995,x+.30,3.69,-4.91),'cavity')
        for i in range(-13,14):
            y = i*.27
            head.box('grille blade',(x-.285,y-.048,-5.052,x+.285,y+.048,-4.985),'edge')
    label(head,-1.95,-4.88,-5.612,3.90)

def housing(head,far):
    # A shallow return, narrow isolation joint and tapered amplifier enclosure.
    # The curved rear casting mates with the fan module.
    rim(head,'front seam',(-5.30,-4.82,-3.60,5.30,4.82,-3.34),.52,'rubber')
    sections = [(8.0,7.7,3.3,5.64,'edge'),(8.7,8.24,4,5.17,'coat'),
                (9.70,8.68,6,4.32,'edge'),(9.70,8.68,6,4.12,'rubber'),
                (9.78,8.77,6,3.96,'coat'),(10.24,9.24,8,-.98,'coat'),
                (10.62,9.62,11,-3.45,'edge')]
    for (w,h,p,z,mat),(W,H,P,end,_) in zip(sections,sections[1:]):
        n = 32 if far else 72
        ribbon(head,'cast shell '+mat,ZERO,rounded_contour(w,h,p),rounded_contour(W,H,P),
               z,end,n,mat,.09,('south',))
        # Overlap adjoining tangent strips so the tapered seams never show sky.
        for e in head.elements[-n:]:
            for axis,pad in enumerate((.024,.026)):
                e['from'][axis] = round(e['from'][axis]-pad,4)
                e['to'][axis] = round(e['to'][axis]+pad,4)
    # Close the corners where the tapered shell meets the rectangular return.
    head.box('front backing',(-5.26,-4.80,-3.56,5.26,4.80,-3.37),'rubber')
    for sign in (-1,1):
        # The front module separates at a thin rubber joint, with two captive screws.
        cheek = Model('cheek')
        cheek.box('service seam',(-.075,-4.89,-.045,.075,4.89,.07),'rubber')
        for y in (-3.92,3.92):
            fastener(cheek,sign*.49,y,-.093,.148,.22)
        install(head,cheek,(sign*5.42,0,-4.31),((0,0,sign),Y,(-sign,0,0)))
        x = sign*4.94
        head.box('air intake',(x-.16,-2.83,1.62,x+.16,2.83,4.19),'cavity')
        for j in range(-8,9):
            y = j*.326
            head.box('cast louvre',(x-.22,y-.064,1.62,x+.22,y+.064,4.18),'edge')
        y = sign*4.48
        head.box('sink bed',(-3.56,y-.23,.04,3.56,y+.16,4.21),'cavity')
        for j in range(-10,11):
            x = j*.324
            head.box('cooling fin',(x-.063,y-.32,.12,x+.063,y+.32,4.19),'edge')
        for side in (-1,1):
            x = side*3.72
            head.box('case rail',(x-.22,y-.25,-3.4,x+.22,y+.25,4.28),'coat')

def rear(head,far):
    back=Model('rear')
    n=24 if far else 64
    # Closed rear bulkhead around the fan. The fan's annular shroud overlaps the aperture.
    ribbon(back,'service hatch',ZERO,rounded_contour(8.16,7.88,3.3),circle(3.52),
           -.195,-.18,n,'coat',.15,('up','south'))
    for sx in (-1,1):
        for sy in (-1,1):
            fastener(back,sx*3.03,sy*2.78,-.31,.132,.05)
    turn(back,'fan shroud',[(3.72,.41,'coat'),(3.91,-.08,'metal'),(3.83,-.21,'edge'),
         (3.47,-.21,'rubber'),(3.34,-.09,'cavity'),(3.28,.45,'cavity'),(0,.45,'cavity')],n)
    for i in range(9):
        radial(back,'fan rotor blade',i,9,2,.19,1.06,2.37,.10,'graphite')
    turn(back,'fan hub',[(1.07,.18,'bolt'),(.9,.04,'edge'),(.76,.01,'coat'),(0,.01,'coat')],n//2)
    for bed,angle in enumerate((.67,-.67)):
        u,v=cos(angle),sin(angle)
        count=11 if far else 20
        for j in range(-count,count+1):
            offset=3.32*j/(count+.25)
            piece(back,'fan guard wire',(-v*offset,u*offset,-.105-bed*.046),(u,v,0),(-v,u,0),
                  2*sqrt(3.36**2-offset**2),.042,.045,'wire',('north','up','down'))
    for i in range(4):
        a=tau*i/4+pi/4
        fastener(back,3.655*cos(a),3.655*sin(a),-.29,.14,.28)
    install(head,back,(0,0,5.42),((-1,0,0),Y,(0,0,-1)))

def yoke(m,far):
    # A double-shear bracket, swivel and a horizontal power/control panel.
    m.box('mounting saddle',(5.28,15.65,6.28,10.72,16,9.72),'metal')
    mount=Model('swivel')
    turn(mount,'swivel ring',[(1.62,.1,'metal'),(1.95,-.04,'edge'),(1.95,-.23,'rubber'),
          (1.64,-.29,'rubber'),(1.64,-.57,'metal'),(2.15,-.69,'edge'),(2.15,-.89,'coat')],
          20 if far else 48)
    install(m,mount,(8,15.73,8),(X,(0,0,-1),Y))
    m.box('bridge',(1.34,13.38,6.10,14.66,14.92,9.90),'coat')
    m.box('bridge lid',(1.56,14.92,6.22,14.44,15.08,9.78),'edge')
    # A flush front like the speaker rail. Keep controls with the cabling at the rear.
    rim(m,'bridge bezel',(1.62,13.55,6.015,14.38,14.77,6.13),.11,'edge')
    m.box('bridge intake',(1.73,13.66,6.047,14.27,14.66,6.11),'cavity')
    for j in range(-18,19):
        x = 8+j*.326
        m.box('bridge vane',(x-.052,13.66,6.018,x+.052,14.66,6.07),'coat')
    # Recessed signal and power connectors on the rear of the mounting bridge.
    panel=Model('patch')
    panel.box('I/O plate',(-5.85,-.63,-.065,5.85,.63,0),'edge')
    for x in (-4.3,-2.9,2.9,4.3):
        jack=Model('connector')
        turn(jack,'locking socket',[(.50,0,'metal'),(.50,-.22,'pin'),(.39,-.22,'cavity'),
             (.37,-.11,'cavity'),(0,-.11,'cavity')],12 if far else 24)
        for i in range(3):
            radial(jack,'contact',i,3,.194,-.186,.078,.078,.084,'copper')
        install(panel,jack,(x,0,0),(X,Y,Z))
    panel.box('control glass',(-1.96,-.49,-.13,1.96,.49,-.05),'glass')
    for x in (-1.72,-1.36,-1):
        panel.box('menu key',(x,-.19,-.18,x+.24,.19,-.12),'pin')
    for i in range(3):
        x = -.34+i*.72
        # The local x-axis reads right-to-left from the rear of the fixture.
        for y in (-.34,.34):
            if i==0: continue
            panel.box('address segment',(x,y,-.15,x+.36,y+.064,-.12),'foil')
        for y in (-.27,.07):
            for side in (0,.38):
                if i==0 and side: continue
                panel.box('address segment',(x+side-.045,y,-.15,x+side+.02,y+.24,-.12),'foil')
    install(m,panel,(8,14.15,9.90),((-1,0,0),Y,(0,0,-1)))
    for side in (-1,1):
        arm=Model('fork')
        # Local front normal points out of the fixture on both sides.
        arm.box('cast fork',(-1.42,.12,-.39,1.42,6.37,.46),'coat')
        arm.box('arm inset',(-1.1,2.10,-.44,1.1,5.91,-.37),'cavity')
        for x in (-1.33,1.33):
            arm.box('fork rib',(x-.13,1.17,-.51,x+.13,6.40,.48),'edge')
        for j in range(7):
            y=2.56+j*.435
            arm.box('fork vent',(-.97,y,-.56,.97,y+.158,-.44),'metal')
        for x in (-.88,.88):
            fastener(arm,x,5.82,-.54,.13,.19)
        # Low-profile sealed pan/tilt motors replace the knurled handwheel.
        turn(arm,'tilt clutch',[(1.17,1.45,'metal'),(1.28,.78,'rubber'),(1.43,.68,'coat'),
             (1.50,.51,'coat'),(1.50,-.42,'edge'),(1.43,-.50,'coat'),(1.34,-.50,'rubber'),
             (1.29,-.46,'rubber'),(1.24,-.46,'edge'),(1.17,-.53,'coat'),(0,-.53,'coat')],
             20 if far else 48)
        label(arm,-.95,-.16,-.55,1.90)
        install(m,arm,(8+side*6.22,7.2,8),((0,0,side),Y,(-side,0,0)))

def spot(distant=False):
    m=Model('block/stage_lamp',distant)
    yoke(m,distant)
    head=Model('head')
    optics(head,distant)
    housing(head,distant)
    rear(head,distant)
    c,s=cos(radians(23)),sin(radians(23))
    install(m,head,PIVOT,(X,(0,c,-s),(0,s,c)))
    if distant:
        # At distance the edges of adjoining tangent strips are below a pixel.
        for e in m.elements:
            if e['name'] in ('grille blade','bridge vane','address segment','raised designation'):
                e['faces']=['north']
            if e['name'].startswith(('cast shell ','objective housing ','tilt clutch ','swivel ring ','fan ')):
                e['faces']=[face for face in e['faces'] if face not in ('west','east')]
    return m
