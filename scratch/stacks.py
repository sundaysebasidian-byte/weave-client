import re, sys, collections
groups = collections.Counter(); counts = collections.Counter(); sample = {}
for line in open(sys.argv[1], errors='replace'):
    m = re.match(r'\s*(\d+) calls? for (\d+) bytes: (.*)', line)
    if not m: continue
    n, size, frames = int(m[1]), int(m[2]), [f.strip() for f in m[3].split(' | ')]
    names = [re.sub(r'\s*\(in ([^)]*)\).*', r' @\1', re.sub(r'0x[0-9a-f]+', '', f)) for f in frames]
    # Attribute each allocation to the last app frame, and to the deepest few interesting frames.
    app = [x for x in names if x.endswith('@WeaveMac') and 'WeaveMac_main' not in x]
    key = app[-1] if app else 'no app frame'
    groups['APP ' + key] += size; counts['APP ' + key] += n
    libs = []
    for x in names:
        lib = x.rsplit('@', 1)[-1]
        if not libs or libs[-1] != lib: libs.append(lib)
    groups['LIB ' + libs[-2 if libs[-1].startswith('libsystem') and len(libs) > 1 else -1]] += size
    tail = ' < '.join(reversed(names[-9:]))
    groups['TAIL ' + tail] += size; counts['TAIL ' + tail] += n
for kind, top in (('LIB', 30), ('APP', 45), ('TAIL', 60)):
    print('====', kind)
    for k, v in [x for x in groups.most_common() if x[0].startswith(kind + ' ')][:top]:
        print(f'{v/1024:9.0f}K {counts[k]:7d} {k[len(kind)+1:][:620]}')
