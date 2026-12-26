"""North-facing model-space construction. Coordinates are sixteenths of a block."""
from materials import COLORS, GLYPHS
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'src/main/resources/assets/miningqwq'
FACES = ('north','south','west','east','down','up')
EXTERIOR = ('north','west','east','up','down')

class Model:
    def __init__(self, name, distant=False):
        self.name = name
        self.distant = distant
        self.elements = []


    def box(self, name, bounds, material, sides=FACES, rotation=None, front=None):
        x,y,z,X,Y,Z = [round(float(v), 4) for v in bounds]
        assert x<X and y<Y and z<Z, (name,bounds)
        assert material in COLORS
        el = {'name':name,'from':[x,y,z],'to':[X,Y,Z],'rgb':'%02x%02x%02x'%COLORS[material],'faces':list(sides)}
        if rotation:
            el['rotation'] = rotation
        self.elements.append(el)

    def save(self, size=16, center=8):
        scale = round(10.0 / size, 4)
        down = round((8-center)*scale, 3)
        display = {}
        for key,rot,frac,shift in (
                ('gui',[24,151,0],1,[0,down,0]), ('ground',[0,180,0],.62,[0,3+down,0]),
                ('fixed',[0,0,0],1.25,[0,down,0]),
                ('firstperson_righthand',[0,147,0],.50,[-1.45,5.45+down,-1.4]),
                ('firstperson_lefthand',[0,147,0],.50,[-1.45,5.45+down,-1.4]),
                ('thirdperson_righthand',[62,145,0],.64,[0,3+down,1]),
                ('thirdperson_lefthand',[62,145,0],.64,[0,3+down,1])):
            display[key] = dict(rotation=rot, translation=shift, scale=[round(scale*frac,4)]*3)
        data = dict(parent='minecraft:block/block',textures={'particle':'minecraft:block/deepslate'},display=display)
        path = ASSETS / 'models' / (self.name+'.json')
        path.write_text(json.dumps(data,indent=2)+'\n', encoding='utf-8')
        self.save_mesh(self.name)
        item = ASSETS / 'items' / (self.name.split('/')[-1]+'.json')
        if item.exists():
            definition={'model':{'type':'minecraft:special','base':'miningqwq:'+self.name,
                        'model':{'type':'miningqwq:field','mesh':self.name}}}
            item.write_text(json.dumps(definition,indent=2)+'\n',encoding='utf-8')

    def save_mesh(self, key):
        mesh = ASSETS / 'field_meshes' / (key + '.json')
        mesh.parent.mkdir(parents=True,exist_ok=True)
        data = '[\n'+',\n'.join(json.dumps(e) for e in self.elements)+'\n]\n'
        if not mesh.exists() or mesh.read_text(encoding='utf-8') != data:
            mesh.write_text(data,encoding='utf-8',newline='\n')

def rim(m, label, box, thickness, mat):
    x,y,z,X,Y,Z = box
    t=thickness
    for i,b in enumerate([(x,y,z,X,y+t,Z),(x,Y-t,z,X,Y,Z),
                          (x,y+t,z,x+t,Y-t,Z),(X-t,y+t,z,X,Y-t,Z)]):
        m.box(f'{label} {i+1}', b, mat)

def fastener(m,x,y,z,r,thread_end):
    # A recessed slot between the two lands sits above a narrower blackened shank.
    m.box('fastener shank',(x-r*.76,y-r*.76,z+.07,x+r*.76,y+r*.76,thread_end),'bolt')
    for lo,hi in [(-1,-.19),(.19,1)]:
        m.box('slotted head',(x-r*.72,y+lo*r,z,x+r*.72,y+hi*r,z+.09),'edge',EXTERIOR)
    for sign in (-1,1):
        a,b=(-1,-.72) if sign<0 else (.72,1)
        m.box('head shoulder',(x+a*r,y-r*.68,z+.018,x+b*r,y+r*.68,z+.09),'edge',EXTERIOR)

def label(m,x,y,z,width):
    pitch=width/32
    m.box('inset designation rail',(x,y,z,x+width,y+pitch*5.6,z+.13),'coat')
    for letter,char in enumerate('MQ/FIELD'):
        for j,row in enumerate(GLYPHS[char]):
            for i,bit in enumerate(row):
                if bit=='1':
                    # North is viewed looking south, so model +X reads toward the left.
                    u=x+width-(letter*4+i+1)*pitch
                    v=y+(4-j+.28)*pitch
                    m.box('raised designation',(u,v,z-.042,u+pitch,v+pitch,z),'ink',EXTERIOR)

def screw_row(m,xs,ys,z):
    for x in xs:
        for y in ys:
            m.box('blackened captive fastener',(x-.14,y-.14,z,x+.14,y+.14,z+.12),'bolt')
