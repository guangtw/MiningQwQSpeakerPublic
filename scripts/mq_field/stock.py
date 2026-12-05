"""Oriented cuboid stock and curved assemblies fabricated from tangent strips."""
import math

def piece(m, name, origin, x_axis, y_axis, width, height, depth, material, faces):
    # The origin is on the front face. The right-handed third axis points into the part.
    m.box(name,(-width/2,-height/2,0,width/2,height/2,depth), material, faces)
    m.elements[-1]['frame'] = [[round(v,7) for v in row] for row in (origin,x_axis,y_axis)]

def ribbon(m,name,origin,outer,inner,depth1,depth2,count,material,thickness=.09,edges=(),tangent_ends=True):
    """Lay tangent cuboids between two convex contours at their actual 3-D slope."""
    cx,cy,z=origin
    for i in range(count):
        a,b=math.tau*i/count,math.tau*(i+1)/count
        po,qo=outer(a),outer(b)
        pi,qi=inner(a),inner(b)
        tx,ty=po[0]-qo[0]+pi[0]-qi[0],po[1]-qo[1]+pi[1]-qi[1]
        length=math.hypot(tx,ty)
        tx,ty=tx/length,ty/length
        nx,ny=-ty,tx
        # The normal points out radially. Project endpoints onto the tangent and
        # cover the sector with one rectangular strip on the sloping membrane.
        u=[px*tx+py*ty for px,py in (po,qo,pi,qi)]
        v1=((po[0]+qo[0])*nx+(po[1]+qo[1])*ny)/2
        v2=((pi[0]+qi[0])*nx+(pi[1]+qi[1])*ny)/2
        dv=v1-v2;dz=depth1-depth2
        slope=math.hypot(dv,dz)
        u0=(min(u)+max(u))/2; v0=(v1+v2)/2
        at=(cx+u0*tx+v0*nx,cy+u0*ty+v0*ny,z+(depth1+depth2)/2)
        piece(m,name,at,(tx,ty,0),(nx*dv/slope,ny*dv/slope,dz/slope),
              max(u)-min(u),slope+.006,thickness,material,(('north','west','east') if tangent_ends else ('north',))+edges)

def circle(radius):
    return lambda a: (radius*math.cos(a),radius*math.sin(a))

def rounded_contour(w,h,power):
    def point(a):
        x,y=math.cos(a),math.sin(a)
        # Use polar angle on a normalized superellipse; no singular corner samples.
        scale=(abs(x)**power+abs(y)**power)**(-1/power)
        return x*w*scale/2,y*h*scale/2
    return point
