"""Baffle joinery and transducer hardware. Dimensions are in sixteenths of a block."""
import math
from geometry import rim
from stock import piece, circle, ribbon, rounded_contour

class Baffle:
    def __init__(self, model, bounds, front):
        self.model = model
        self.bounds = bounds
        self.front = front
        self.back = front + .83
        self.holes = []

    def opening(self, cx, cy, width, height, exponent):
        self.holes.append((cx, cy, width/2, height/2, exponent))

    def install(self):
        x,y,X,Y = self.bounds
        # Stock extends into the cabinet returns. Behind it, four cleats engage
        # both the outer shell and the back of the baffle on a continuous ledge.
        rim(self.model,'baffle support cleat',(x,y,self.back-.07,X,Y,self.back+.53),.40,'edge')
        # Slice solid sheet stock around the union of the apertures. Snap adjoining
        # rectangular courses to one height so no duplicate coplanar seam is exposed.
        count=math.ceil((Y-y)/(.30 if self.model.distant else .14))
        pitch=(Y-y)/count
        rows=[]
        for i in range(count):
            lo=y+pitch*i
            hi=y+pitch*(i+1)
            holes=[]
            for cx,cy,rx,ry,p in self.holes:
                nearest=max(0,lo-cy,cy-hi)/ry
                if nearest>=1: continue
                dx=rx if p==0 else rx*(1-nearest**p)**(1/p)
                holes.append((max(x,cx-dx), min(X,cx+dx)))
            start=x
            intervals=[]
            for a,b in sorted(holes)+[(X,X)]:
                if a>start+.001: intervals.append((round(start,4),round(a,4)))
                start=max(start,b)
            rows.append(intervals)
        # Combine contiguous equal-width courses and suppress fully buried edges.
        active={}
        for i,row in enumerate(rows+[[]]):
            for span,first in list(active.items()):
                if span in row: continue
                left,right=span
                sides=['north','south']
                if left>x+.001: sides.append('west')
                if right<X-.001: sides.append('east')
                for j,side in ((first-1,'down'),(i,'up')):
                    if 0<=j<count and not any(a<=left and b>=right for a,b in rows[j]):
                        sides.append(side)
                self.model.box('perforated structural baffle',
                    (left,y+first*pitch,self.front,right,y+i*pitch,self.back),'baffle',sides)
                del active[span]
            for span in row: active.setdefault(span,i)

def annulus(m, name, cx, cy, outer, inner, front, back, mat, sectors=32):
    ribbon(m,name,(cx,cy,front),outer,inner,0,0,sectors,mat,back-front,('up','down','south'),False)

def woofer_mount(m, board, cx, cy, r, z, cap_r, root):
    n=12 if m.distant else 24
    board.opening(cx,cy,1.82*r,1.82*r,2)
    def ring(name,outer,inner,front,back,mat):
        annulus(m,name,cx,cy,circle(outer*r),circle(inner*r),front,back,mat,(2*n if name in ('LF cast mounting flange','LF compressed gasket') else n))
    # The moving surround ends on the flange. The flange bears on a compressed
    # gasket outside the baffle hole. The threaded end passes through a rear insert.
    ring('LF cast mounting flange',.982,.892,z+.115,board.front-.06,'edge')
    ring('LF compressed gasket',.978,.898,board.front-.075,board.front+.045,'rubber')
    ring('LF basket rim',.965,.885,board.back-.07,board.back+.19,'metal')
    front=board.back+.12
    rear=z+5.06
    coil=cap_r*.975
    motor_radius=max(.36,coil+.12)
    strut_foot=max(.322,coil+.065)
    for i in range(8):
        a=math.tau*(i+.5)/8
        dx,dy=math.cos(a),math.sin(a)
        ox,oy=cx+.943*r*dx,cy+.943*r*dy
        m.box('LF threaded rear insert',(ox-r*.038,oy-r*.038,board.back-.18,
              ox+r*.038,oy+r*.038,board.back+.23),'pin')
        # Each strut has its own solid top land and is continuous to the motor plate.
        dr=(.943-strut_foot)*r
        length=math.hypot(dr,rear-front)
        mid=.5*(.943+strut_foot)*r
        piece(m,'LF cast basket strut',(cx+mid*dx,cy+mid*dy,(front+rear)/2),
              (dy,-dx,0),(dx*dr/length,dy*dr/length,(front-rear)/length),
              r*.099,length+.16,.22,'metal',('north','south','west','east','up','down'))
    ring('LF hollow pole piece',coil-.042,.084,rear-.09,rear+1.56,'edge')
    ring('LF front motor plate',motor_radius+.028,coil+.018,rear-.11,rear+.38,'pin')
    ring('LF ferrite motor',motor_radius,coil+.020,rear+.35,rear+1.51,'bolt')
    ring('LF rear motor plate',motor_radius+.018,.085,rear+1.48,rear+1.76,'edge')
    # The spider joins the moving coil former to the stationary basket shelf.
    spider=z+4.04
    shelf=.943-(.943-strut_foot)*(spider-front)/(rear-front)
    ring('LF spider shelf',shelf+.045,shelf-.045,spider-.10,spider+.11,'metal')
    ring('LF neck adhesive land',cap_r+.012,coil-.024,z+root-.105,z+root+.085,'bond')
    ring('LF coil former',coil,coil-.028,z+root-.14,rear+.12,'bond')
    # The annular pole-piece opening leaves the former free to move in the motor.
    radii=[shelf, shelf*.80+coil*.20, shelf*.59+coil*.41, shelf*.38+coil*.62, coil]
    for i,(a,b) in enumerate(zip(radii,radii[1:])):
        ribbon(m,'LF spider suspension',(cx,cy,spider),circle(a*r),circle(b*r),
               .09*(i%2),.09*((i+1)%2),n,'bond',.06,('up','down','south'))

def horn_mount(m,board,cx,cy,w,h,z,d):
    board.opening(cx,cy,w*.987,h*.987,4.6)
    outside=rounded_contour(w*1.043,h*1.055,4.6)
    inside=rounded_contour(w*.952,h*.952,4.6)
    n=20 if m.distant else 48
    annulus(m,'HF load flange',cx,cy,outside,inside,z+.02,board.front-.05,'edge',n)
    annulus(m,'HF sealing gasket',cx,cy,outside,inside,board.front-.07,board.front+.04,'rubber',n)
    for x in (cx-w*.456,cx+w*.456):
        for y in (cy-h*.418,cy+h*.418):
            m.box('HF fastening ear',(x-.23,y-.21,z+.015,x+.23,y+.21,board.front+.035),'edge')
            m.box('HF rear insert',(x-.16,y-.16,board.back-.14,x+.16,y+.16,board.back+.13),'pin')
    # The throat itself carries the compression assembly. Its first mating
    # surface overlaps the last flare and the carrier for the front dome.
    def ring(name,outer,inner,front,back,mat):
        annulus(m,name,cx,cy,circle(outer*d),circle(inner*d),z+front,z+back,mat,12 if m.distant else 24)
    ring('HF throat coupling',.54,.32,2.66,3.18,'metal')
    ring('HF compression chamber',.73,.22,3.14,3.74,'edge')
    ring('HF magnet yoke',.90,.15,3.70,4.43,'bolt')
    ring('HF rear cap',.86,.08,4.39,4.66,'metal')
