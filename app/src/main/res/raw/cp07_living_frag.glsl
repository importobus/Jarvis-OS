#version 300 es
      precision highp float;
      out vec4 fragColor;

      uniform vec2  u_res;
      uniform float u_time;
      uniform float u_mat;
      uniform vec2  u_pPos;
      uniform float u_pRad;
      uniform vec2  u_pillSize;
      uniform float u_pillBlend;
      uniform vec2  u_cPos;
      uniform float u_cRad;
      uniform float u_cAng;
      uniform float u_cStr;
      uniform vec4 u_child2; // xy position, z radius, w smooth-union neck
      uniform vec4 u_child3;
      uniform float u_axis;
      uniform vec3  u_harm;
      uniform vec2  u_inertial;
      uniform vec3  u_ripple;      // x: amp, y: phase, z: angle
      uniform float u_neck;
      uniform vec2  u_p1;
      uniform vec2  u_p2;
      uniform float u_pR;
      uniform vec2  u_saddle;
      uniform vec2  u_nuc;
      uniform vec2  u_target;
      uniform float u_targetPres;
      uniform float u_morphType;
      uniform float u_morphAmt;
      uniform float u_cursorAng;
      uniform float u_cursorPress;
      uniform float u_clickPulse;
      uniform float u_semTint;
      uniform float u_semPulse;
      uniform float u_haloMult;
      uniform float u_glyphFlip;
      uniform float u_prog;
      uniform vec4 u_eyePose;
      uniform vec4 u_eyeStyle;

      float organicEye(vec2 q, vec2 size, float angle) {
        float c=cos(angle), sn=sin(angle);
        q=vec2(c*q.x+sn*q.y,-sn*q.x+c*q.y);
        vec2 b=max(size,vec2(0.001));
        float r=min(b.x,b.y);
        vec2 v=abs(q)-max(b-r,vec2(0.0));
        return length(max(v,0.0))+min(max(v.x,v.y),0.0)-r;
      }

      float smin(float a, float b, float k) {
        float kk = max(k, 1e-4);
        float h = clamp(0.5 + 0.5 * (b - a) / kk, 0.0, 1.0);
        return mix(b, a, h) - kk * h * (1.0 - h);
      }
      float smax(float a, float b, float k) { return -smin(-a, -b, k); }

      float sdPill(vec2 p, vec2 b) {
        float r = min(b.x, b.y);
        vec2 q = abs(p) - max(b - r, vec2(0.0));
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
      }

      float sdSeg(vec2 p, vec2 a, vec2 b) {
        vec2 pa = p - a, ba = b - a;
        float h = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-6), 0.0, 1.0);
        return length(pa - ba * h);
      }

      float sdTriIso(vec2 p, vec2 q) {
        p.x = abs(p.x);
        vec2 a = p - q * clamp(dot(p, q) / max(dot(q, q), 1e-6), 0.0, 1.0);
        vec2 b = p - q * vec2(clamp(p.x / max(q.x, 1e-6), 0.0, 1.0), 1.0);
        float d2 = min(dot(a, a), dot(b, b));
        float s = max(p.x * q.y - p.y * q.x, p.y - q.y);
        return sqrt(d2) * (s < 0.0 ? -1.0 : 1.0);
      }

      float sdUnevenCap(vec2 p, float r1, float r2, float h) {
        p.x = abs(p.x);
        float b = (r1 - r2) / max(h, 1e-5);
        float a = sqrt(max(1.0 - b * b, 0.0));
        float k = dot(p, vec2(-b, a));
        if (k < 0.0) return length(p) - r1;
        if (k > a * h) return length(p - vec2(0.0, h)) - r2;
        return dot(p, vec2(a, b)) - r1;
      }

      float sdCursor(vec2 p, vec2 tip, float ang, float press) {
        vec2 q = p - tip;
        float c = cos(-ang), s = sin(-ang);
        vec2 lp = vec2(c * q.x - s * q.y, s * q.x + c * q.y);
        float r = 0.011;
        float sx = max(1.0 - 0.15 * press, 0.70);
        float sy = 1.0 + 0.07 * press;
        vec2 t = vec2(lp.y / sy, -(lp.x / sx + r));
        float L = 0.165, W = 0.076;
        float tri = sdTriIso(t, vec2(W, L));
        float notch = sdTriIso(t - vec2(0.0, L * 0.72), vec2(W * 0.70, L * 0.40));
        return (max(tri, -notch) - r) * min(sx, sy);
      }

      float sdQuestion(vec2 p, vec2 dotPos, float amt) {
        float e = clamp(amt, 0.0, 1.0);
        float s = max(amt, 0.001);
        bool isTop = (u_glyphFlip < 0.0);
        float islandClear = isTop ? (u_pillSize.y * clamp(u_pillBlend, 0.0, 1.0) + 0.085) : 0.0;
        vec2 baseDot = isTop ? (dotPos + vec2(0.0, -(islandClear + 0.455) * e)) : dotPos;
        float bob = sin(u_time * 2.4) * 0.009 * smoothstep(0.6, 1.0, e);
        vec2 q = (p - (baseDot + vec2(0.0, mix(0.11, 0.305, e) + bob))) / s;
        float ca = cos(-0.42), sa = sin(-0.42);
        vec2 ap = vec2(ca * q.x - sa * q.y, sa * q.x + ca * q.y);
        ap.x = abs(ap.x);
        vec2 sc = vec2(0.829038, -0.559193);
        float ra = 0.106;
        float dArc = ((sc.x * ap.y < sc.y * ap.x) ? length(ap - sc * ra) : abs(length(ap) - ra)) - 0.030;
        float dNeck = sdSeg(q, vec2(-0.056, -0.090), vec2(0.0, -0.112)) - 0.028;
        float dStem = sdUnevenCap(q - vec2(0.0, -0.192), 0.022, 0.029, 0.082);
        float dHead = smin(dArc, dNeck, 0.032);
        float dBody = smin(dHead, dStem, 0.024) * s;
        if (isTop) {
          float dDot = length(p - baseDot) - 0.044 * s;
          float kDot = 0.038 * (1.0 - smoothstep(0.18, 0.52, e));
          return smin(dBody, dDot, max(0.001, kDot));
        }
        return dBody;
      }

      float sdExclamation(vec2 p, vec2 dotPos, float amt) {
        float e = clamp(amt, 0.0, 1.0);
        float s = max(amt, 0.001);
        bool isTop = (u_glyphFlip < 0.0);
        float islandClear = isTop ? (u_pillSize.y * clamp(u_pillBlend, 0.0, 1.0) + 0.085) : 0.0;
        vec2 baseDot = isTop ? (dotPos + vec2(0.0, -(islandClear + 0.455) * e)) : dotPos;
        vec2 q = (p - (baseDot + vec2(0.0, mix(0.085, 0.128, e)))) / s;
        float dBody = sdUnevenCap(q, 0.022, 0.052, 0.295) * s;
        if (isTop) {
          float dDot = length(p - baseDot) - 0.044 * s;
          float kDot = 0.042 * (1.0 - smoothstep(0.18, 0.52, e));
          return smin(dBody, dDot, max(0.001, kDot));
        }
        return dBody;
      }

      // Tapered bridge exists only while the simulation supplies a positive neck.
      float livingBridge(vec2 p, vec2 child, float radius, float neck) {
        if (neck <= 0.002 || radius <= 0.002) return 10.0;
        vec2 axis = child - u_pPos;
        float len = length(axis);
        if (len < 0.001) return 10.0;
        vec2 dir = axis / len;
        vec2 start = u_pPos + dir * min(u_pRad * 0.78, len * 0.5);
        vec2 end = child - dir * min(radius * 0.35, len * 0.15);
        float width = min(radius * 0.55, neck * 0.48);
        return sdSeg(p, start, end) - width;
      }

      float mapSDF(vec2 p) {
        // Parent with harmonic modes + directional inertial lag + localized ripple
        vec2 qp = p - (u_pPos + u_inertial * 0.35);
        float th = atan(qp.y, qp.x) - u_axis;
        float micro = sin(th * 3.0 + u_time * 1.4) * cos(th * 2.0 - u_time * 1.1) * 0.0034;
        float rip = u_ripple.x * 0.012 * cos(2.0 * (atan(qp.y, qp.x) - u_ripple.z) - u_ripple.y);
        float dr = clamp(u_harm.x * cos(th) + u_harm.y * cos(2.0 * th) + u_harm.z * cos(3.0 * th) + micro + rip, -0.08, 0.08);
        float pb = clamp(u_pillBlend, 0.0, 1.0);
        float dCircle = length(qp) - (u_pRad + dr);
        float dPill   = sdPill(qp, max(u_pillSize, vec2(0.04))) - dr * (1.0 - 0.72 * pb);
        float dP = mix(dCircle, dPill, pb);

        // Daughter with velocity elongation
        float dC = 10.0;
        if (u_cRad > 0.002) {
          vec2 qc = p - u_cPos;
          float c = cos(-u_cAng), s = sin(-u_cAng);
          vec2 r = vec2(c * qc.x - s * qc.y, s * qc.x + c * qc.y);
          r.x /= max(u_cStr, 0.6);
          r.y *= sqrt(max(u_cStr, 0.6));
          dC = length(r) - u_cRad;
        }

        // Cursor morph
        float isCur = step(0.5, u_morphType) * step(u_morphType, 1.5);
        if (isCur > 0.5 && u_morphAmt > 0.01) {
          dC = mix(dC, sdCursor(p, u_cPos, u_cursorAng, u_cursorPress), clamp(u_morphAmt, 0.0, 1.0));
        }

        float d = smin(dP, dC, max(0.001, u_neck));
        if (u_neck > 0.002 && isCur < 0.5) d = smin(d, livingBridge(p, u_cPos, u_cRad, u_neck), 0.012);
        if (u_child2.z > 0.002) {
          float d2 = length(p - u_child2.xy) - u_child2.z;
          d = smin(d, d2, max(0.001, u_child2.w));
          if (u_child2.w > 0.002) d = smin(d, livingBridge(p, u_child2.xy, u_child2.z, u_child2.w), 0.012);
        }
        if (u_child3.z > 0.002) {
          float d3 = length(p - u_child3.xy) - u_child3.z;
          d = smin(d, d3, max(0.001, u_child3.w));
          if (u_child3.w > 0.002) d = smin(d, livingBridge(p, u_child3.xy, u_child3.z, u_child3.w), 0.012);
        }

        if (u_pR > 0.002) {
          d = smax(d, -(length(p - u_p1) - u_pR), 0.028);
          d = smax(d, -(length(p - u_p2) - u_pR), 0.028);
        }

        // Floating ? and ! above contracted bottom dot
        float isQ = step(1.5, u_morphType) * step(u_morphType, 2.5);
        float isE = step(2.5, u_morphType) * step(u_morphType, 3.5);
        if ((isQ + isE) > 0.5 && u_morphAmt > 0.015) {
          float dG = (isQ > 0.5) ? sdQuestion(p, u_pPos, u_morphAmt) : sdExclamation(p, u_pPos, u_morphAmt);
          float bridgeK = 0.055 * (1.0 - smoothstep(0.18, 0.50, u_morphAmt));
          d = smin(d, dG, max(0.001, bridgeK));
        }
        return d;
      }

      vec3 sampleStudio(vec3 R) {
        float horizon = exp(-abs(R.y - 0.34) * 5.2) * smoothstep(-0.15, 0.75, R.z);
        float arc = exp(-pow(R.x * 1.45 + 0.32, 2.0) - pow(R.y - 0.70, 2.0) * 5.5);
        float rim = smoothstep(0.62, 0.96, dot(R, normalize(vec3(0.75, 0.25, 0.55))));
        return vec3(0.014, 0.020, 0.034)
             + vec3(0.82, 0.89, 0.98) * arc * 1.05
             + vec3(0.32, 0.50, 0.72) * horizon * 0.42
             + vec3(0.46, 0.70, 0.96) * rim * 0.55;
      }

      void main() {
        float mat = clamp(u_mat, 0.0, 1.0);
        float m = min(u_res.x, u_res.y);
        vec2 p = (gl_FragCoord.xy - 0.5 * u_res) / (0.5 * max(m, 1.0));

        vec3 ringCol = vec3(0.0);
        float ringA = 0.0;
        if (u_targetPres > 0.01) {
          float td = length(p - u_target);
          float rR = 0.048 + 0.042 * u_clickPulse;
          float ring = exp(-pow((td - rR) / 0.006, 2.0)) * 0.55 * u_targetPres;
          float dotC = exp(-pow(td / 0.010, 2.0)) * 0.42 * u_targetPres;
          float repulseFlash = step(u_morphType, 1.5) * smoothstep(0.15, 0.85, u_semPulse);
          ringCol = mix(vec3(0.58, 0.80, 0.98), vec3(0.96, 0.24, 0.22), repulseFlash);
          ringA = clamp(ring + dotC, 0.0, 0.88);
        }

        // 5 SDF evaluations per pixel
        float d = mapSDF(p);
        float px = 2.0 / max(m, 1.0);
        if (d > 0.095) {
          if (ringA < 0.005) discard;
          fragColor = vec4(ringCol, ringA);
          return;
        }

        float eps = 0.004;
        float dxp = mapSDF(p + vec2(eps, 0.0));
        float dxm = mapSDF(p - vec2(eps, 0.0));
        float dyp = mapSDF(p + vec2(0.0, eps));
        float dym = mapSDF(p - vec2(0.0, eps));
        vec2 g = vec2(dxp - dxm, dyp - dym) / (2.0 * eps);
        vec2 n2 = g / max(length(g), 1e-4);
        float curv = clamp(((dxp + dxm + dyp + dym) - 4.0 * d) / (eps * eps) * 0.045, -1.0, 1.0);

        // CP07: Local feature-scale dome depth so small droplet/cursor/glyphs retain full 3D curvature
        float distP = length(p - u_pPos);
        float distC = (u_cRad > 0.005) ? length(p - u_cPos) : 10.0;
        float nearChild = smoothstep(0.06, -0.06, distC - distP);
        float isGlyph = step(1.5, u_morphType) * step(u_morphType, 3.5);
        float pillScale = min(u_pillSize.x, u_pillSize.y) * 0.92;
        float parentScale = mix(u_pRad * 0.72, max(pillScale, 0.052), clamp(u_pillBlend, 0.0, 1.0));
        float localScale = mix(parentScale, max(u_cRad * 0.78, 0.052), nearChild);
        localScale = mix(localScale, 0.056, isGlyph * u_morphAmt);

        float depth = clamp(-d / max(localScale, 0.045), 0.0, 1.0);
        float nz = sqrt(clamp(1.0 - (1.0 - depth) * (1.0 - depth) * 0.86, 0.06, 1.0));
        vec3 N = normalize(vec3(n2 * sqrt(max(1.0 - nz * nz, 0.001)), nz));
        vec3 V = vec3(0.0, 0.0, 1.0);
        vec3 R = reflect(-V, N);

        float fres = pow(max(1.0 - clamp(N.z, 0.0, 1.0), 1e-5), 2.9);
        vec3 L1 = normalize(vec3(-0.44, 0.76, 0.48));
        float diff = max(dot(N, L1), 0.0);

        vec3 albedo = mix(vec3(0.015, 0.020, 0.032), vec3(0.66, 0.70, 0.77), mat);
        float f0 = mix(0.09, 0.05, mat);
        float schlick = f0 + (1.0 - f0) * fres;

        // Contact-aware neck/merge shading around weighted saddle constriction
        float neckProx = exp(-dot(p - u_saddle, p - u_saddle) / 0.018) * smoothstep(0.005, 0.12, u_neck);
        float sss = (1.0 - depth) * (0.45 + 0.55 * fres) + neckProx * 0.24;
        float nuc = exp(-dot(p - (u_pPos + u_nuc), p - (u_pPos + u_nuc)) / 0.032) * 0.36;

        vec3 sssCol = mix(vec3(0.28, 0.50, 0.78), vec3(0.52, 0.66, 0.82), mat);
        vec3 rimCol = mix(vec3(0.72, 0.86, 1.00), vec3(0.95, 0.97, 1.00), mat);

        float isQ = step(1.5, u_morphType) * step(u_morphType, 2.5);
        float isE = step(2.5, u_morphType) * step(u_morphType, 3.5);
        float isS = step(4.5, u_morphType) * step(u_morphType, 5.5);
        float isT = step(5.5, u_morphType);

        sssCol = mix(sssCol, vec3(0.42, 0.54, 0.98), isQ * u_semTint);
        rimCol = mix(rimCol, vec3(0.74, 0.88, 1.00), isQ * u_semTint * 0.90);

        vec3 errCol = mix(vec3(0.96, 0.52, 0.14), vec3(0.96, 0.22, 0.22), u_semPulse);
        sssCol = mix(sssCol, errCol, isE * u_semTint);
        rimCol = mix(rimCol, vec3(1.00, 0.78, 0.52), isE * u_semTint * 0.90);

        sssCol = mix(sssCol, vec3(0.32, 0.80, 0.74), isS * u_semPulse * 0.75);
        rimCol = mix(rimCol, vec3(0.76, 0.98, 0.94), isS * u_semPulse * 0.65);

        sssCol = mix(sssCol, vec3(0.42, 0.56, 0.92), isT * u_semTint * 0.55);

        vec3 env = sampleStudio(R);
        float curvCrevice = clamp(-curv, 0.0, 1.0) * (0.30 + 0.22 * neckProx);
        float curvCrest   = clamp( curv, 0.0, 1.0) * 0.18;
        float glyphRimBoost = mix(0.48, 0.62, isGlyph * clamp(u_morphAmt, 0.0, 1.0));

        vec3 col = albedo * (0.24 + 0.66 * diff) * (1.0 - neckProx * 0.14)
                 + sssCol * (sss * 0.56 + nuc * (1.0 - mat * 0.7) + curvCrevice * 0.40)
                 + env * schlick * mix(1.22, 0.55, mat)
                 + rimCol * (fres * glyphRimBoost + curvCrest * fres * 0.36);
        col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);

        float alpha = smoothstep(px * 1.15, -px * 1.15, d);
        float halo  = exp(-max(d, 0.0) * 26.0) * 0.14 * u_haloMult;
        vec3 finalCol = mix(sssCol, col, alpha);
        float finalA  = clamp(max(alpha, halo), 0.0, 1.0);
        if (u_prog > 0.005) {
          vec2 op = p - u_pPos;
          float frac = fract(atan(op.x, op.y) / 6.2831853);
          float pSpan = clamp(u_prog, 0.0, 1.0);
          float rimBand = exp(-pow((d - 0.016) / max(0.007, px * 1.4), 2.0));
          float arcMask = smoothstep(pSpan + 0.025, pSpan - 0.012, frac);
          float pMask = smoothstep(0.08, -0.02, distP - distC);
          float progA = rimBand * arcMask * pMask * mix(0.68, 0.52, mat);
          vec3 progCol = mix(vec3(0.42, 0.78, 1.00), vec3(0.20, 0.52, 0.90), mat);
          float tipDist = abs(frac - pSpan);
          tipDist = min(tipDist, 1.0 - tipDist);
          float tipGlow = exp(-pow(tipDist / 0.018, 2.0)) * rimBand * pMask * step(0.02, pSpan) * step(pSpan, 0.99);
          finalCol = mix(finalCol, progCol, clamp(progA + tipGlow * 0.65, 0.0, 1.0));
          finalA = max(finalA, clamp(progA + tipGlow * 0.55, 0.0, 1.0));
        }

        if (u_eyeStyle.w > 0.001) {
          float rr=max(u_pRad,0.001);
          vec2 q=(p-u_pPos-u_inertial*0.35)/rr;
          q-=u_eyePose.zw;
          float dl=organicEye(q-vec2(-0.24,0.0),vec2(0.061*u_eyePose.x,0.145*u_eyePose.y*(1.0-u_eyeStyle.z)),u_eyeStyle.x);
          float dr=organicEye(q-vec2(0.24,0.0),vec2(0.061*u_eyePose.x,0.145*u_eyePose.y),u_eyeStyle.y);
          float aa=max(px/rr*0.65,0.008);
          float mask=(1.0-smoothstep(-aa,aa,min(dl,dr)))*u_eyeStyle.w;
          mask*=1.0-smoothstep(0.55,0.85,length(q));
          mask*=1.0-smoothstep(-px*2.0,0.0,d);
          vec3 eyeCol=mix(vec3(0.88,0.90,0.94),vec3(0.13,0.17,0.23),u_mat);
          finalCol=mix(finalCol,eyeCol,mask);
        }
        if (ringA > finalA) {
          finalCol = mix(finalCol, ringCol, clamp(ringA, 0.0, 1.0));
          finalA = max(finalA, ringA);
        }
        if (finalA < 0.004) discard;
        fragColor = vec4(pow(max(clamp(finalCol, 0.0, 1.0), vec3(1e-5)), vec3(0.95)), finalA);
      }
