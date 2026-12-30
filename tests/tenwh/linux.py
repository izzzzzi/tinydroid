"""One-off comparison for a draft PR. Only the Linux window job runs this, after its normal tests."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import tempfile

root=Path.cwd()
here=root/'tests/tenwh'
tmp=Path(tempfile.mkdtemp(prefix='tenwh-',dir=os.environ['RUNNER_TEMP']))
versions=dict(row.split() for row in (here/'versions').read_text().splitlines())
assert list(versions)==list('01234567')
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('GITHUB_REPOSITORY')=='izzzzzi/tinydroid'
def out(*a): print(*a,flush=True)
def run(*a,**kw): return sp.run(a,check=True,**kw)
def record(kind,*args):
    out('WH-RESULT',json.dumps([kind,*args],separators=(',',':')))
def sha(path): return hashlib.sha256(path.read_bytes()).hexdigest()
bad=[]
bins,images,net={},{},{}
run('rustc','--version')
run('uname','-sm')
run('git','fetch','--no-tags','--depth=1','origin',*versions.values())
versions['all']=sp.check_output(['git','rev-parse','HEAD'],text=True).strip()
# Build each Rust revision with the same profile. Java-only patches use the baseline binary.
for v in ('0','4','6','7','1','3','2','5','all'):
    commit=versions[v]
    out('Build',v,commit)
    tree=tmp/('src-'+v)
    tree.mkdir()
    run('git','archive','--output',tmp/'source.tar',commit)
    run('tar','xf',tmp/'source.tar','-C',tree)
    if v in ('0','2','5','all'):
        sys=tmp/('image-'+v)
        run('cp','-a',root/'image',sys)
        (tree/'target').mkdir(exist_ok=True)
        run('bash','java/build.sh',cwd=tree)
        run('python3','tools/arrange.py','target/tinydroid.dex',cwd=tree)
        shutil.copyfile(tree/'target/tinydroid.dex',sys/'system/framework/tinydroid.dex')
        images[v]=sys
    else: images[v]=images['0']
    if v in ('2','5'):
        bins[v]=bins['0']
    else:
        env=dict(os.environ,CARGO_TARGET_DIR=str(tmp/'build'))
        for f in ('core/src/gfx/breaks.rs','core/src/fw/res.rs','host/src/net.rs'): (tree/f).touch()
        run('cargo','build','--locked','--profile','quick','-p','tinydroid',cwd=tree,env=env)
        bins[v]=tmp/('bin-'+v)
        shutil.copy2(tmp/'build/quick/tinydroid',bins[v])
        if v in ('0','4','6','7','all'):
            # These additions affect only a separate test binary in the temporary archive.
            shutil.copyfile(here/'net.rs',tree/'host/src/tenwh.rs')
            with (tree/'host/src/main.rs').open('a') as f: print('\n#[cfg(test)] mod tenwh;',file=f)
            j=run('cargo','test','--locked','--profile','quick','-p','tinydroid','--no-run','--message-format=json',env=env,cwd=tree,stdout=sp.PIPE,text=True)
            test,=[x['executable'] for x in map(json.loads,j.stdout.splitlines()) if x.get('executable') and x.get('profile',{}).get('test') and x['target']['name']=='tinydroid']
            net[v]=tmp/('net-'+v)
            shutil.copy2(test,net[v])
    record('build',v,commit,sha(bins[v]),sha(images[v]/'system/framework/tinydroid.dex'))
assert len(set(map(sha,set(bins.values()))))==7
assert len({sha(s/'system/framework/tinydroid.dex') for s in images.values()})==4
for app in ('probe','people'):
    run('bash','tests/apk.sh',here/app,tmp/(app+'.apk'))
feed=root/'target/feed/feed.apk'
feed.parent.mkdir(exist_ok=True)
run('bash','tests/apk.sh','tests/feed',feed)
cpu=min(os.sched_getaffinity(0))
record('runner',len(os.sched_getaffinity(0)),cpu)
def device(v,app,rep,small=False):
    key=[v,app,rep,small]
    with tempfile.TemporaryDirectory(dir=tmp) as d:
        if app=='people':
            # Seed just the debug app's empty profile as in tests/services.sh.
            grants=Path(d)/'data/system/grants'
            grants.mkdir(parents=True)
            (grants/'id.tenwh.photos').write_text('android.permission.READ_CONTACTS\nandroid.permission.WRITE_CONTACTS\n')
        args=[bins[v],tmp/(app+'.apk'),'--sys',images[v],'--data',d,'--no-adb','--log','4','--locale','en-US','--script','suite 120000; mem']
        if small: args=['taskset','-c',str(cpu)]+args+['--budget','20']
        p=sp.run(['timeout','135',*args],stdout=sp.PIPE,stderr=sp.STDOUT,text=True,errors='replace')
        rows=[s.split('WHBENCH: WHBENCH ',1)[1] for s in p.stdout.splitlines() if 'WHBENCH: WHBENCH ' in s]
        for s in rows: record('app',*key,s)
        if p.returncode or 'FINISHED' not in rows or any(s.startswith('FAILED') for s in rows):
            bad.append(key)
            out('Failed app',key,p.returncode)
            for s in p.stdout.splitlines():
                if any(x in s for x in ('demo.check','id.tenwh','WHBENCH','Error','Exception','Crash','panicked','FATAL')): out(s[:240])
def network(v,rep):
    p=sp.run(['timeout','120',net[v],'--exact','tenwh::measure','--nocapture'],stdout=sp.PIPE,stderr=sp.STDOUT,text=True)
    rows=[s.split()[1:] for s in p.stdout.splitlines() if s.startswith('WHNET ')]
    if p.returncode or len(rows)!=19*7 or '1 passed' not in p.stdout:
        bad.append(['network',v,rep])
        out(p.stdout[-750:])
    for name,i,n,t,w in rows: record('net',v,rep,name,int(i),int(n),int(t),int(w))
def memory(v,rep,app):
    folder=tmp/f'mem-{v}-{rep}-{app}'
    args=['python3','tests/perf/memory.py','-b',bins[v],'-s',images[v],'-o',folder,'--more=--no-adb','-u','9','-r','6',app]
    if app=='feed-feed': args+=['-g','feed']
    p=sp.run(args,stdout=sp.PIPE,text=True)
    row,=json.loads((folder/'results.json').read_text())
    record('mem',v,rep,{k:x for k,x in row.items() if k!='parts'})
    if p.returncode or row.get('exit')!=0 or row.get('crash') or row.get('rss',0)<=0 or not row.get('first'):
        bad.append(['memory',v,rep,app])
        out(p.stdout[:520])
for rep in (1,2):
    def order(seq): return seq if rep==1 else reversed(seq)
    for v in order(['0','1','3','5','all']): device(v,'probe',rep)
    for v in order(['0','2','all']): device(v,'people',rep)
    for v in order(['0','all']):
        for app in ('probe','people'): device(v,app,rep,True)
    for v in order(['0','4','6','7','all']): network(v,rep)
    for v in order(list(versions)):
        for app in ('home','feed-feed'): memory(v,rep,app)
# Exercise the stock startup measurements without running the app or the script as root.
# Only the kernel cache flush needs the runner's sudo, before the clock starts.
apps=Path.home()/'apps/tenwh'
apps.mkdir(parents=True,exist_ok=True)
shutil.copy2(feed,apps/'feed.apk')
script=(root/'tests/perf/startup.py').read_text()
flush="""open('/proc/sys/vm/drop_caches', 'w').write('3')"""
assert script.count(flush)==1
(tmp/'startup.py').write_text(script.replace(flush,"subprocess.run(['sudo','-n','tee','/proc/sys/vm/drop_caches'],input=b'3',stdout=subprocess.DEVNULL,check=True)"))
run('python3',tmp/'startup.py',f"base={bins['0']},{images['0']}",f"all={bins['all']},{images['all']}",'-n','3','-w','26','-o',tmp/'start','-g','tenwh')
files=sorted((tmp/'start').glob('feed.*.json'))
assert len(files)==6
for f in files:
    rows=json.loads(f.read_text())
    record('start',f.name,rows)
    if len(rows)!=3 or any(x['bad'] or x.get('first',0)<=0 for x in rows): bad.append(f.name)
# Compile the production profile separately. Never start or publish it.
run('cargo','build','--release','--locked','-p','tinydroid','--no-default-features',env=dict(os.environ,CARGO_TARGET_DIR=str(tmp/'release')))
out('Failures',bad)
assert not bad
