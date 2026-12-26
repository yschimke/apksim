"""python3 run.py show | go BACKUPDIR [ok|no]   (ok: the Choreographer test passed on the emulator)"""
import json,os,subprocess,sys
D=json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'texts.json'))); R='repos/aglose/apksim/pulls'
def api(path,method='GET',data=None):
    p=subprocess.run(['gh','api','-X',method,path]+(['--input','-'] if data else []),input=json.dumps(data) if data else None,capture_output=True,text=True)
    if p.returncode: sys.exit(path+': '+p.stdout+p.stderr)
    return json.loads(p.stdout)
def put(body,sec):
    """Before "Checked locally"; in place of the section an earlier run put there."""
    h='**Checked locally**'; assert body.count(h)==1, 'no single "Checked locally"'
    head,tail=body.split(h)
    for m in ('\n**Beside ','\n**Screenshot'):
        if m in head: head=head[:head.index(m)+1]
    return head.rstrip()+'\n\n'+sec+'\n\n'+h+tail
go=sys.argv[1]=='go'; S=dict(D['sections'])
if go: S['1441']=D['choreo'][sys.argv[3]]; os.makedirs(sys.argv[2],exist_ok=True)
for n,sec in sorted(S.items()):
    old=(api(f'{R}/{n}')['body'] or '').replace('\r\n','\n'); new=put(old,sec)
    if n=='1441' and sys.argv[-1]=='ok': 
        a=', and the new tests were not run on an emulator'; assert new.count(a)==1; new=new.replace(a,'')
    assert 'claude' not in new.lower() and 'requested by' not in new.lower()
    print(n,len(old),'->',len(new),'starts:',new[:40].replace('\n',' '))
    if go:
        open(f'{sys.argv[2]}/{n}.before.md','w').write(old); api(f'{R}/{n}','PATCH',{'body':new})
        assert api(f'{R}/{n}')['body'].replace('\r\n','\n').strip()==new.strip(); print('  read back')
if go:
    have=[p for p in api(f'{R}?head=yschimke:wear-debug-surface-1052&state=all')]
    p=have[0] if have else api(R,'POST',{'title':D['title'],'head':'yschimke:wear-debug-surface-1052','base':'main','body':D['debug'].replace('@LINK@','the one on top'),'draft':False})
    n=p['number']; assert p['head']['sha']==D['sha'],p['head']['sha']
    body=D['debug'].replace('@LINK@',f"[{D['sha'][:8]}](https://github.com/aglose/apksim/pull/{n}/commits/{D['sha']})")
    api(f'{R}/{n}','PATCH',{'body':body}); print('debug PR',n,api(f'{R}/{n}')['body'].strip()==body.strip(),p['html_url'])
