import gzip, hashlib, pathlib, re, subprocess, tempfile, urllib.request, shutil
base='https://packages.termux.dev/apt/termux-main/'
def fetch(url):
    with urllib.request.urlopen(url, timeout=90) as r: return r.read()
index=gzip.decompress(fetch(base+'dists/stable/main/binary-aarch64/Packages.gz')).decode()
packages={}
for stanza in index.split('\n\n'):
    f=dict(line.split(': ',1) for line in stanza.splitlines() if ': ' in line and not line.startswith(' '))
    if f.get('Architecture') in ('aarch64','all'): packages[f['Package']]=f
out=pathlib.Path('app/src/main/jniLibs/arm64-v8a'); out.mkdir(parents=True,exist_ok=True)
report=pathlib.Path('native-tool-report'); report.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory() as tmp:
    root=pathlib.Path(tmp); seen=set()
    def install(name):
        if name in seen: return
        seen.add(name); f=packages[name]; data=fetch(base+f['Filename'].removeprefix('./'))
        if hashlib.sha256(data).hexdigest()!=f['SHA256']: raise RuntimeError(name+' checksum mismatch')
        deb=root/'package.deb'; deb.write_bytes(data); subprocess.run(['dpkg-deb','-x',str(deb),str(root/'tree')],check=True)
        for dep in f.get('Depends','').split(','):
            choices=[re.split(r'[ (]',x.strip())[0] for x in dep.split('|')]
            match=next((x for x in choices if x in packages),None)
            if match: install(match)
    install('android-tools')
    prefix=root/'tree/data/data/com.termux/files/usr'
    queue=[]
    for tool in ('adb','fastboot'):
        dest=out/f'lib{tool}.so'; shutil.copyfile(prefix/'bin'/tool,dest); dest.chmod(0o755); queue.append(dest)
    system={'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libz.so','libstdc++.so','libatomic.so','libgcc.so','libEGL.so','libGLESv2.so'}
    done=set(); names={}; edges={}
    def normalized(name):
        if not re.fullmatch(r"lib[A-Za-z0-9_+.-]+\.so(?:\.[A-Za-z0-9_.-]+)?",name): raise RuntimeError("Invalid library name: "+name)
        return re.sub(r"\.so(?:\..+)?$", ".so", name)
    while queue:
        p=queue.pop()
        if p.name in done: continue
        done.add(p.name)
        assert 'AArch64' in subprocess.check_output(['readelf','-h',str(p)],text=True)
        dynamic=subprocess.check_output(['readelf','-d',str(p)],text=True); (report/(p.name+'.txt')).write_text(dynamic)
        edges[p.name]=[]
        for lib in re.findall(r'\(NEEDED\).*?\[(.*?)\]',dynamic):
            if lib in system: continue
            name=normalized(lib)
            edges[p.name].append((lib,name))
            if name in names and names[name]!=lib:
                if (prefix/'lib'/names[name]).resolve()!=(prefix/'lib'/lib).resolve(): raise RuntimeError('Library name collision: '+lib)
            if name in ('libadb.so','libfastboot.so'): raise RuntimeError('Tool name collision: '+lib)
            if name in names: continue
            names[name]=lib
            src=prefix/'lib'/lib
            if not src.is_file(): raise RuntimeError('Missing dependency: '+lib)
            dest=out/name; shutil.copyfile(src,dest); queue.append(dest)
    for name, dependencies in edges.items():
        p=out/name
        if name in names: subprocess.run(['patchelf','--set-soname',name,str(p)],check=True)
        for old,new in dependencies:
            if old!=new: subprocess.run(['patchelf','--replace-needed',old,new,str(p)],check=True)
        subprocess.run(['patchelf','--remove-rpath',str(p)],check=True)
        dynamic=subprocess.check_output(['readelf','-d',str(p)],text=True)
        for lib in re.findall(r'\(NEEDED\).*?\[(.*?)\]',dynamic):
            if lib not in system and lib not in names: raise RuntimeError('Unresolved patched dependency: '+lib)
        (report/(name+'.patched.txt')).write_text(dynamic)
    (report/'packages.txt').write_text('\n'.join(sorted(seen)))

# Record final patched executable bytes in an asset carried by the signed APK.
manifest=pathlib.Path('app/src/main/assets/bundled-tools.sha256')
manifest.parent.mkdir(parents=True,exist_ok=True)
manifest.write_text(''.join(f'{tool} {hashlib.sha256((out / ("lib"+tool+".so")).read_bytes()).hexdigest()}\n' for tool in ('adb','fastboot')), encoding='ascii')
