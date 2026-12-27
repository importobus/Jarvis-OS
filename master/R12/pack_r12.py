from pathlib import Path
import base64, hashlib, json, subprocess, tempfile, stat
root=Path.cwd(); src=root/'build'; old=root/'JARVIS_OS_V3_R11_SOURCE_BUNDLE.txt'; dest=root/'JARVIS_OS_V3_R12_SOURCE_BUNDLE.txt'
def sha(b):return hashlib.sha256(b).hexdigest()
def canon(obj):return json.dumps(obj,ensure_ascii=True,sort_keys=True,separators=(',',':')).encode()
with tempfile.TemporaryDirectory() as td:
    baseline=Path(td)/'base'
    subprocess.run(['python3',str(old),str(baseline)],check=True)
    basepaths={p.relative_to(baseline).as_posix() for p in baseline.rglob('*') if p.is_file()}
    paths=basepaths|{p.relative_to(src).as_posix() for d in ['app/src','master/R12'] for p in (src/d).rglob('*') if p.is_file()}|{'R12_START_HERE.md'}
    protected=[p for p in sorted(basepaths) if '/ui/cp07/' in p or '/res/raw/cp07_' in p or p.endswith('/GeminiLiveClient.kt') or p.endswith('/JarvisDynamicIslandOverlay.kt') or p.endswith('/OrganismStateBus.kt') or p.endswith('/OrganismFrameGovernor.kt') or p.endswith('/OrganismHaptics.kt') or p.endswith('/OrganismThemeTokens.kt')]
    lines=[]
    for path in protected:
        a=sha((baseline/path).read_bytes());b=sha((src/path).read_bytes());assert a==b,path
        lines.append(f'{a}  {path}')
    (src/'master/R12/evidence/protected_sha256.txt').write_text('\n'.join(lines)+'\n')
    paths.add('master/R12/evidence/protected_sha256.txt')
    changed=[p for p in sorted(paths) if not (baseline/p).exists() or ((src/p).is_file() and (src/p).read_bytes()!=(baseline/p).read_bytes())]
    (src/'master/R12/evidence/changed_paths.txt').write_text('\n'.join(changed)+'\n')
    paths.add('master/R12/evidence/changed_paths.txt')
    headers=[];chunks=[]
    for path in sorted(paths):
        f=src/path
        if not f.is_file():f=baseline/path
        data=f.read_bytes()
        try:
            data.decode('utf8')
            if b'\x00' in data:raise UnicodeError()
            if b'\r' not in data:enc='utf8-lf';parts=data.split(b'\n')
            elif b'\r' not in data.replace(b'\r\n',b'') and b'\n' not in data.replace(b'\r\n',b''):enc='utf8-crlf';parts=data.split(b'\r\n')
            else:raise UnicodeError()
        except UnicodeError:
            enc='base64';encoded=base64.b64encode(data);parts=[encoded[i:i+76] for i in range(0,len(encoded),76)]
        h=dict(path=path,size=len(data),sha256=sha(data),mode=stat.S_IMODE(f.stat().st_mode),encoding=enc)
        headers.append(h);chunks.append(b'# FILE '+canon(h)+b'\n'+b''.join(b'#|'+l+b'\n' for l in parts)+b'# END FILE\n')
    head=old.read_bytes().split(b'\n# === JARVIS SOURCE DATA ===\n',1)[0].replace(b'R11',b'R12')+b'\n# === JARVIS SOURCE DATA ===\n'
    manifest=dict(files=len(headers),bytes=sum(h['size'] for h in headers),source_archive_sha256=sha(old.read_bytes()),manifest_sha256=sha(canon(headers)))
    dest.write_bytes(head+b'# MANIFEST '+canon(manifest)+b'\n'+b''.join(chunks))
    restored=Path(td)/'restored'
    subprocess.run(['python3',str(dest),str(restored)],check=True)
    subprocess.run(['python3',str(dest),'--verify',str(restored)],check=True)
    assert basepaths.issubset(paths)
    for h in headers:
        f=src/h['path'];f=f if f.is_file() else baseline/h['path']
        assert f.read_bytes()==(restored/h['path']).read_bytes(),h['path']
    assert dest.stat().st_size<10_000_000
    print('R12 manifest:',manifest,'protected files',len(protected),'bundle bytes',dest.stat().st_size)
