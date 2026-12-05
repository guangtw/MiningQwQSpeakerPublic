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
    if speaker:
        check_cloth(name,mesh)
        check_mounts(name,mesh)
    print(name,len(mesh),count)

def references():
    """Compare the public Java IDs, state routes and all eight special item bindings."""
    from geometry import ROOT
    src=ROOT/'src/main/java/com/example/block'
    block_ids=set(re.findall(r'= register\(\s*"([a-z_]+)"',(src/'ModBlocks.java').read_text(encoding='utf-8')))
    item_ids=set(re.findall(r'Registry\.register\(Registries\.ITEM,\s*Identifier\.of\("miningqwq", "([a-z_]+)"\)',
                            (src/'ModItems.java').read_text(encoding='utf-8')))
    states={p.stem:p for p in (ASSETS/'blockstates').glob('*.json')}
    items={p.stem:p for p in (ASSETS/'items').glob('*.json')}
    assert block_ids==set(states) and item_ids==set(items),(block_ids,item_ids)
    meshes={p.relative_to(ASSETS/'field_meshes').as_posix()[:-5] for p in (ASSETS/'field_meshes').rglob('*.json')}
    distant={name for name in meshes if name.startswith('far/')}
    assert distant=={'far/block/'+id for id in ('surround_speaker','subwoofer','line_array_speaker','tweeter')}
    meshes-=distant
    assert len(meshes)==18
    used=set()
    for id,path in states.items():
        state=json.loads(path.read_bytes())
        if id=='scaffold':
            refs=[part['apply'] for part in state['multipart']]
            assert len(refs)==11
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
        check("far/"+model.name,budget,True)
    references()
