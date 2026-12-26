"""Validate only newly generated geometry, its selectors, budgets and physical openings."""
from geometry import ASSETS
from check_mounts import check_mounts
import itertools, json, math, re

def corners(e):
    local=itertools.product(*zip(e['from'],e['to']))
    if 'frame' not in e: return list(local)
    at,x,y=e['frame']
    assert abs(sum(a*b for a,b in zip(x,y))) < 1e-5
    assert abs(math.hypot(*x)-1) < 1e-5 and abs(math.hypot(*y)-1) < 1e-5
    z=(x[1]*y[2]-x[2]*y[1],x[2]*y[0]-x[0]*y[2],x[0]*y[1]-x[1]*y[0])
    return [tuple(at[j]+a*x[j]+b*y[j]+c*z[j] for j in range(3)) for a,b,c in local]

def check_cloth(name,mesh):
    beds=[[e for e in mesh if e['name']=='cloth '+family] for family in ('warp','weft')]
    for bed in beds:
        assert len(bed)>=55
        normal=bed[0]['frame'][2]
        pos=sorted(sum(a*b for a,b in zip(e['frame'][0],normal)) for e in bed)
        wire=bed[0]['to'][1]-bed[0]['from'][1]
        for a,b in zip(pos,pos[1:]):
            assert .17<b-a<.31 and .014<=wire<=.0181
            assert (1-wire/(b-a))**2>.80
    lip=[e for e in mesh if e['name'].startswith('grille retaining lip')]
    xmin=min(e['from'][0] for e in lip); xmax=max(e['to'][0] for e in lip)
    ymin=min(e['from'][1] for e in lip); ymax=max(e['to'][1] for e in lip)
    for e in beds[0]+beds[1]:
        assert all(xmin<=x<=xmax and ymin<=y<=ymax for x,y,z in corners(e))
    back=max(v[2] for bed in beds for e in bed for v in corners(e))
    units=[e for e in mesh if e['name'].startswith(('diaphragm','waveguide','dust dome','HF dome'))]
    assert min(v[2] for e in units for v in corners(e))-back>.7
    patterns={'diaphragm','dust dome'} if 'tweeter' not in name else set()
    if 'subwoofer' not in name: patterns.update(('waveguide','HF dome'))
    for pattern in patterns:
        parts=[e for e in units if e['name'].startswith(pattern)]
        assert len({round(e['frame'][0][2],3) for e in parts})>=5
    plates=[e for e in mesh if 'frame' not in e and e['from'][2]<back+.7]
    assert not any(e['to'][0]-e['from'][0]>(xmax-xmin)*.65 and
                   e['to'][1]-e['from'][1]>(ymax-ymin)*.65 for e in plates)
    assert sum(e['name']=='slotted head' for e in mesh)=={
        'surround_speaker':24,'subwoofer':32,'line_array_speaker':40,'tweeter':8}[name.split('/')[-1]]

SPEAKERS = ('surround_speaker','subwoofer','line_array_speaker','tweeter')

def is_speaker(name):
    return name.split('/')[-1] in SPEAKERS

def outward(face, axis):
    # A FIELD north face uses -cross(frame.x, frame.y). An inverted lathe can
    # pass the bounding-box test while showing only the inside of its shell.
    assert 'north' in face['faces']
    _,x,y=face['frame']
    n=(y[1]*x[2]-y[2]*x[1], y[2]*x[0]-y[0]*x[2], y[0]*x[1]-y[1]*x[0])
    return sum(a*b for a,b in zip(n,axis))

def check_input(name, mesh):
    from microphones import DEVICES
    device=name.split('/')[-1]
    if device not in DEVICES: return
    names=[e['name'] for e in mesh]
    far=name.startswith('far/')
    for el in mesh:
        for x,y,z in corners(el):
            assert 0<x<16 and 0<z<16 and 0<=y<=(25.2 if device=='mic_stand' else 16),el['name']
    if device in DEVICES[:2]:
        assert names.count('micro basket braid') >= (210 if far else 1300)
        assert 'mute index' in names and 'charge contact' in names
        angle=math.radians(22)
        axis=(0,math.sin(angle),-math.cos(angle)) if device=='mic_stand' else (0,1,0)
        assert outward(mesh[names.index('transmitter body')],axis)<-.999
        assert outward(next(e for e in reversed(mesh) if e['name']=='micro crown'),axis)>.999
        if device=='mic_stand':
            assert 'weighted plinth' in names and 'telescopic column' in names and 'cradle' in names
    else:
        assert names.count('XLR flange')==4 and 'micro XLR contact' in names
        if device=='mic_receiver':
            assert names.count('wireless glass')==4 and 'micro antenna' in names
            assert outward(mesh[names.index('micro encoder')],(0,0,-1))>.999
            assert outward(next(e for e in reversed(mesh) if e['name']=='micro antenna'),(0,1,0))>.96
        else:
            assert names.count('runner slot')==5 and names.count('mute key')==5
            normal=(0,math.cos(.119),-math.sin(.119))
            for part in ('micro line jack','micro encoder'):
                assert outward(mesh[names.index(part)],normal)>.999
    if far:
        from itertools import groupby
        def runs(parts):
            return [(kind,sum(len(e['faces']) for e in run)) for kind,run in
                    groupby(parts,lambda e:e['name'].startswith('micro '))]
        fine=runs(json.loads((ASSETS/'field_meshes'/(name[4:]+'.json')).read_bytes()))
        coarse=runs(mesh)
        assert [p for p,n in fine]==[p for p,n in coarse]
        mid=sum((b if x else a) for (x,a),(_,b) in zip(fine,coarse))
        assert sum(n for _,n in coarse)<mid<sum(n for _,n in fine),(name,mid)

def check(name, cap, speaker=False):
    mesh=json.loads((ASSETS/'field_meshes'/f'{name}.json').read_text(encoding='utf-8'))
    model=json.loads((ASSETS/'models'/f'{name.removeprefix("far/")}.json').read_text(encoding='utf-8'))
    assert set(model['textures'])=={'particle'} and not model.get('elements')
    for e in mesh:
        assert all(a<b for a,b in zip(e['from'],e['to'])),e['name']
        assert all(-16<=n<=32 for pt in corners(e) for n in pt),e['name']
        assert re.fullmatch('[a-f0-9]{6}',e['rgb']) and e['faces']
        assert len(set(e['faces']))==len(e['faces'])
        assert set(e['faces'])<=set('north south east west up down'.split())
    assert len(model['display'])==7
    count=sum(len(e['faces']) for e in mesh)
    assert count<=cap
    if name.endswith('/stage_lamp'):
        # Verify complete assemblies, a curved optical surface, and containment inside the cell.
        names=[e['name'] for e in mesh]
        for part in ('fan guard wire','service hatch','address segment','contact','cast louvre','slotted head'):
            assert part in names,part
        assert sum(n.startswith('tilt clutch ') for n in names)>=300
        assert 'recessed baffle' in names and 'grille blade' in names
        # Both LODs must place all nine optical centres under StageBeam's emitters.
        cells = {(i,j):set() for i in (-1,0,1) for j in (-1,0,1)}
        tilt = math.radians(23)
        for e in mesh:
            if e['name'] != 'optical crown': continue
            (x,y,z),_,normal = e['frame']
            u = x-8
            v = (y-7.2)*math.cos(tilt)-(z-8)*math.sin(tilt)
            depth = -(y-7.2)*math.sin(tilt)-(z-8)*math.cos(tilt)
            i,j = round(u/2.75),round(v/2.75)
            assert math.hypot(u-i*2.75,v-j*2.75) < 1 and 5 < depth < 5.40
            cells[i,j].add(tuple(normal))
        assert min(map(len,cells.values())) >= (80 if name.startswith('far/') else 400)
        assert all(0<=v<=16 for e in mesh for pt in corners(e) for v in pt)
    check_input(name,mesh)
    if speaker:
        check_cloth(name,mesh)
        check_mounts(name,mesh)
    print(name,len(mesh),count)

def references():
    """Compare the public Java IDs, state routes and all special item bindings."""
    from geometry import ROOT
    src=ROOT/'src/main/java/com/example/block'
    block_ids=set(re.findall(r'= (?:register|hardware)\(\s*"([a-z_]+)"',(src/'ModBlocks.java').read_text(encoding='utf-8')))
    item_ids=set(re.findall(r'Registry\.register\(Registries\.ITEM,\s*Identifier\.of\("miningqwq",\s*"([a-z_]+)"\)',
                            (src/'ModItems.java').read_text(encoding='utf-8')))
    states={p.stem:p for p in (ASSETS/'blockstates').glob('*.json')}
    items={p.stem:p for p in (ASSETS/'items').glob('*.json')}
    assert block_ids==set(states) and item_ids==set(items),(block_ids,item_ids)
    meshes={p.relative_to(ASSETS/'field_meshes').as_posix()[:-5] for p in (ASSETS/'field_meshes').rglob('*.json')}
    distant={name for name in meshes if name.startswith('far/')}
    from microphones import DEVICES
    assert distant=={'far/block/'+id for id in (*SPEAKERS,'stage_lamp',*DEVICES)}
    meshes-=distant
    used=set()
    for id,path in states.items():
        state=json.loads(path.read_bytes())
        if id=='stage_lamp':
            for i,facing in enumerate(('north','east','south','west')):
                for lit in ('false','true'):
                    ref=state['variants'][f'facing={facing},lit={lit}']
                    assert ref==dict(model='miningqwq:block/stage_lamp',y=i*90)
                    used.add('block/stage_lamp')
            continue
        if id=='scaffold':
            refs=[part['apply'] for part in state['multipart']]
            assert len(refs)==22
        else:
            variants=state['variants']
            assert len(variants)==(28 if id=='line_array_speaker' else 4)
            refs=list(variants.values())
        for ref in refs:
            mesh=ref['model'].split(':')[1]
            assert mesh in meshes
            used.add(mesh)
    for path in items.values():
        selector=json.loads(path.read_bytes())['model']
        assert selector['type']=='minecraft:special' and selector['model']['type']=='miningqwq:field'
        mesh=selector['model']['mesh']
        assert mesh in meshes and (ASSETS/'models'/(selector['base'].split(':')[1]+'.json')).is_file()
        used.add(mesh)
    assert used==meshes
    aliases={}
    for p in (ASSETS/'models').rglob('*.json'):
        id=p.relative_to(ASSETS/'models').as_posix()[:-5]
        if id in meshes: continue
        obj=json.loads(p.read_bytes())
        assert set(obj)=={'parent'} and obj['parent'].split(':')[1] in meshes
        aliases[id]=obj['parent']
    assert len(aliases)==5
    print(f'{len(block_ids)} block IDs, {len(item_ids)} item IDs, {len(meshes)} meshes, {len(aliases)} aliases')

if __name__=='__main__':
    from build import designs, distant_designs
    for model,_,_,budget,speaker in designs():
        check(model.name,budget,speaker)
    for model,budget in distant_designs():
        check("far/"+model.name,budget,is_speaker(model.name))
    references()
