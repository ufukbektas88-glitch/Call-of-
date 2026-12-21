package com.ailefilmi.app

/**
 * GLSL ES 1.00 gölgelendiricileri. Koordinat kuralı: p = kare koordinatı, (0,0) sol üst, y aşağı.
 * Bitmap dokuları doğrudan p ile, FBO dokuları (p.x, 1-p.y) ile örneklenir (GL'de 0. satır alttadır).
 */
object Shaders {
    private const val PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
"""

    const val VERTEX = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    /** Bitmap çekimi (fotoğraf/kart arka planı): Ken Burns ölçeği ve merkezi. */
    const val SHOT = PRECISION + """
varying vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uCenter;
uniform float uScale;
void main() {
    vec2 p = vec2(vUv.x, 1.0 - vUv.y);
    vec2 q = uCenter + (p - 0.5) / uScale;
    gl_FragColor = vec4(texture2D(uTex, q).rgb, 1.0);
}
"""

    /** Yazı katmanı: [uRect] içinde, ön-çarpımlı; saydamlık, kayma ve hafif ölçek animasyonu. */
    const val TEXT = PRECISION + """
varying vec2 vUv;
uniform sampler2D uTex;
uniform vec4 uRect;
uniform vec2 uOffset;
uniform float uAlpha;
uniform float uScale;
void main() {
    vec2 p = vec2(vUv.x, 1.0 - vUv.y) - uOffset;
    vec2 c = (uRect.xy + uRect.zw) * 0.5;
    p = c + (p - c) / uScale;
    vec2 q = (p - uRect.xy) / (uRect.zw - uRect.xy);
    if (q.x < 0.0 || q.y < 0.0 || q.x > 1.0 || q.y > 1.0) discard;
    gl_FragColor = texture2D(uTex, q) * uAlpha;
}
"""

    /** FBO'dan FBO'ya kopya (karartmalı). */
    const val COPY = PRECISION + """
varying vec2 vUv;
uniform sampler2D uTex;
uniform float uDim;
void main() {
    gl_FragColor = vec4(texture2D(uTex, vUv).rgb * uDim, 1.0);
}
"""

    /** Ayrılabilir 9 dokunuşlu Gauss bulanıklığı. */
    const val BLUR = PRECISION + """
varying vec2 vUv;
uniform sampler2D uTex;
uniform vec2 uStep;
void main() {
    vec3 c = texture2D(uTex, vUv).rgb * 0.2270270270;
    c += texture2D(uTex, vUv + uStep * 1.3846153846).rgb * 0.3162162162;
    c += texture2D(uTex, vUv - uStep * 1.3846153846).rgb * 0.3162162162;
    c += texture2D(uTex, vUv + uStep * 3.2307692308).rgb * 0.0702702703;
    c += texture2D(uTex, vUv - uStep * 3.2307692308).rgb * 0.0702702703;
    gl_FragColor = vec4(c, 1.0);
}
"""

    /**
     * Video karesi (SurfaceTexture/OES). [uRect]: hedef dikdörtgen; [uCrop]: kaynağın görünen oranı
     * (doldurma için); [uRot]: saat yönünde dönüş (0/90/180/270).
     */
    const val VIDEO = "#extension GL_OES_EGL_image_external : require\n" + PRECISION + """
varying vec2 vUv;
uniform samplerExternalOES uTex;
uniform mat4 uST;
uniform vec4 uRect;
uniform vec2 uCrop;
uniform float uRot;
void main() {
    vec2 p = vec2(vUv.x, 1.0 - vUv.y);
    vec2 d = (p - uRect.xy) / (uRect.zw - uRect.xy);
    if (d.x < 0.0 || d.y < 0.0 || d.x > 1.0 || d.y > 1.0) discard;
    d = 0.5 + (d - 0.5) * uCrop;
    vec2 s = d;
    if (uRot > 45.0 && uRot < 135.0) s = vec2(d.y, 1.0 - d.x);
    else if (uRot >= 135.0 && uRot < 225.0) s = vec2(1.0 - d.x, 1.0 - d.y);
    else if (uRot >= 225.0) s = vec2(1.0 - d.y, d.x);
    vec2 tc = (uST * vec4(s.x, 1.0 - s.y, 0.0, 1.0)).xy;
    gl_FragColor = vec4(texture2D(uTex, tc).rgb, 1.0);
}
"""

    /**
     * Birleştirme: iki çekim arasında geçiş + sinematik renk + vinyet + gren + bantlar + genel kararma.
     * uMode = [Transition.ordinal].
     */
    const val COMPOSITE = PRECISION + """
varying vec2 vUv;
uniform sampler2D uA;
uniform sampler2D uB;
uniform float uMode;
uniform float uT;
uniform float uAspect;
uniform vec2 uFocus;
uniform float uSeed;
uniform float uGrade;
uniform float uFade;
uniform float uBar;
uniform float uTime;
uniform vec2 uRes;

vec3 tapA(vec2 p) { return texture2D(uA, vec2(p.x, 1.0 - p.y)).rgb; }
vec3 tapB(vec2 p) { return texture2D(uB, vec2(p.x, 1.0 - p.y)).rgb; }

float ease(float t) { return t * t * (3.0 - 2.0 * t); }
float easeCubic(float t) {
    return t < 0.5 ? 4.0 * t * t * t : 1.0 - pow(-2.0 * t + 2.0, 3.0) * 0.5;
}

vec3 blurA(vec2 p, float r) {
    vec2 k = vec2(r / uAspect, r);
    vec3 c = tapA(p) * 0.16;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.7853982 + 0.3926991;
        vec2 d = vec2(cos(a), sin(a)) * k;
        c += tapA(p + d) * 0.06 + tapA(p + d * 0.5) * 0.045;
    }
    return c;
}

vec3 blurB(vec2 p, float r) {
    vec2 k = vec2(r / uAspect, r);
    vec3 c = tapB(p) * 0.16;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.7853982 + 0.3926991;
        vec2 d = vec2(cos(a), sin(a)) * k;
        c += tapB(p + d) * 0.06 + tapB(p + d * 0.5) * 0.045;
    }
    return c;
}

vec3 zoomA(vec2 p, vec2 c, float s, float strength) {
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 8; i++) {
        float f = float(i) / 7.0;
        acc += tapA(c + (p - c) / (s * (1.0 + strength * f)));
    }
    return acc / 8.0;
}

vec3 zoomB(vec2 p, vec2 c, float s, float strength) {
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 8; i++) {
        float f = float(i) / 7.0;
        acc += tapB(c + (p - c) / (s * (1.0 + strength * f)));
    }
    return acc / 8.0;
}

vec3 slideTap(vec2 p, float e) {
    float x = p.x + e;
    return x < 1.0 ? tapA(vec2(x, p.y)) : tapB(vec2(x - 1.0, p.y));
}

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 leak(vec2 p, float t) {
    vec2 q = vec2(p.x * uAspect, p.y);
    float s = uSeed;
    vec2 c1 = vec2(uAspect * (-0.25 + 1.5 * t), 0.25 + 0.15 * sin(s * 1.7));
    vec2 c2 = vec2(uAspect * (1.2 - 1.3 * t), 0.75 + 0.12 * cos(s * 2.3));
    vec2 c3 = vec2(uAspect * (0.2 + 0.6 * t + 0.1 * sin(s)), 0.5);
    vec3 l = vec3(1.0, 0.52, 0.16) * exp(-dot(q - c1, q - c1) / 0.16);
    l += vec3(1.0, 0.30, 0.28) * exp(-dot(q - c2, q - c2) / 0.12) * 0.7;
    l += vec3(1.0, 0.80, 0.50) * exp(-dot(q - c3, q - c3) / 0.22) * 0.35;
    return l;
}

void main() {
    vec2 p = vec2(vUv.x, 1.0 - vUv.y);
    float t = clamp(uT, 0.0, 1.0);
    int m = int(uMode + 0.5);
    vec3 col;
    if (m == 0) {
        col = tapA(p);
    } else if (m == 1) {
        col = mix(tapA(p), tapB(p), ease(t));
    } else if (m == 2) {
        float e = easeCubic(t);
        float v = sin(3.14159265 * t);
        vec3 a = zoomA(p, vec2(0.5), 1.0 + 0.7 * e, 0.22 * v);
        vec3 b = zoomB(p, vec2(0.5), 1.0 + 0.45 * (1.0 - e), 0.22 * v);
        col = mix(a, b, smoothstep(0.38, 0.62, t));
    } else if (m == 3) {
        float r = 0.035 * sin(3.14159265 * t);
        col = mix(blurA(p, r), blurB(p, r), smoothstep(0.3, 0.7, t));
    } else if (m == 4) {
        float e = easeCubic(t);
        float v = sin(3.14159265 * t);
        vec3 acc = vec3(0.0);
        for (int i = 0; i < 7; i++) {
            float o = (float(i) / 6.0 - 0.5) * 0.06 * v;
            acc += slideTap(p, e + o);
        }
        col = acc / 7.0;
    } else if (m == 5) {
        float e = easeCubic(t);
        float c = p.x * 0.85 + p.y * 0.15;
        float edge = mix(-0.15, 1.15, e);
        float k = smoothstep(edge - 0.1, edge + 0.1, c);
        col = mix(tapB(p), tapA(p), k);
    } else if (m == 6) {
        float e = easeCubic(t);
        vec2 d2 = (p - uFocus) * vec2(uAspect, 1.0);
        float d = length(d2);
        float maxR = length(vec2(max(uFocus.x, 1.0 - uFocus.x) * uAspect, max(uFocus.y, 1.0 - uFocus.y)));
        float r = e * (maxR + 0.08);
        float k = smoothstep(r - 0.05, r + 0.05, d);
        col = mix(tapB(p), tapA(p), k);
        float rim = 1.0 - clamp(abs(d - r) / 0.05, 0.0, 1.0);
        col += vec3(1.0, 0.88, 0.7) * 0.12 * rim * sin(3.14159265 * t);
    } else if (m == 7) {
        vec3 base = mix(tapA(p), tapB(p), smoothstep(0.3, 0.7, t));
        float k = pow(sin(3.14159265 * t), 1.3);
        vec3 l = clamp(leak(p, t) * k * 0.72, 0.0, 1.0);
        col = 1.0 - (1.0 - base) * (1.0 - l);
    } else {
        col = t < 0.5 ? tapA(p) * (1.0 - ease(t * 2.0)) : tapB(p) * ease(t * 2.0 - 1.0);
    }

    // uGrade: 0 doğal, 1 sinematik, 2 canlı, 3 nostaljik, 4 siyah-beyaz, 5 sıcak, 6 serin, 7 pastel, 8 dramatik, 9 film
    float vig = length((p - 0.5) * vec2(1.0, 1.0 / uAspect * 1.6)) * 1.35;
    float grain = hash(floor(p * uRes) + vec2(mod(uTime * 37.0, 509.0), mod(uTime * 61.0, 487.0))) - 0.5;
    col = clamp(col, 0.0, 1.0);
    if (uGrade > 8.5) {
        // Kodak tarzı film: sıcak vurgular, yeşilimsi gölgeler, yumuşak omuz, belirgin gren
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.3);
        col = mix(col, col * vec3(0.96, 1.02, 0.98), 1.0 - l);
        col = mix(col, col * vec3(1.06, 1.0, 0.9), l);
        col = 1.0 - exp(-col * 1.9) * 0.98;
        col *= mix(1.0, 0.76, smoothstep(0.42, 1.05, vig));
        col += grain * 0.035;
    } else if (uGrade > 7.5) {
        // dramatik: yüksek kontrast, düşük doygunluk, koyu vinyet
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.55);
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(l), col, 0.82);
        col *= vec3(0.98, 1.0, 1.04);
        col *= mix(1.0, 0.62, smoothstep(0.36, 1.0, vig));
        col += grain * 0.02;
    } else if (uGrade > 6.5) {
        // pastel: açık, yumuşak, düşük kontrast
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(l), col, 0.85);
        col = col * 0.82 + 0.16;
        col *= vec3(1.02, 0.99, 1.03);
        col += grain * (1.5 / 255.0);
    } else if (uGrade > 5.5) {
        // serin: mavi-turkuaz tonlar
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.2);
        col *= vec3(0.93, 1.0, 1.08);
        col *= mix(1.0, 0.84, smoothstep(0.45, 1.05, vig));
        col += grain * (1.5 / 255.0);
    } else if (uGrade > 4.5) {
        // sıcak yaz: altın saat
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.18);
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(l), col, 1.12);
        col *= vec3(1.08, 1.01, 0.86);
        col += vec3(0.03, 0.015, 0.0) * (1.0 - l);
        col *= mix(1.0, 0.82, smoothstep(0.45, 1.05, vig));
        col += grain * (1.5 / 255.0);
    } else if (uGrade > 3.5) {
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        l = mix(l, l * l * (3.0 - 2.0 * l), 0.35);
        col = vec3(l) * vec3(1.0, 0.995, 0.985);
        col *= mix(1.0, 0.72, smoothstep(0.40, 1.05, vig));
        col += grain * 0.024;
    } else if (uGrade > 2.5) {
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(l), col, 0.78);
        col = col * 0.88 + 0.07;
        col *= vec3(1.06, 1.0, 0.86);
        col += vec3(0.02, 0.012, -0.01) * (1.0 - l);
        col *= mix(1.0, 0.70, smoothstep(0.38, 1.05, vig));
        col += grain * 0.032;
    } else if (uGrade > 1.5) {
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.28);
        float l = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(l), col, 1.24);
        col *= vec3(1.02, 1.0, 0.98);
        col *= mix(1.0, 0.88, smoothstep(0.5, 1.1, vig));
        col += grain * (1.5 / 255.0);
    } else if (uGrade > 0.5) {
        col = mix(col, col * col * (3.0 - 2.0 * col), 0.22);
        float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = mix(vec3(lum), col, 1.07);
        col *= vec3(1.025, 1.0, 0.965);
        col += vec3(0.014, 0.008, 0.0) * (1.0 - lum);
        col *= mix(1.0, 0.78, smoothstep(0.42, 1.05, vig));
        col += grain * 0.018;
    } else {
        col += grain * (1.5 / 255.0);
    }
    col *= uFade;
    if (p.y < uBar || p.y > 1.0 - uBar) col = vec3(0.0);
    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
}
