import sys, json, numpy as np
pre = sys.argv[1]; T = json.load(open(pre + '.track.json')); h = np.roll(np.load(pre + '.height.npy'), -int(open(pre + '.s0').read()))
assert len(h) == len(T['centre']); T['height'] = [round(float(v), 3) for v in h]; json.dump(T, open(pre + '.track.json', 'w')); print('height added:', len(h), 'points, range', round(float(np.ptp(h)), 2), 'm')
