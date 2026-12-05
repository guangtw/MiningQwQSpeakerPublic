"""Fabricate the baffle assembly from oriented rectangular stock, in model units."""
import math
from geometry import fastener, rim
from mounts import woofer_mount, horn_mount

from stock import piece, ribbon, circle, rounded_contour

def cloth(m,x,y,X,Y,z,pitch,wire):
    """Clip two crossing beds of square wire inside the existing retaining flange."""
    rim(m,'grille retaining lip',(x-.10,y-.10,z-.069,X+.10,Y+.10,z+.15),.22,'edge')
    if m.distant:
        pitch *= 1.43
    cx,cy=(x+X)/2,(y+Y)/2
    for bed,degrees in enumerate((39,-39)):
        a=math.radians(degrees)
        dx,dy=math.cos(a),math.sin(a)
        nx,ny=-dy,dx
        span=(abs(nx)*(X-x)+abs(ny)*(Y-y))/2
        for i in range(-int(span/pitch),int(span/pitch)+1):
            ox,oy=cx+nx*i*pitch,cy+ny*i*pitch
            tx=sorted(((x-ox)/dx,(X-ox)/dx))
            ty=sorted(((y-oy)/dy,(Y-oy)/dy))
            lo,hi=max(tx[0],ty[0]),min(tx[1],ty[1])
            if hi-lo<wire: continue
            mid=(lo+hi)/2
            piece(m,'cloth '+('warp' if bed==0 else 'weft'),(ox+dx*mid,oy+dy*mid,z+bed*wire),
                  (dx,dy,0),(nx,ny,0),hi-lo,wire,wire,'wire',('north','south','up','down'))

def driver(m,board,cx,cy,r,z,kind):
    # Each point is radius fraction, front depth and material up to the next point.
    # Keep the mechanical flange separate from the roll and the cone's sloped wall.
    profiles={
        'full':('smoke_copper','dome',.280,2.92),
        'bass_warm':('graphite','smoke_copper',.345,2.63),
        'bass':('graphite','dome',.345,2.63),
        'line':('steel','graphite',.245,2.75),
    }
    cone,cap,cap_r,root=profiles[kind]
    points=[(1,.36,'metal'),(.981,.14,'edge'),(.961,.085,'metal'),(.914,.095,'edge'),
            (.896,.24,'roll'),(.876,.16,'roll'),(.851,-.015,'roll'),(.822,-.12,'roll'),
            (.795,-.15,'roll'),(.770,-.09,'roll'),(.748,.045,'roll'),(.730,.275,'roll'),
            (.713,.485,'bond'),(.694,.52,cone)]
    if kind.startswith('bass'):
        points[5:12]=[(.879,.03,'roll'),(.854,-.16,'roll'),(.836,-.20,'roll'),(.811,-.12,'roll'),
                      (.791,.08,'roll'),(.771,.13,'roll'),(.751,.05,'roll'),(.730,.275,'roll')]
    # Curvature steepens toward the throat. The outer membrane is a single material.
    # Narrow formed ribs interrupt the otherwise uninterrupted span. They have raised
    # outer slopes and a back slope, in the same pigment as the rest of the cone.
    ribs=(.36,.70) if kind.startswith('bass') else ((.46,) if kind=='line' else (.39,.72))
    ts={.18,.36,.55,.72,.87,1.0}
    for ridge in ribs: ts.update((ridge-.035,ridge,ridge+.045))
    for t in sorted(ts):
        radius=.694+(cap_r-.694)*t
        lift=.105 if t in ribs else 0
        points.append((radius,.52+(root-.52)*(.34*t+.66*t*t)-lift,cone))
    woofer_mount(m,board,cx,cy,r,z,cap_r,root)
    n=24 if m.distant else 80
    if m.distant:
        outer=points[:5]
        suspension=points[5:points.index((.694,.52,cone)):2]
        membrane=[point for point in points if point[2]==cone]
        points=outer+suspension+membrane[::3]
        if points[-1]!=membrane[-1]: points.append(membrane[-1])
    loc=cx,cy,z
    for (ra,da,mat),(rb,db,_) in zip(points,points[1:]):
        ribbon(m,'diaphragm '+mat,loc,circle(r*ra),circle(r*rb),da,db,n,mat,edges=('south','up') if ra==1 else ('south',))
    # A narrow bonding land and a convex crown, with finite thickness at the rim.
    cap_profile=[(1.025,root-.04,'bond'),(.97,root-.10,'bond')]
    height=r*cap_r*(.70 if kind.startswith('bass') else .79)
    for t in (.95,.84,.68,.50,.30,.12,0):
        cap_profile.append((t,root-.12-height*math.sqrt(1-t*t),cap))
    for (ra,da,mat),(rb,db,_) in zip(cap_profile,cap_profile[1:]):
        ribbon(m,'dust dome '+mat,loc,circle(r*cap_r*ra),circle(r*cap_r*rb),da,db,
               16 if m.distant else 56,mat,.065)
    for i in range(8):
        a=math.tau*(i+.5)/8
        fastener(m,cx+math.cos(a)*r*.943,cy+math.sin(a)*r*.943,z-.09,r*.026,board.back+.18)

def horn(m,board,cx,cy,w,h,z,finish='steel'):
    # A broad radiused mouth blends into a near-circular, recessed throat.
    d=min(w,h)*.245
    horn_mount(m,board,cx,cy,w,h,z,d)
    count=24 if m.distant else 64
    rings=[]
    for t in (0,.035,.087,.17,.29,.43,.59,.74,.86,.95,1):
        ww=d+(w-d)*(1-t)**1.30
        hh=d+(h-d)*(1-t)**1.12
        depth=2.72*(.29*t+.71*t*t)
        rings.append((rounded_contour(ww,hh,2+2.6*(1-t)),depth))
    if m.distant: rings=rings[::2]
    for i,((outer,a),(inner,b)) in enumerate(zip(rings,rings[1:])):
        ribbon(m,'waveguide wall',(cx,cy,z),outer,inner,a,b,count,'edge' if i==0 else finish,.075,('south','up') if i==0 else ('south',))
    profile=[(1,2.72,'bolt'),(.78,2.66,'bond'),(.67,2.59,'dome'),(.59,2.48,'dome'),
             (.46,2.40,'dome'),(.29,2.35,'dome'),(0,2.32,'dome')]
    for (ra,a,mat),(rb,b,_) in zip(profile,profile[1:]):
        ribbon(m,'HF dome '+mat,(cx,cy,z),circle(d*ra/2),circle(d*rb/2),a,b,
               16 if m.distant else 32,mat,.055)
    for x in (cx-w*.456,cx+w*.456):
        for y in (cy-h*.418,cy+h*.418):
            fastener(m,x,y,z-.085,.123,board.back+.11)
