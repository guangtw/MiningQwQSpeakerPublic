"""Regenerate the complete model family. Python 3 standard library only."""
from geometry import ASSETS
from equipment import surround, console
from modules import bass, array, tweeter, screen, remote
from truss import vertical, horizontal, corner, hanger
from check import check, references, is_speaker
from microphones import handheld, stand, receiver, mixer, save_routes
from spot import spot
import json

def designs():
    yield surround(),29.1,14.55,19100,True
    yield console(),24.2,12.1,1400,False
    yield bass(),32,8,26900,True
    yield array(),32,8,29400,True
    yield tweeter(),14,6,6120,True
    yield screen(),16,8,400,False
    yield remote(),15,8,550,False
    for suffix in ('','_mid','_bot','_top'):
        yield vertical(suffix),16,8,400,False
    for shape in ('ns','ew'):
        yield horizontal(shape),16,8,400,False
    for shape in ('ne', 'nw', 'se', 'sw', 'nse', 'nsw', 'new', 'sew', 'nsew', 'joint_n', 'joint_s', 'joint_e', 'joint_w', 'joint_ns', 'joint_ew'):
        yield corner(shape),16,8,300,False
    yield spot(),16,8,24500,False
    yield hanger(),16,8,100,False
    yield handheld(),10.8,8,6500,False
    yield stand(),25.2,12.57,9600,False
    yield receiver(),16,5.1,4400,False
    yield mixer(),16,2,6200,False

def distant_designs():
    for factory,budget in [(surround,6580),(bass,8000),(array,9500),(tweeter,2840),(spot,6500),
                           (handheld,1100),(stand,2400),(receiver,2400),(mixer,2900)]:
        yield factory(distant=True),budget

def build():
    rows=[]
    for model,size,y,budget,speaker in designs():
        model.save(size,y)
        count=sum(len(el['faces']) for el in model.elements)
        check(model.name,budget,speaker)
        rows.append(f'| `{model.name}` | {len(model.elements)} | {count} | {budget} | 0 |')
    for model,budget in distant_designs():
        key='far/'+model.name
        model.save_mesh(key)
        count=sum(len(el['faces']) for el in model.elements)
        check(key,budget,is_speaker(key))
        rows.append(f'| `{key}` | {len(model.elements)} | {count} | {budget} | 0 |')
    save_routes()
    name='block/scaffold_vertical'
    for alias,target in [('item/scaffold',name),('block/scaffold_core',name),
                         *((f'block/scaffold_core_v_{end}',name+'_'+end) for end in ('bot','mid','top'))]:
        path=ASSETS/'models'/(alias+'.json')
        path.write_text(json.dumps({'parent':'miningqwq:'+target},indent=2)+'\n',encoding='utf-8')
    (ASSETS/'items/scaffold.json').write_text(json.dumps({'model':{'type':'minecraft:special',
        'base':'miningqwq:item/scaffold','model':{'type':'miningqwq:field','mesh':name}}},indent=2)+'\n',encoding='utf-8')
    references()
    from geometry import ROOT
    (ROOT/'docs/mq-field/counts.md').write_text('# 每件模型的静态几何预算\n\n'
        '| 模型 | 长方体 | 四边面 | 面数上限 | 表面纹理像素 |\n| --- | ---: | ---: | ---: | ---: |\n'
        +'\n'.join(rows)+'\n',encoding='utf-8',newline='\n')

if __name__=='__main__':
    build()
