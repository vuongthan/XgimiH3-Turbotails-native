// Runs inside https://turbo-tails.vercel.app/ (evaluated by export_scenes.mjs through puppeteer).
// Walks the live three.js scene of the loaded track and serialises every static mesh into the
// ".ttscene" format read by SceneData.java. Karts, item boxes, coins, rockets, boost pads, sky,
// shader-based effects (water, waterfalls, foam) and unwanted props (planes, airship, dolphins) are skipped.
(async () => {
  const G = window.__G, T = G.THREE, scene = G.scene;
  const skip = new Set();
  const addTree = o => {
    if (!o) return;
    if (o.isObject3D) o.traverse(c => skip.add(c));
    else if (o.mesh && o.mesh.isObject3D) o.mesh.traverse(c => skip.add(c));
  };
  (G.karts || []).forEach(k => addTree(k.root));
  const it = G.items || {};
  (it.boxes || []).forEach(addTree); (it.rockets || []).forEach(addTree); (it.traps || []).forEach(addTree);
  (it.pads || []).forEach(addTree); addTree(it.coinMesh);
  const ex = G.extras || {};
  (ex.dolphins || []).forEach(addTree); addTree(ex.bigPlane); addTree(G.sky);
  const UNWANTED = /^(airship|plane|dolphin|jet|heli)/i;
  const rejected = o => {
    for (let p = o; p; p = p.parent) {
      if (!p.visible) return true;
      if (p.name && UNWANTED.test(p.name)) return true;
    }
    return false;
  };
  const srgb = v => { v = Math.max(0, Math.min(1, v)); return v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055; };
  const hexRGB = h => [parseInt(h.slice(0, 2), 16) / 255, parseInt(h.slice(2, 4), 16) / 255, parseInt(h.slice(4, 6), 16) / 255];
  const texs = [], texIdx = new Map(), mats = [], matIdx = new Map(), geoms = [], geomIdx = new Map(), draws = new Map();

  const texOf = async t => {
    if (!t || !t.image) return -1;
    if (texIdx.has(t.uuid)) return texIdx.get(t.uuid);
    const im = t.image;
    const w = im.width || im.videoWidth, h = im.height || im.videoHeight;
    if (!w || !h) return -1;
    const P = n => { let p = 1; while (p < n && p < 512) p *= 2; return Math.min(p, 512); };
    const cv = document.createElement('canvas');
    cv.width = P(w); cv.height = P(h);
    try { cv.getContext('2d').drawImage(im, 0, 0, cv.width, cv.height); } catch (e) { return -1; }
    const url = cv.toDataURL('image/png');
    const b = Uint8Array.from(atob(url.split(',')[1]), c => c.charCodeAt(0));
    const i = texs.length;
    texs.push({ b, rep: t.wrapS === T.RepeatWrapping ? 1 : 0 });
    texIdx.set(t.uuid, i);
    return i;
  };

  const matOf = async (m, detail) => {
    const key = m.uuid + (detail ? 'd' : '');
    if (matIdx.has(key)) return matIdx.get(key);
    const c = m.color ? hexRGB(m.color.getHexString()) : [1, 1, 1];
    let e = [0, 0, 0];
    if (m.emissive) e = hexRGB(m.emissive.getHexString()).map(v => v * (m.emissiveIntensity ?? 1));
    const tex = await texOf(m.map);
    let flags = 0;
    if (m.side === T.DoubleSide) flags |= 1;
    if (m.transparent && (m.opacity ?? 1) < 0.99) flags |= 2;
    if (m.type === 'MeshBasicMaterial') flags |= 4;
    if (m.vertexColors) flags |= 8;
    if (detail) flags |= 16;
    const spec = m.roughness !== undefined ? Math.max(0, 1 - m.roughness) * 0.6 + (m.metalness || 0) * 0.2 : 0.1;
    const i = mats.length;
    mats.push({ tex, c, e, op: m.opacity ?? 1, flags, spec });
    matIdx.set(key, i);
    return i;
  };

  const geomOf = (g, grp, rep) => {
    const key = g.uuid + (grp ? ':' + grp.start + ':' + grp.count : '') + (rep ? ':' + rep.join(',') : '');
    if (geomIdx.has(key)) return geomIdx.get(key);
    const pa = g.attributes.position;
    let na = g.attributes.normal;
    if (!na) { const gc = g.clone(); gc.computeVertexNormals(); na = gc.attributes.normal; }
    const ua = g.attributes.uv, ca = g.attributes.color;
    let idx;
    const s = grp ? grp.start : 0;
    if (g.index) {
      const n = grp ? Math.min(grp.count, g.index.count - s) : g.index.count;
      idx = new Uint32Array(n);
      for (let i = 0; i < n; i++) idx[i] = g.index.getX(s + i);
    } else {
      const n = grp ? Math.min(grp.count, pa.count - s) : pa.count;
      idx = new Uint32Array(n);
      for (let i = 0; i < n; i++) idx[i] = s + i;
    }
    const v = pa.count;
    const pos = new Float32Array(v * 3), nrm = new Int8Array(v * 3);
    const uv = ua ? new Float32Array(v * 2) : null, col = ca ? new Uint8Array(v * 3) : null;
    for (let i = 0; i < v; i++) {
      pos[i * 3] = pa.getX(i); pos[i * 3 + 1] = pa.getY(i); pos[i * 3 + 2] = pa.getZ(i);
      const nx = na.getX(i), ny = na.getY(i), nz = na.getZ(i), l = Math.hypot(nx, ny, nz) || 1;
      nrm[i * 3] = Math.round(nx / l * 127); nrm[i * 3 + 1] = Math.round(ny / l * 127); nrm[i * 3 + 2] = Math.round(nz / l * 127);
      if (uv) {
        let u = ua.getX(i), w = ua.getY(i);
        if (rep) { u = u * rep[0] + rep[2]; w = w * rep[1] + rep[3]; }
        uv[i * 2] = u; uv[i * 2 + 1] = w;
      }
      if (col) {
        col[i * 3] = Math.round(srgb(ca.getX(i)) * 255);
        col[i * 3 + 1] = Math.round(srgb(ca.getY(i)) * 255);
        col[i * 3 + 2] = Math.round(srgb(ca.getZ(i)) * 255);
      }
    }
    const i = geoms.length;
    geoms.push({ v, pos, nrm, uv, col, idx, i16: v <= 65535 });
    geomIdx.set(key, i);
    return i;
  };

  const list = [];
  scene.updateMatrixWorld(true);
  scene.traverse(o => { if (o.isMesh && !skip.has(o) && !rejected(o)) list.push(o); });
  const M = new T.Matrix4(), IM = new T.Matrix4();
  for (const o of list) {
    const ms = Array.isArray(o.material) ? o.material : [o.material];
    const groups = Array.isArray(o.material) ? o.geometry.groups : [null];
    for (const grp of groups) {
      const m = grp ? ms[grp.materialIndex] : ms[0];
      if (!m) continue;
      if (m.type === 'ShaderMaterial' || m.type === 'RawShaderMaterial' || m.type === 'ShadowMaterial' || m.type === 'MeshDepthMaterial') continue;
      if (m.type === 'MeshBasicMaterial' && m.transparent && !m.map) continue;
      const t = m.map;
      const rep = (t && (t.repeat.x !== 1 || t.repeat.y !== 1 || t.offset.x || t.offset.y)) ? [t.repeat.x, t.repeat.y, t.offset.x, t.offset.y] : null;
      const detail = o.isInstancedMesh && o.count > 2000;
      const gi = geomOf(o.geometry, grp, rep), mi = await matOf(m, detail);
      const dk = gi + ':' + mi;
      if (!draws.has(dk)) draws.set(dk, { g: gi, m: mi, inst: [] });
      const d = draws.get(dk);
      const ic = o.isInstancedMesh && o.instanceColor;
      const n = o.isInstancedMesh ? o.count : 1;
      for (let k = 0; k < n; k++) {
        if (o.isInstancedMesh) { o.getMatrixAt(k, IM); M.multiplyMatrices(o.matrixWorld, IM); } else M.copy(o.matrixWorld);
        const e = M.elements;
        const c = ic ? [Math.round(srgb(ic.getX(k)) * 255), Math.round(srgb(ic.getY(k)) * 255), Math.round(srgb(ic.getZ(k)) * 255)] : [255, 255, 255];
        d.inst.push([e[0], e[4], e[8], e[12], e[1], e[5], e[9], e[13], e[2], e[6], e[10], e[14]], c);
      }
    }
  }

  const dl = [...draws.values()];
  let size = 8 + 4;
  texs.forEach(t => size += 5 + t.b.length);
  size += 4 + mats.length * 40;
  size += 4;
  geoms.forEach(g => { size += 11 + g.v * 15 + (g.uv ? g.v * 8 : 0) + (g.col ? g.v * 3 : 0) + g.idx.length * (g.i16 ? 2 : 4); });
  size += 4;
  dl.forEach(d => { size += 12 + (d.inst.length / 2) * 51; });
  const buf = new ArrayBuffer(size), dv = new DataView(buf), u8 = new Uint8Array(buf);
  let p = 0;
  const w32 = v => { dv.setUint32(p, v, true); p += 4; }, wi32 = v => { dv.setInt32(p, v, true); p += 4; };
  const wf = v => { dv.setFloat32(p, v, true); p += 4; }, w8 = v => { dv.setUint8(p, v); p += 1; };
  u8.set([84, 84, 83, 67], 0); p = 4; w32(1);
  w32(texs.length); texs.forEach(t => { w32(t.b.length); u8.set(t.b, p); p += t.b.length; w8(t.rep); });
  w32(mats.length); mats.forEach(m => { wi32(m.tex); m.c.forEach(wf); m.e.forEach(wf); wf(m.op); w32(m.flags); wf(m.spec); });
  w32(geoms.length);
  geoms.forEach(g => {
    w32(g.v); w32(g.idx.length); w8(g.uv ? 1 : 0); w8(g.col ? 1 : 0); w8(g.i16 ? 1 : 0);
    for (let i = 0; i < g.v * 3; i++) wf(g.pos[i]);
    for (let i = 0; i < g.v * 3; i++) { dv.setInt8(p, g.nrm[i]); p++; }
    if (g.uv) for (let i = 0; i < g.v * 2; i++) wf(g.uv[i]);
    if (g.col) { u8.set(g.col, p); p += g.col.length; }
    if (g.i16) for (let i = 0; i < g.idx.length; i++) { dv.setUint16(p, g.idx[i], true); p += 2; }
    else for (let i = 0; i < g.idx.length; i++) w32(g.idx[i]);
  });
  w32(dl.length);
  dl.forEach(d => {
    w32(d.g); w32(d.m); w32(d.inst.length / 2);
    for (let k = 0; k < d.inst.length; k += 2) { d.inst[k].forEach(wf); d.inst[k + 1].forEach(w8); }
  });
  if (p !== size) throw new Error('size mismatch ' + p + ' vs ' + size);

  let bin = '';
  for (let i = 0; i < u8.length; i += 0x8000) bin += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000));
  let instVerts = 0;
  dl.forEach(d => instVerts += geoms[d.g].v * d.inst.length / 2);
  return { b64: btoa(bin), info: { bytes: size, texs: texs.length, mats: mats.length, geoms: geoms.length, draws: dl.length, instVerts } };
})()
