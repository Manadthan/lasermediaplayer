"use strict";(()=>{var He="https://www.googleapis.com/auth/drive.readonly";function Ye(r,e,t){return`https://accounts.google.com/o/oauth2/v2/auth?${new URLSearchParams({client_id:r,redirect_uri:e,response_type:"token",scope:He,state:t,include_granted_scopes:"false"})}`}function je(r,e,t){let n=new URLSearchParams(r.replace(/^#/,""));if(!n.has("state")||!(n.has("access_token")||n.has("error")))return null;if(!e||n.get("state")!==e)return"Connexion refus\xE9e : r\xE9ponse inattendue. Recommencer.";let o=n.get("error");return o?o==="access_denied"?"Connexion annul\xE9e.":`Google a refus\xE9 la connexion (${o}).`:(n.get("scope")??"").split(" ").includes(He)?{value:n.get("access_token"),expiresAt:t+Number(n.get("expires_in")??3600)*1e3}:"La lecture de Google Drive n'a pas \xE9t\xE9 autoris\xE9e : cocher la case demand\xE9e par Google."}var Xe=r=>/\d[\w-]*\.apps\.googleusercontent\.com/i.exec(r.replace(/[\s\u200b-\u200f\u2060\ufeff]/g,""))?.[0].toLowerCase()??null;var Cr=Uint32Array.from({length:64},(r,e)=>Math.floor(Math.abs(Math.sin(e+1))*2**32));var Ze=[23,24,25],Ke=49;var Je=r=>r<1||r>Ke?0:Ze.includes(r)?5:6,Qe=r=>(r-1)*6+1-Ze.filter(e=>e<r).length;function Xt(r){if(!/(dbz|dragon[\s_]*ball)/i.test(r)||/(dbgt|ball[\s_]*gt|(?<![a-z])kai(?![a-z]))/i.test(r))return null;let e=/(?<!\d)(\d{1,2})(?!.*\d)/.exec(r.replace(/\.iso$/i,"")),t=e?Number(e[1]):0;return t>=1&&t<=Ke?t:null}function et(r){let e=[],t=[];for(let n of r){let o=Xt(n.name);o?e.push({volume:o,file:n}):t.push(n)}return{volumes:e.sort((n,o)=>n.volume-o.volume),others:t}}var F={puriste:"Puriste",anime90s:"Anime 90s"},A={DEBLOCK_STRENGTH:.5,DEBAND_STRENGTH:.65,CHROMA_SHARPEN:.75,BLACK_LIFT:-.01,GAMMA:1.02,SATURATION:1.04,OVERSCAN_X:.02,OVERSCAN_Y:.02},tt=[.9395,.0178,-.0016,.0502,.9658,-.0044,.0103,.0164,1.006],rt=[1.044,0,0,-.044,1,.0118,0,0,.9882],Zt=6,J=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1];function we(r,e){let t=e===720?Zt/720:0,[n,o]=r==="anime90s"?[A.OVERSCAN_X,A.OVERSCAN_Y]:[0,0],s=1-2*n,a=1-2*o;return[s*(1-2*t),0,0,0,0,a,0,0,0,0,1,0,s*t+n,o,0,1]}var ce=class{state="buffering";shown=0;lost=0;rebuffers=0;position;complete=!1;queue=[];onScreen=!1;release;constructor(e,t){this.position=e,this.release=t}get queued(){return this.queue.length}push(e){this.queue.push(e)}start(){this.state="playing"}pause(){this.state!=="ended"&&(this.state="paused")}buffer(){this.state="buffering"}still(){let e=this.queue[0];return!e||this.onScreen?null:(this.onScreen=!0,this.shown++,e)}tick(e,t){if(this.state!=="playing")return null;this.position=Math.max(this.position,e);let n=this.position+t;for(;this.queue.length>1&&this.queue[1].pts<=n;){let s=this.queue.shift();this.onScreen||this.lost++,this.onScreen=!1,this.release(s)}let o=this.queue[0];return!o||this.queue.length===1&&this.position>=o.pts+o.duration?this.complete?(this.state="ended",null):(o&&(this.position=o.pts+o.duration),this.rebuffers++,this.state="buffering",null):this.onScreen||o.pts>n?null:(this.onScreen=!0,this.shown++,o)}clear(){for(let e of this.queue)this.release(e);this.queue=[],this.onScreen=!1}};function V(r){let e=[...r].sort((n,o)=>n-o),t=n=>e[Math.min(e.length-1,Math.floor(n*e.length))]??0;return{median:t(.5),p95:t(.95),max:e.at(-1)??0}}var ot=["fr","en","ja"],nt=String.raw`(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})`,Gr=new RegExp(String.raw`^\s*${nt}\s*-->\s*${nt}`);var zr=new RegExp("^\\p{Nd}*$","u");function it(r,e){let t=[];for(let n of r){if(n.start>e)break;e<n.end&&t.push(n.text)}return t.join(`
`)}var Q=class{steps;constructor(e){this.steps=e?.length?e:[[0,0]]}toSound(e){let t=Math.max(0,e),n=Math.floor(t/90),o=this.steps.length-1;for(;o>0&&this.steps[o][0]>n;)o--;return Math.max(0,t+this.steps[o][1]*90)}toVideo(e){for(let t=this.steps.length-1;;t--){let[n,o]=this.steps[t];if(t===0||e>=(n+o)*90)return Math.max(n*90,Math.min(e-o*90,(this.steps[t+1]?.[0]??1/0)*90))}}};var st="lmp.journal";var L=localStorage.getItem(st)??"",Se=!1;function at(r){L+=`${new Date().toISOString()} ${r}
`,L.length>3e5&&(L=L.slice(L.indexOf(`
`,L.length-3e5*.8)+1)),Se||(Se=!0,setTimeout(M,2e3))}function M(){Se=!1;try{localStorage.setItem(st,L)}catch{}}function lt(){L="",M()}async function ct(){M();let r=new File([L],`lmp-light-web-${new Date().toISOString().slice(0,16).replace(/[:T]/g,"-")}.txt`,{type:"text/plain"});if(navigator.canShare?.({files:[r]}))try{await navigator.share({files:[r]});return}catch(t){if(t.name==="AbortError")return}let e=document.createElement("a");e.href=URL.createObjectURL(r),e.download=r.name,e.click(),setTimeout(()=>URL.revokeObjectURL(e.href),6e4)}var ut=`#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;

void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
`;var mt=`#version 300 es
precision mediump float;

// =============================================================================
// yuv_render.frag \u2014 FEAT-030e / FEAT-036 S3 : conversion YUV 4:2:0 -> RVB +
// d\xE9sentrelacement GPU ELA 3 directions (champ gard\xE9 intact, champ oppos\xE9
// reconstruit sur centres de texels exacts sans fuite bilin\xE9aire GL_LINEAR).
// - uDeinterlace == 0 (image progressive, S2) : 1 lecture Y/U/V, 0 calcul en plus.
// - uDeinterlace == 1 (champ haut gard\xE9) / 2 (champ bas gard\xE9) : les lignes de
//   luminance du champ gard\xE9 sont lues sur leur centre exact ; celles de l'autre
//   champ sont reconstruites par ELA 3 directions (verticale + diagonales \xB11 px).
//   FEAT-044 S3 : en 4:2:0 entrelac\xE9, une ligne de couleur sur deux appartient \xE0
//   chaque champ ; seules celles du champ gard\xE9 sont lues, interpol\xE9es \xE0 la
//   hauteur de la ligne affich\xE9e -> aucune couleur de l'autre instant.
// FEAT-045 S1 / S2 \u2014 2e programme, m\xEAme fichier compil\xE9 avec \`#define HISTORY\` : l'image
//   d'avant (uPrev*) dit quelles zones sont fixes. Les m\xEAmes trames sont compar\xE9es entre
//   elles (haute avec haute, basse avec basse) ; si aucune n'a chang\xE9, les deux trames
//   sont affich\xE9es ensemble (tout le d\xE9tail), sinon la zone est reconstruite comme
//   ci-dessus. L'image d'avant ne sert qu'\xE0 d\xE9cider : rien d'elle n'est affich\xE9.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform highp mat3 uColorMatrix; // BT.601 ou BT.709 (plage limit\xE9e -> RVB)
uniform highp vec2 uSourceSize;  // (largeur, hauteur) de la source (ex. 720, 480 ou 720, 576)
uniform int uDeinterlace;        // 0 = aucun, 1 = champ haut, 2 = champ bas

#ifdef HISTORY
uniform sampler2D uPrevY;
uniform sampler2D uPrevU;
uniform sampler2D uPrevV;
uniform sampler2D uMotion;         // yuv_motion.frag et ses mipmaps
// \xC9cart (0 \xE0 1) sous lequel une zone est fixe, et au-dessus duquel elle est mobile ; m\xE9lange progressif entre les deux
const float LUMA_STILL = 3.0 / 255.0;
const float LUMA_MOVED = 8.0 / 255.0;
const float CHROMA_STILL = 2.0 / 255.0;
const float CHROMA_MOVED = 5.0 / 255.0;
// Zone d'environ 32 pixels : part du relief qui a chang\xE9
const float ZONE_LOD = 2.0;
const float ZONE_STILL = 0.45;
const float ZONE_MOVED = 0.75;
#endif

in highp vec2 vTexCoord;
out vec4 fragColor;

vec3 yuvToRgb(highp float y, highp float u, highp float v) {
    highp vec3 yuv = vec3(y - (16.0 / 255.0), u - 0.5, v - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}

// Couleur de la ligne de luminance \`line\`, d'apr\xE8s les seules lignes de couleur de parit\xE9 \`parity\`.
// La ligne de couleur c est \xE0 la hauteur 2c + 0,5 (en lignes de luminance), quel que soit son champ.
highp vec2 fieldChroma(highp float x, int line, int parity) {
    highp float chromaLines = floor(uSourceSize.y * 0.5);
    highp float p = float(parity);
    highp float last = floor((chromaLines - 1.0 - p) * 0.5);
    highp float k = clamp(((float(line) - 0.5) * 0.5 - p) * 0.5, 0.0, last);
    highp float k0 = floor(k);
    highp vec2 a = vec2(x, (2.0 * k0 + p + 0.5) / chromaLines);
    highp vec2 b = vec2(x, (2.0 * min(k0 + 1.0, last) + p + 0.5) / chromaLines);
    highp float w = k - k0;
    return vec2(mix(texture(uTexU, a).r, texture(uTexU, b).r, w), mix(texture(uTexV, a).r, texture(uTexV, b).r, w));
}

#ifdef HISTORY
// Changement de la ligne de luminance \xE0 la hauteur \`py\`, autour de \`x\` : deux paires de pixels voisins (moins de bruit)
float lumaChange(vec2 cur, highp float x, highp float py, highp float dx) {
    vec2 prev = vec2(texture(uPrevY, vec2(x - 0.5 * dx, py)).r, texture(uPrevY, vec2(x + 0.5 * dx, py)).r);
    vec2 d = abs(cur - prev);
    return max(d.x, d.y);
}

// Couleur des deux trames ensemble (rg) et part mobile (b) : les deux lignes de couleur voisines, une par trame
highp vec3 frameChroma(highp float x, highp float py) {
    highp float chromaLines = floor(uSourceSize.y * 0.5);
    highp float k = clamp(py * chromaLines - 0.5, 0.0, chromaLines - 1.0);
    highp float k0 = floor(k);
    highp vec2 a = vec2(x, (k0 + 0.5) / chromaLines);
    highp vec2 b = vec2(x, (min(k0 + 1.0, chromaLines - 1.0) + 0.5) / chromaLines);
    vec4 cur = vec4(texture(uTexU, a).r, texture(uTexV, a).r, texture(uTexU, b).r, texture(uTexV, b).r);
    vec4 prev = vec4(texture(uPrevU, a).r, texture(uPrevV, a).r, texture(uPrevU, b).r, texture(uPrevV, b).r);
    vec4 d = abs(cur - prev);
    return vec3(mix(cur.xy, cur.zw, k - k0), smoothstep(CHROMA_STILL, CHROMA_MOVED, max(max(d.x, d.y), max(d.z, d.w))));
}
#endif

void main() {
    highp float y;
    highp float u;
    highp float v;

    if (uDeinterlace == 0) {
        y = texture(uTexY, vTexCoord).r;
        u = texture(uTexU, vTexCoord).r;
        v = texture(uTexV, vTexCoord).r;
    } else {
#ifdef HISTORY
        vec2 zone = textureLod(uMotion, vTexCoord, ZONE_LOD).rg;
        float zoneMoved = smoothstep(ZONE_STILL, ZONE_MOVED, zone.r / max(zone.g, 0.004));
#endif
        highp float dx = 1.0 / uSourceSize.x;
        highp float dy = 1.0 / uSourceSize.y;
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 1) ? 0 : 1;

        if ((line & 1) == keptParity) {
            // Centre de texel exact du champ gard\xE9 : \xE9vite tout m\xE9lange GL_LINEAR avec l'autre trame
            highp vec2 tcKept = vec2(vTexCoord.x, clamp((float(line) + 0.5) * dy, 0.0, 1.0));
            y = texture(uTexY, tcKept).r;
        } else {
            // Centres exacts des deux lignes voisines appartenant au champ gard\xE9
            highp float yUpPos = clamp((float(line - 1) + 0.5) * dy, 0.0, 1.0);
            highp float yDnPos = clamp((float(line + 1) + 0.5) * dy, 0.0, 1.0);
            highp vec2 tcUp = vec2(vTexCoord.x, yUpPos);
            highp vec2 tcDn = vec2(vTexCoord.x, yDnPos);
            highp vec2 tcUR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), yUpPos);
            highp vec2 tcDL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), yDnPos);
            highp vec2 tcUL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), yUpPos);
            highp vec2 tcDR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), yDnPos);

            float yUp = texture(uTexY, tcUp).r;
            float yDn = texture(uTexY, tcDn).r;
            float yUR = texture(uTexY, tcUR).r;
            float yDL = texture(uTexY, tcDL).r;
            float yUL = texture(uTexY, tcUL).r;
            float yDR = texture(uTexY, tcDR).r;

            // ELA 3 directions : verticale (d0) vs diagonales \xB11 px (d1, d2) avec l\xE9ger biais vertical anti-bruit
            float d0 = abs(yUp - yDn);
            float d1 = abs(yUR - yDL) + 0.02;
            float d2 = abs(yUL - yDR) + 0.02;

            float yEla = 0.5 * (yUp + yDn);
            if (d1 < d0 && d1 <= d2) {
                yEla = 0.5 * (yUR + yDL);
            } else if (d2 < d0 && d2 < d1) {
                yEla = 0.5 * (yUL + yDR);
            }

            y = yEla;
#ifdef HISTORY
            if (zoneMoved < 1.0) {                                       // zone mobile : lectures inutiles
            highp float yPos = (float(line) + 0.5) * dy;
            vec2 mid = vec2(texture(uTexY, vec2(vTexCoord.x - 0.5 * dx, yPos)).r, texture(uTexY, vec2(vTexCoord.x + 0.5 * dx, yPos)).r);
            float change = lumaChange(mid, vTexCoord.x, yPos, dx);
            change = max(change, lumaChange(0.5 * vec2(yUL + yUp, yUp + yUR), vTexCoord.x, yUpPos, dx));
            change = max(change, lumaChange(0.5 * vec2(yDL + yDn, yDn + yDR), vTexCoord.x, yDnPos, dx));
            y = mix(texture(uTexY, vec2(vTexCoord.x, yPos)).r, yEla,
                    max(zoneMoved, smoothstep(LUMA_STILL, LUMA_MOVED, change)));
            }
#endif
        }
#ifdef HISTORY
        highp vec3 both = vec3(0.0, 0.0, 1.0);
        if (zoneMoved < 1.0) both = frameChroma(vTexCoord.x, (float(line) + 0.5) * dy);
        float colorMoved = max(zoneMoved, both.z);
        highp vec2 uv = both.xy;
        if (colorMoved > 0.0) uv = mix(uv, fieldChroma(vTexCoord.x, line, keptParity), colorMoved);
#else
        highp vec2 uv = fieldChroma(vTexCoord.x, line, keptParity);
#endif
        u = uv.x;
        v = uv.y;
    }

    fragColor = vec4(yuvToRgb(y, u, v), 1.0);
}
`;var dt=`#version 300 es
precision mediump float;

// =============================================================================
// anime90s_source.frag \u2014 FEAT-036 S1 : passe SOURCE (720\xD7480) du profil
// \xAB Anime 90s \xBB de LMP Light, optimis\xE9e pour Adreno 530 (ALU en mediump FP16,
// coordonn\xE9es de texture en highp) :
//   1. Deblocking MPEG-2 l\xE9ger align\xE9 sur la grille 8\xD78 de la source
//   2. Debanding spatial stochastique (4 taps sym\xE9triques, pr\xE9serve les traits)
//   3. Nettet\xE9 chrominance 4:2:0 guid\xE9e par la luminance (r\xE9duit le bavage R/B)
//   4. Point noir, gain RVB, gamut SMPTE-C -> sRGB, gamma et saturation
// FEAT-064 \u2014 2e programme, m\xEAme fichier compil\xE9 avec \`#define WIDE\` (images entrelac\xE9es) :
//   contre le gros grain color\xE9, 1 \xE0 3 deviennent un seul lissage large. Un point suit
//   soit le chemin \xAB aplat \xBB (12 voisins), soit le chemin \xAB contour \xBB (nettet\xE9 de la
//   couleur) : 13 lectures par point, contre 17 \xE0 19 pour le programme d'origine.
// FEAT-065 \u2014 3e programme, compil\xE9 avec \`#define VERTICAL\` (disques mous dans le sens vertical) : accentuation
//   verticale de la luminance (4 lectures de plus), born\xE9e aux lignes voisines -> pas de halo.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize;   // (largeur, hauteur) source (ex. 720, 480)
uniform highp vec2 uTexelStep;    // (1/largeur, 1/hauteur)
uniform float uDeblockStrength;   // 0.0 .. 1.0
uniform float uDebandStrength;    // 0.0 .. 1.0
uniform float uChromaSharpen;     // 0.0 .. 1.0
uniform int uUseColor;
uniform vec3 uColorGain;
uniform float uBlackLift;
uniform float uGamma;
uniform float uSaturation;
uniform int uUseGamut;
uniform mat3 uGamutMatrix;        // SMPTE-C -> sRGB

in highp vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float hash12(highp vec2 p) {
    highp vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// 1. Deblocking MPEG-2 l\xE9ger align\xE9 sur la grille 8x8 de la source
vec3 applyDeblock(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    highp vec2 srcPos = uv * uSourceSize;
    highp vec2 mod8 = mod(srcPos, 8.0);
    float nearX = (mod8.x < 1.0) ? -1.0 : ((mod8.x > 7.0) ? 1.0 : 0.0);
    float nearY = (mod8.y < 1.0) ? -1.0 : ((mod8.y > 7.0) ? 1.0 : 0.0);

    vec3 outCol = col;
    float thresh = mix(0.035, 0.095, strength);

    if (nearX != 0.0) {
        vec3 neighbor = texture(uTexture, clamp(uv + vec2(nearX * px.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    if (nearY != 0.0) {
        vec3 neighbor = texture(uTexture, clamp(uv + vec2(0.0, nearY * px.y), vec2(0.0), vec2(1.0))).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    return outCol;
}

// 1b. FEAT-041 S2 \u2014 d\xE9bruitage bilat\xE9ral 3\xD73 (8 taps) sur aplats avec masque Sobel (nettoie le grain 16 mm
//     dans les aplats/peaux/ciels tout en pr\xE9servant les traits d'encre et les fronti\xE8res franches, FP16 \xE0 720\xD7480)
vec3 applyFlatDenoise(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    vec3 nw = texture(uTexture, clamp(uv + vec2(-px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 n  = texture(uTexture, clamp(uv + vec2(  0.0, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 ne = texture(uTexture, clamp(uv + vec2( px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 w  = texture(uTexture, clamp(uv + vec2(-px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 e  = texture(uTexture, clamp(uv + vec2( px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 sw = texture(uTexture, clamp(uv + vec2(-px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 s  = texture(uTexture, clamp(uv + vec2(  0.0,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 se = texture(uTexture, clamp(uv + vec2( px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;

    // Gradient de Sobel 3\xD73 sur luminance : annule le grain al\xE9atoire, reste \xE9lev\xE9 sur les vrais traits d'encre
    float lnw = dot(nw, LUMA), ln = dot(n, LUMA), lne = dot(ne, LUMA);
    float lw  = dot(w,  LUMA),                     le  = dot(e,  LUMA);
    float lsw = dot(sw, LUMA), ls = dot(s, LUMA), lse = dot(se, LUMA);
    float gx = (-lnw - 2.0 * lw - lsw + lne + 2.0 * le + lse) * 0.25;
    float gy = (-lnw - 2.0 * ln - lne + lsw + 2.0 * ls + lse) * 0.25;
    float grad = sqrt(gx * gx + gy * gy);

    float flatMask = 1.0 - smoothstep(0.065, 0.165, grad);
    if (flatMask <= 0.001) return col;

    vec3 dn  = n  - col; float wn  = 1.0 / (1.0 + dot(dn,  dn)  * 85.0);
    vec3 ds  = s  - col; float ws  = 1.0 / (1.0 + dot(ds,  ds)  * 85.0);
    vec3 dw  = w  - col; float ww  = 1.0 / (1.0 + dot(dw,  dw)  * 85.0);
    vec3 de  = e  - col; float we  = 1.0 / (1.0 + dot(de,  de)  * 85.0);
    vec3 dnw = nw - col; float wnw = 0.7 / (1.0 + dot(dnw, dnw) * 85.0);
    vec3 dne = ne - col; float wne = 0.7 / (1.0 + dot(dne, dne) * 85.0);
    vec3 dsw = sw - col; float wsw = 0.7 / (1.0 + dot(dsw, dsw) * 85.0);
    vec3 dse = se - col; float wse = 0.7 / (1.0 + dot(dse, dse) * 85.0);

    float wSum = 1.0 + wn + ws + ww + we + wnw + wne + wsw + wse;
    vec3 bilat = (col + n * wn + s * ws + w * ww + e * we + nw * wnw + ne * wne + sw * wsw + se * wse) / wSum;
    return mix(col, bilat, flatMask * clamp(strength * 1.25, 0.0, 0.90));
}

// 2. Debanding spatial stochastique (4 taps sym\xE9triques : lisse aplats et grain l\xE9ger, pr\xE9serve les traits)
vec3 applySpatialDeband(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    highp vec2 seed = uv * uSourceSize;
    float angle = hash12(seed) * 6.2831853;
    float radius = mix(4.0, 12.0, hash12(seed + 37.1)) * mix(0.6, 1.0, strength);

    highp vec2 dir = vec2(cos(angle), sin(angle)) * radius * px;
    highp vec2 ortho = vec2(-dir.y, dir.x);

    vec3 s0 = texture(uTexture, clamp(uv + dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s1 = texture(uTexture, clamp(uv - dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s2 = texture(uTexture, clamp(uv + ortho, vec2(0.0), vec2(1.0))).rgb;
    vec3 s3 = texture(uTexture, clamp(uv - ortho, vec2(0.0), vec2(1.0))).rgb;

    vec3 avg = 0.25 * (s0 + s1 + s2 + s3);
    vec3 diff = abs(col - avg);
    float maxDiff = max(diff.r, max(diff.g, diff.b));
    float threshold = mix(0.020, 0.055, strength);

    float factor = clamp(1.0 - maxDiff / threshold, 0.0, 1.0);
    return mix(col, avg, factor * strength * 0.85);
}

// 3. Nettet\xE9 chroma 4:2:0 guid\xE9e par la luminance (r\xE9duit le bavage rouge/bleu)
vec3 rgbToYcbcr(vec3 c) {
    float y  =  0.299 * c.r + 0.587 * c.g + 0.114 * c.b;
    float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
    float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
    return vec3(y, cb, cr);
}

vec3 ycbcrToRgb(vec3 ycc) {
    float r = ycc.x + 1.402 * ycc.z;
    float g = ycc.x - 0.344136 * ycc.y - 0.714136 * ycc.z;
    float b = ycc.x + 1.772 * ycc.y;
    return clamp(vec3(r, g, b), 0.0, 1.0);
}

vec3 applyChromaSharpen(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    vec3 yccC = rgbToYcbcr(col);
    vec3 yccN = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(0.0, -px.y), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccS = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(0.0,  px.y), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccW = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(-px.x, 0.0), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccE = rgbToYcbcr(texture(uTexture, clamp(uv + vec2( px.x, 0.0), vec2(0.0), vec2(1.0))).rgb);

    float wN = 1.0 / (0.015 + abs(yccC.x - yccN.x));
    float wS = 1.0 / (0.015 + abs(yccC.x - yccS.x));
    float wW = 1.0 / (0.015 + abs(yccC.x - yccW.x));
    float wE = 1.0 / (0.015 + abs(yccC.x - yccE.x));
    float wSum = wN + wS + wW + wE;

    vec2 guidedChroma = (yccN.yz * wN + yccS.yz * wS + yccW.yz * wW + yccE.yz * wE) / wSum;
    vec2 sharpenedChroma = yccC.yz + (yccC.yz - guidedChroma) * (0.45 * strength);
    float lumaEdge = clamp(
        (abs(yccC.x - yccN.x) + abs(yccC.x - yccS.x) + abs(yccC.x - yccW.x) + abs(yccC.x - yccE.x)) * 2.5,
        0.0, 1.0
    );
    vec2 finalChroma = mix(sharpenedChroma, guidedChroma, lumaEdge * 0.65 * strength);
    return ycbcrToRgb(vec3(yccC.x, finalChroma));
}

#ifdef WIDE
const float LINE = 450.0;          // un voisin \xE9cart\xE9 de \u2248 12/255 en luminance est un trait, pas du grain
const float COLOR = 0.03;          // la couleur compte peu : ce grain est surtout color\xE9
const float CORNER = 1.5;
const float FAR = 3.5;

// 1 pour du grain (\u2248 3/255), presque 0 pour un trait
float alike(vec3 diff) {
    float dl = dot(diff, LUMA);
    float k = min((3.0 * dl * dl + COLOR * dot(diff, diff)) * LINE, 200.0);
    return 1.0 / (1.0 + k * k);
}

vec3 near(highp vec2 offset) { return texture(uTexture, vTexCoord + offset * uTexelStep).rgb; }

vec3 cleanWide(vec3 col) {
    // Diagonales entre quatre pixels, croix \xE0 2 pixels
    vec3 nw = near(vec2(-1.5, -1.5)), ne = near(vec2(1.5, -1.5)), sw = near(vec2(-1.5, 1.5)), se = near(vec2(1.5, 1.5));
    vec3 n = near(vec2(0.0, -2.0)), s = near(vec2(0.0, 2.0)), w = near(vec2(-2.0, 0.0)), e = near(vec2(2.0, 0.0));
    float lnw = dot(nw, LUMA), lne = dot(ne, LUMA), lsw = dot(sw, LUMA), lse = dot(se, LUMA);
    vec2 g = 0.25 * vec2(lne + lse - lnw - lsw + 2.0 * dot(e - w, LUMA), lsw + lse - lnw - lne + 2.0 * dot(s - n, LUMA));
    float flatMask = 1.0 - smoothstep(0.065, 0.165, length(g));

    vec3 clean = col;
    if (flatMask > 0.0) {
        vec4 sum = vec4(col, 1.0);
        sum += vec4(n, 1.0) * alike(n - col) + vec4(s, 1.0) * alike(s - col) + vec4(w, 1.0) * alike(w - col) + vec4(e, 1.0) * alike(e - col);
        sum += CORNER * (vec4(nw, 1.0) * alike(nw - col) + vec4(ne, 1.0) * alike(ne - col) + vec4(sw, 1.0) * alike(sw - col) + vec4(se, 1.0) * alike(se - col));
        vec3 f0 = near(vec2(3.5, 1.5)), f1 = near(vec2(-1.5, 3.5)), f2 = near(vec2(-3.5, -1.5)), f3 = near(vec2(1.5, -3.5));
        sum += FAR * (vec4(f0, 1.0) * alike(f0 - col) + vec4(f1, 1.0) * alike(f1 - col) + vec4(f2, 1.0) * alike(f2 - col) + vec4(f3, 1.0) * alike(f3 - col));
        clean = mix(col, sum.rgb / sum.a, 0.95 * flatMask);
    }
    if (flatMask < 1.0) clean = mix(applyChromaSharpen(vTexCoord, clean, uTexelStep, uChromaSharpen), clean, flatMask);
    return clean;
}
#endif

#ifdef VERTICAL
uniform float uVertical;           // 0.0 .. 1.7

// [clean] : point d\xE9j\xE0 nettoy\xE9. \xC9cart au flou vertical des lignes -2 \xE0 +2 (sauf grain), ajout\xE9 \xE0 la luminance sans sortir
// des valeurs de ces cinq lignes.
vec3 sharpenVertical(float c, vec3 clean) {
    float n1 = dot(texture(uTexture, vTexCoord - vec2(0.0, uTexelStep.y)).rgb, LUMA);
    float s1 = dot(texture(uTexture, vTexCoord + vec2(0.0, uTexelStep.y)).rgb, LUMA);
    float n2 = dot(texture(uTexture, vTexCoord - vec2(0.0, 2.0 * uTexelStep.y)).rgb, LUMA);
    float s2 = dot(texture(uTexture, vTexCoord + vec2(0.0, 2.0 * uTexelStep.y)).rgb, LUMA);
    float d = c - 0.25 * c - 0.1875 * (n1 + s1 + n2 + s2);
    d *= smoothstep(0.006, 0.018, abs(d));
    float l = dot(clean, LUMA);
    float low = min(min(n1, s1), min(n2, s2));
    float high = max(max(n1, s1), max(n2, s2));
    float margin = 0.08 * (high - low) + 0.012;                  // le nettoyage adoucit aussi les lignes voisines
    low = min(l, low + margin);
    high = max(l, high - margin);
    return clamp(clean + clamp(l + uVertical * d, low, high) - l, 0.0, 1.0);
}
#endif

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;
#ifdef VERTICAL
    float raw = dot(col, LUMA);
#endif

#ifdef WIDE
    col = cleanWide(col);
#else
    if (uDeblockStrength > 0.001) {
        col = applyDeblock(vTexCoord, col, uTexelStep, uDeblockStrength);
    }
    if (uDebandStrength > 0.001) {
        col = applyFlatDenoise(vTexCoord, col, uTexelStep, uDebandStrength);
        col = applySpatialDeband(vTexCoord, col, uTexelStep, uDebandStrength);
    }
    if (uChromaSharpen > 0.001) {
        col = applyChromaSharpen(vTexCoord, col, uTexelStep, uChromaSharpen);
    }
#endif

#ifdef VERTICAL
    col = sharpenVertical(raw, col);
#endif

    if (uUseColor != 0) {
        col = clamp((col + uBlackLift) / max(1.0 + uBlackLift, 0.5), 0.0, 1.0);
        col = clamp(col * uColorGain, 0.0, 1.0);
    }

    if (uUseGamut != 0) {
        vec3 lin = pow(max(col, vec3(1e-4)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        col = pow(max(lin, vec3(1e-4)), vec3(1.0 / 2.2));
    }

    if (uUseColor != 0) {
        col = pow(max(col, vec3(1e-4)), vec3(uGamma));
        float luma = dot(col, LUMA);
        col = clamp(mix(vec3(luma), col, uSaturation), 0.0, 1.0);
    }

    fragColor = vec4(col, 1.0);
}
`;var pt=`#version 300 es
precision mediump float;

// =============================================================================
// anime90s_upscale2x.frag \u2014 FEAT-036 S1 (V2 piqu\xE9 des contours + anti-escaliers) :
// passe 2\xD7 (1440\xD7960) du profil \xAB Anime 90s \xBB de LMP Light, optimis\xE9e Adreno 530
// (ALU en mediump FP16, coordonn\xE9es de texture en highp, 15 lectures texture).
//
// Principe :
//   1. Direction r\xE9elle du contour par gradient de Sobel \xE0 l'\xE9chelle du texel
//      source (1.0 / uSourceSize), sortie directe sur les aplats (0 grain).
//   2. Lissage directionnel le long de la tangente (4 taps pond\xE9r\xE9s par
//      coh\xE9rence sym\xE9trique ET d\xE9tection d'extremum local) : \xE9limine les
//      escaliers sur les longs traits inclin\xE9s/courbes tout en pr\xE9servant les
//      pointes, angles vifs et hachures fines.
//   3. Resserrage perpendiculaire ferme (double courbe en S Hermite, born\xE9 \xE0
//      [lMin, lMax] \u2192 0 halo, interpolation vers le voisin normal clair/sombre
//      pour pr\xE9server la saturation) + ancrage l\xE9ger des traits d'encre sombres.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize; // (largeur, hauteur) de la source 1\xD7 (ex. 720, 480)

in highp vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    highp vec2 srcPx = 1.0 / max(uSourceSize, vec2(1.0));
    vec3 mc = texture(uTexture, vTexCoord).rgb;

    // 1. Gradient de Sobel \xE0 l'\xE9chelle source (1 texel) : orientation macroscopique du trait
    float ltl = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float ltc = luma(texture(uTexture, clamp(vTexCoord + vec2(     0.0, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float ltr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lml = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x,      0.0), vec2(0.0), vec2(1.0))).rgb);
    float lmr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x,      0.0), vec2(0.0), vec2(1.0))).rgb);
    float lbl = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lbc = luma(texture(uTexture, clamp(vTexCoord + vec2(     0.0,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lbr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);

    float gx = (-ltl - 2.0 * lml - lbl + ltr + 2.0 * lmr + lbr) * 0.25;
    float gy = (-ltl - 2.0 * ltc - ltr + lbl + 2.0 * lbc + lbr) * 0.25;
    float gradLen = sqrt(gx * gx + gy * gy);

    // Aplats / zones sans contour : sortie directe (0 calcul suppl\xE9mentaire, 0 grain amplifi\xE9)
    if (gradLen < 0.035) {
        fragColor = vec4(mc, 1.0);
        return;
    }

    float lC = luma(mc);
    highp vec2 normal = vec2(gx, gy) / max(gradLen, 1e-4);
    highp vec2 tangent = vec2(-normal.y, normal.x);
    highp vec2 tStep = tangent * srcPx;
    highp vec2 nStep = normal * srcPx;

    // 2. Lissage directionnel le long de la tangente (anti-escaliers, pr\xE9serve pointes/hachures)
    vec3 t1a = texture(uTexture, clamp(vTexCoord + tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t1b = texture(uTexture, clamp(vTexCoord - tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2a = texture(uTexture, clamp(vTexCoord + tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2b = texture(uTexture, clamp(vTexCoord - tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;

    float l1a = luma(t1a), l1b = luma(t1b);
    float l2a = luma(t2a), l2b = luma(t2b);

    // D\xE9tection d'extremum local (pointe, angle vif, hachure fine) : nul sur un trait continu inclin\xE9
    float ext1 = max(0.0, min(l1a, l1b) - lC) + max(0.0, lC - max(l1a, l1b));
    float ext2 = max(0.0, min(l2a, l2b) - lC) + max(0.0, lC - max(l2a, l2b));
    float w1 = exp(-(abs(l1a - l1b) + ext1 * 1.4) * 11.0);
    float w2 = exp(-(abs(l2a - l2b) + ext2 * 1.4) * 11.0) * 0.55;

    vec3 smoothEdge = (mc + (t1a + t1b) * (0.55 * w1) + (t2a + t2b) * (0.45 * w2))
                    / (1.0 + 1.10 * w1 + 0.90 * w2);

    float edgeWeight = smoothstep(0.035, 0.16, gradLen);
    vec3 aa = mix(mc, smoothEdge, edgeWeight * 0.90);

    // 3. Resserrage perpendiculaire ferme (double courbe en S Hermite, couleurs pr\xE9serv\xE9es, 0 halo)
    vec3 n1 = texture(uTexture, clamp(vTexCoord + nStep, vec2(0.0), vec2(1.0))).rgb;
    vec3 n2 = texture(uTexture, clamp(vTexCoord - nStep, vec2(0.0), vec2(1.0))).rgb;
    float lAA = luma(aa);
    float lN1 = luma(n1);
    float lN2 = luma(n2);

    vec3 nDark  = (lN1 < lN2) ? n1 : n2;
    vec3 nLight = (lN1 < lN2) ? n2 : n1;
    float lDark  = min(lN1, lN2);
    float lLight = max(lN1, lN2);

    float lMin = min(lAA, lDark);
    float lMax = max(lAA, lLight);
    float span = lMax - lMin;

    vec3 outCol = aa;
    if (span > 0.05) {
        float t = clamp((lAA - lMin) / span, 0.0, 1.0);
        // Double Hermite dos\xE9e \xE0 65 % : transition franche, 0 d\xE9passement hors [lMin, lMax]
        float s1 = t * t * (3.0 - 2.0 * t);
        float s2 = s1 * s1 * (3.0 - 2.0 * s1);
        float s = mix(s1, s2, 0.65);
        float tSharp = mix(t, s, edgeWeight * 0.95);
        float targetL = lMin + tSharp * span;

        if (targetL < lAA && lAA > lDark + 1e-4) {
            float k = clamp((lAA - targetL) / (lAA - lDark), 0.0, 1.0);
            outCol = mix(aa, nDark, k);
        } else if (targetL > lAA && lLight > lAA + 1e-4) {
            float k = clamp((targetL - lAA) / (lLight - lAA), 0.0, 1.0);
            outCol = mix(aa, nLight, k);
        }
    }

    // 4. Nettet\xE9 des traits d'encre sombres (creux sombre local + c\xF4t\xE9 sombre d'un contour net)
    float lOut = luma(outCol);
    if (lAA < lDark && lAA < 0.55) {
        float trough = clamp(0.5 * (lN1 + lN2) - lAA, 0.0, 0.40);
        float darkFactor = 1.0 - clamp(trough * 1.15 * edgeWeight, 0.0, 0.30);
        outCol = clamp(outCol * darkFactor, 0.0, 1.0);
    } else if (span > 0.14 && lOut < lMin + 0.35 * span && lOut < 0.35) {
        // Ancre l\xE9g\xE8rement le c\xF4t\xE9 sombre du trait d'encre (0 halo blanc)
        outCol = clamp(outCol * (1.0 - 0.14 * edgeWeight), 0.0, 1.0);
    }

    fragColor = vec4(outCol, 1.0);
}
`;var ft=`#version 300 es
precision highp float;

// =============================================================================
// light_screen.frag \u2014 FEAT-029b : passe \xC9CRAN du profil \xAB Anime 90s L\xE9ger \xBB
// L'image d\xE9j\xE0 trait\xE9e par light.frag \xE0 la d\xE9finition du DVD (FBO RGBA8, 720\xD7480 en NTSC) est agrandie \xE0 l'\xE9cran
// par le filtrage bilin\xE9aire mat\xE9riel : UNE SEULE lecture de texture par pixel de l'\xE9cran, rien d'autre (comme
// Puriste). Sans dithering (Tab S3, APK 259 : passe \xE9cran 5,4 ms avec, contre 1,5 ms pour Puriste).
// =============================================================================

uniform sampler2D uTexture;

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(uTexture, vTexCoord).rgb, 1.0);
}
`;var nr=[1.164,1.164,1.164,0,-.392,2.017,1.596,-.813,0],or=[1.164,1.164,1.164,0,-.213,2.112,1.793,-.533,0],ir=0,sr=4,ue=class{gl;canvas;planes;direct;anime=null;screen=null;targets=[];width=0;height=0;bt709=!1;field=0;wanted="puriste";onRefused=()=>{};constructor(e){let t=e.getContext("webgl2",{alpha:!1,antialias:!1,depth:!1,stencil:!1});if(!t)throw new Error("WebGL 2 indisponible dans ce navigateur");this.gl=t,this.canvas=e,this.direct=this.build(mt),t.bindBuffer(t.ARRAY_BUFFER,t.createBuffer()),t.bufferData(t.ARRAY_BUFFER,new Float32Array([-1,-1,0,1,1,-1,1,1,-1,1,0,0,1,1,1,0,-1,-1,0,0,1,-1,1,0,-1,1,0,1,1,1,1,1]),t.STATIC_DRAW);for(let n of[0,1])t.enableVertexAttribArray(n),t.vertexAttribPointer(n,2,t.FLOAT,!1,16,n*8);t.pixelStorei(t.UNPACK_ALIGNMENT,1),this.planes=[0,1,2].map(()=>t.createTexture())}get profile(){return this.wanted}setProfile(e){this.wanted=e,e==="puriste"&&this.release(),this.redraw()}prepare(){let e=this.wanted,t=720*480,n=new ArrayBuffer(t*1.5);new Uint8Array(n).fill(16,0,t).fill(128,t);let o=!1,s=this.onRefused;this.onRefused=a=>{o=!0,s(a)};for(let[a,l]of[["puriste",0],["puriste",1],["anime90s",0],["anime90s",1]])this.wanted=a,this.draw({buffer:n,width:720,height:480,pts:0,duration:0,bt709:!1,field:l});this.onRefused=s,this.setProfile(o?"puriste":e),this.gl.flush()}build(e){let t=this.gl,n=t.createProgram();for(let[s,a]of[[t.VERTEX_SHADER,ut],[t.FRAGMENT_SHADER,e]]){let l=t.createShader(s);if(t.shaderSource(l,a),t.compileShader(l),!t.getShaderParameter(l,t.COMPILE_STATUS))throw new Error(`filtre d'image : ${t.getShaderInfoLog(l)}`);t.attachShader(n,l),t.deleteShader(l)}if(t.linkProgram(n),!t.getProgramParameter(n,t.LINK_STATUS))throw new Error(`filtre d'image : ${t.getProgramInfoLog(n)}`);let o=new Map;return{program:n,at:s=>{let a=o.get(s);return a===void 0&&o.set(s,a=t.getUniformLocation(n,s)),a}}}bind(e,t){this.gl.activeTexture(this.gl.TEXTURE0+e),this.gl.bindTexture(this.gl.TEXTURE_2D,t)}smooth(){let e=this.gl;for(let t of[e.TEXTURE_MIN_FILTER,e.TEXTURE_MAG_FILTER])e.texParameteri(e.TEXTURE_2D,t,e.LINEAR);for(let t of[e.TEXTURE_WRAP_S,e.TEXTURE_WRAP_T])e.texParameteri(e.TEXTURE_2D,t,e.CLAMP_TO_EDGE)}release(){for(let e of this.targets)this.gl.deleteFramebuffer(e.buffer),this.gl.deleteTexture(e.texture);this.targets=[]}ensureTargets(e){let t=this.gl;for(let n of[1,1,2].slice(this.targets.length,e)){let o={texture:t.createTexture(),buffer:t.createFramebuffer(),width:n*this.width,height:n*this.height};if(this.targets.push(o),this.bind(0,o.texture),t.texImage2D(t.TEXTURE_2D,0,t.RGBA8,o.width,o.height,0,t.RGBA,t.UNSIGNED_BYTE,null),this.smooth(),t.bindFramebuffer(t.FRAMEBUFFER,o.buffer),t.framebufferTexture2D(t.FRAMEBUFFER,t.COLOR_ATTACHMENT0,t.TEXTURE_2D,o.texture,0),t.checkFramebufferStatus(t.FRAMEBUFFER)!==t.FRAMEBUFFER_COMPLETE)throw new Error("m\xE9moire d'image refus\xE9e")}}draw(e){let t=this.gl,n=e.width+1>>1,o=e.height+1>>1,s=e.width*e.height,a=new Uint8Array(e.buffer),l=e.width!==this.width||e.height!==this.height;l&&this.release(),[[e.width,e.height,0],[n,o,s],[n,o,s+n*o]].forEach(([m,$,le],K)=>{this.bind(K,this.planes[K]),l&&(t.texImage2D(t.TEXTURE_2D,0,t.R8,m,$,0,t.RED,t.UNSIGNED_BYTE,null),this.smooth()),t.texSubImage2D(t.TEXTURE_2D,0,0,0,m,$,t.RED,t.UNSIGNED_BYTE,a,le)}),this.width=e.width,this.height=e.height,this.bt709=e.bt709,this.field=e.field,this.redraw()}redraw(){if(!this.width)return;if(this.wanted==="anime90s")try{this.anime??={source:this.build(dt),upscale:this.build(pt)},this.ensureTargets(3),this.drawAnime90s(this.anime);return}catch(t){if(this.gl.isContextLost())return;this.wanted="puriste",this.release(),this.onRefused(t.message)}let e=we("puriste",this.width);if(!this.field){this.drawYuv(null,e);return}this.ensureTargets(1),this.drawYuv(this.targets[0],J),this.toScreen(this.targets[0],e)}toScreen(e,t){this.pass(this.screen??=this.build(ft),null,t,(n,o)=>{this.bind(0,e.texture),n.uniform1i(o("uTexture"),0)})}pass(e,t,n,o){let s=this.gl;s.bindFramebuffer(s.FRAMEBUFFER,t?.buffer??null),s.viewport(0,0,t?.width??this.canvas.width,t?.height??this.canvas.height),s.useProgram(e.program),s.uniformMatrix4fv(e.at("uTexMatrix"),!1,n),o(s,e.at),s.drawArrays(s.TRIANGLE_STRIP,t?sr:ir,4)}drawYuv(e,t){this.pass(this.direct,e,t,(n,o)=>{["uTexY","uTexU","uTexV"].forEach((s,a)=>{this.bind(a,this.planes[a]),n.uniform1i(o(s),a)}),n.uniformMatrix3fv(o("uColorMatrix"),!1,this.bt709?or:nr),n.uniform2f(o("uSourceSize"),this.width,this.height),n.uniform1i(o("uDeinterlace"),this.field)})}drawAnime90s(e){let[t,n,o]=this.targets,s=this.width,a=this.height;this.drawYuv(t,J),this.pass(e.source,n,J,(l,m)=>{this.bind(0,t.texture),l.uniform1i(m("uTexture"),0),l.uniform2f(m("uSourceSize"),s,a),l.uniform2f(m("uTexelStep"),1/s,1/a),l.uniform1f(m("uDeblockStrength"),A.DEBLOCK_STRENGTH),l.uniform1f(m("uDebandStrength"),A.DEBAND_STRENGTH),l.uniform1f(m("uChromaSharpen"),A.CHROMA_SHARPEN),l.uniform1i(m("uUseColor"),1),l.uniform3f(m("uColorGain"),1,1,1),l.uniform1f(m("uBlackLift"),A.BLACK_LIFT),l.uniform1f(m("uGamma"),A.GAMMA),l.uniform1f(m("uSaturation"),A.SATURATION),l.uniform1i(m("uUseGamut"),1),l.uniformMatrix3fv(m("uGamutMatrix"),!1,a===576||a===288?rt:tt)}),this.pass(e.upscale,o,J,(l,m)=>{this.bind(0,n.texture),l.uniform1i(m("uTexture"),0),l.uniform2f(m("uSourceSize"),s,a)}),this.toScreen(o,we("anime90s",s))}fit(e,t,n){let o=Math.min(e,t*n),s=o/n,a=devicePixelRatio||1;this.canvas.style.width=`${o}px`,this.canvas.style.height=`${s}px`,this.canvas.width=Math.round(o*a),this.canvas.height=Math.round(s*a),this.redraw()}};var ee=class{trim=0;lag=0;rate;anchor;smooth=null;missing=null;constructor(e,t){this.rate=e,this.anchor={frame:0,sample:t,playing:!1}}set(e){this.anchor=e,e.playing||(this.smooth=null)}get playing(){return this.anchor.playing}raw(e,t){if(!this.anchor.playing)return this.anchor.sample;let n=t.performanceTime>0&&Math.abs(e-t.performanceTime)<1e3,o=n?t.contextTime+(e-t.performanceTime)/1e3:t.currentTime-t.latency;if(n){let s=t.latency-(t.currentTime-o);this.missing=this.missing===null?s:this.missing+(s-this.missing)*.05,o-=Math.max(0,this.missing)}return this.lag=(t.currentTime-o)*1e3+this.trim,Math.max(this.anchor.sample,this.anchor.sample+(o-this.trim/1e3)*this.rate-this.anchor.frame)}position(e,t){let n=this.raw(e,t);if(!this.anchor.playing||n<=this.anchor.sample)return this.smooth=null,n;let o=n-e*this.rate/1e3,s=this.smooth===null?1/0:o-this.smooth;return this.smooth=Math.abs(s)>40*this.rate/1e3?o:this.smooth+s*.05,Math.max(this.anchor.sample,this.smooth+e*this.rate/1e3)}};var te=48e3,Ee=9e4/te,me=class{onStarved=()=>{};onError=()=>{};end=0;complete=!1;log;ctx=null;node=null;pending=[];clock=new ee(te,0);run=0;trim=0;constructor(e){this.log=e}unlock(){if(!this.ctx){let e=navigator.audioSession;if(e)try{e.type="playback"}catch{}let t=this.ctx=new AudioContext({sampleRate:te,latencyHint:"playback"});t.onstatechange=()=>this.log(`son : ${t.state}`),t.audioWorklet.addModule("audio.js?v=dccb6a9").then(()=>{let n=new AudioWorkletNode(t,"lmp-sound",{numberOfInputs:0,outputChannelCount:[2]});n.port.onmessage=o=>{o.data.run===this.run&&(this.clock.set(o.data),o.data.starved&&this.onStarved())},n.onprocessorerror=()=>this.onError("Le son s'est arr\xEAt\xE9 : ferme la page puis rouvre-la."),n.connect(t.destination),this.node=n;for(let o of this.pending.splice(0))this.send(o);this.log(`son : sortie \xE0 ${t.sampleRate} Hz, session ${e?.type??"non r\xE9glable"}`)}).catch(n=>this.onError(`Son indisponible dans ce navigateur : ${n.message}`))}this.ctx.state!=="running"&&this.ctx.resume().catch(()=>{})}get running(){return this.ctx?.state==="running"&&this.node!==null}send(e){if(!this.node){this.pending.push(e);return}this.node.port.postMessage(e,e.type==="block"?e.block.channels.map(t=>t.buffer):[])}reset(e,t){let n=Math.round(t/Ee);this.run=e,this.end=n,this.complete=!1,this.pending=[],this.clock=new ee(te,n),this.clock.trim=this.trim,this.send({type:"reset",run:e,sample:n})}push(e){this.end=Math.max(this.end,e.sample+e.channels[0].length),this.send({type:"block",run:this.run,block:e})}finish(){this.complete=!0,this.send({type:"end",run:this.run})}play(){this.send({type:"play",run:this.run})}pause(){this.send({type:"pause",run:this.run})}sleep(){this.ctx?.state==="running"&&this.ctx.suspend().catch(()=>{})}setTrim(e){this.trim=this.clock.trim=e}get lag(){return this.clock.lag}output(){let e=this.ctx,t=e.getOutputTimestamp?.()??{};return{currentTime:e.currentTime,contextTime:t.contextTime??0,performanceTime:t.performanceTime??0,latency:e.outputLatency||e.baseLatency||0}}position(e){return this.ctx?this.clock.position(e,this.output())*Ee:0}raw(e){return this.ctx?this.clock.raw(e,this.output())*Ee:0}get playing(){return this.clock.playing}ahead(e){return this.complete?1/0:this.end/te-e/9e4}describe(){if(!this.ctx)return"";let e=this.output();return`currentTime ${e.currentTime.toFixed(3)} s, relev\xE9 ${e.performanceTime>0?`${((e.currentTime-e.contextTime-(performance.now()-e.performanceTime)/1e3)*1e3).toFixed(1)} ms derri\xE8re`:"absent"}, outputLatency ${((this.ctx.outputLatency??0)*1e3).toFixed(1)} ms, baseLatency ${((this.ctx.baseLatency??0)*1e3).toFixed(1)} ms, retard retenu ${this.lag.toFixed(1)} ms, r\xE9glage ${this.trim} ms`}};var ht=["fr_vf","jp_broadcast_tv"];var i=r=>document.getElementById(r),g=r=>{try{return JSON.parse(localStorage.getItem(`lmp.${r}`)??"null")}catch{return null}},h=(r,e)=>e===null?localStorage.removeItem(`lmp.${r}`):localStorage.setItem(`lmp.${r}`,JSON.stringify(e)),D=r=>{let e=Math.max(0,Math.floor(r/9e4));return`${Math.floor(e/60)}:${String(e%60).padStart(2,"0")}`},u=at,ar=1.5,lr=3,cr=5,ur=8,mr=1,dr=14,P={fr_vf:"VF",jp_broadcast_tv:"JP TV",dvd:"Japonais (DVD)"},pr=5,pe={small:["Petite",.045],medium:["Moyenne",.058],large:["Grande",.075]},gt=.06,St=matchMedia("(display-mode: standalone)").matches||navigator.standalone===!0,U=g("token"),q=[],S=null,Et=[],T=g("saved"),B=()=>U!==null&&U.expiresAt>Date.now()+3e4;function y(r){i("notice").hidden=!r,i("notice").textContent=r??""}function Ct(){let r=i("client").value.trim()||(g("client")??""),e=Xe(r);if(!e){X(),y(/GOCSPX/i.test(r)?"C'est le code secret du client, pas son ID. Copie la ligne \xAB ID client \xBB, qui finit par .apps.googleusercontent.com.":"Aucun ID client dans ce texte : il commence par des chiffres et finit par .apps.googleusercontent.com.");return}h("client",e);let t=crypto.randomUUID();h("state",t),h("playing",null),u("Google : ouverture de la connexion"),M(),location.assign(Ye(e,new URL(".",location.href).href.split(/[?#]/)[0],t))}function _(){i("home").hidden=!1,i("connect").hidden=B(),i("install").hidden=St,i("forget").hidden=!g("client"),i("client").value=g("client")??"",i("resume").hidden=!B()||!T,T&&(i("resume-button").textContent=`Reprendre l'\xE9pisode ${T.episode.number} \xE0 ${D(T.position)}`),i("isos").hidden=!B()||S!==null,i("disc").hidden=!B()||S===null}function At(r,e,t){let n=document.createElement("button"),o=document.createElement("li");n.textContent=e,n.onclick=t,o.append(n),r.append(o)}function Lt(){let r=i("iso-list"),e=i("filter").value.trim().toLowerCase();r.replaceChildren();let{volumes:t,others:n}=et(q.filter(s=>s.name.toLowerCase().includes(e))),o=i("other-list");for(let{volume:s,file:a}of t){let l=Qe(s),m=t.filter($=>$.volume===s).length>1;At(r,`Vol. ${s} \xB7 \xE9pisodes ${l} \xE0 ${l+Je(s)-1}${m?` \xB7 ${a.name}`:""}`,()=>Mt(a))}o.replaceChildren();for(let s of n){let a=document.createElement("li");a.textContent=s.name,o.append(a)}i("others").hidden=!n.length,i("others-count").textContent=`Pas encore lisibles ici (${n.length})`,q.length&&!t.length&&(r.textContent=e?"Aucun volume ne porte ce nom.":"Aucun volume de Dragon Ball Z reconnu \xE0 son nom.")}function Mt(r){d.unlock(),S=r,i("disc-name").textContent="Lecture du disque\u2026",i("episodes").replaceChildren(),y(null),_(),E({type:"open",file:r})}var Pe=new Worker("worker.js?v=dccb6a9"),E=(r,e=[])=>Pe.postMessage(r,e),kt=r=>E({type:"recycle",buffer:r.buffer},[r.buffer]),re=null;Pe.onerror=r=>{u(`erreur du fil de lecture : ${r.message}`),y("La page n'a pas pu d\xE9marrer sa partie lecture.")};Pe.onmessage=r=>{let e=r.data;if("run"in e&&e.run!==null&&e.run!==W){e.type==="frame"&&kt(e.frame);return}switch(e.type){case"ready":u("d\xE9codeur pr\xEAt");break;case"log":u(e.line);break;case"isos":q=e.files,u(`${q.length} ISO sur Drive`),Lt(),y(q.length?null:"Aucun fichier .iso trouv\xE9 sur ce Drive.");break;case"disc":Et=e.episodes,i("disc-name").textContent=`Dragon Ball Z, Vol. ${e.volume}`,i("episodes").replaceChildren();for(let t of e.episodes)At(i("episodes"),`\xC9pisode ${t.number}${ye(t).map(n=>` \xB7 ${P[n]}`).join("")||" \xB7 aucun son lisible ici"}${De(t).length?` \xB7 ST ${De(t).map(ie).join(" ")}`:""}`,()=>Y(t,0));if(i("disc-note").hidden=!e.episodes.some(t=>t.dvdSubtitles.length),!w)try{w=Gt(),w.prepare(),u("filtres pr\xE9par\xE9s")}catch(t){u(`filtres non pr\xE9par\xE9s : ${t.message}`)}if(re){let t=re,n=e.episodes.find(o=>o.number===t.episode.number);re=null,n&&Y(n,t.position,t.track)}break;case"subtitles":xr(e.episode,e.lang,e.cues);break;case"start":H=e.duration,Dt=e.aspect,u(`d\xE9but du flux : ${e.detail}`),qt();break;case"frame":fe.push(e.decodeMs),c?.push(e.frame);break;case"sound":d.push(e.block);break;case"sound-end":d.finish();break;case"progress":f=e.progress;break;case"end":c&&(c.complete=!0);break;case"error":ve(e.kind,e.message,e.track);break}};function ve(r,e,t){if(u(`ERREUR ${r}${t?`, piste ${P[t]}`:""} : ${e}`),re=null,r==="auth"){U=null,h("token",null),c?(z(),yt(),$t()):(y(`${e}. Reconnecte-toi.`),_());return}let n=r==="network"?`R\xE9seau perdu (${e}).`:e;if(c&&p){z();let o=x.toVideo(c.position),s=p;yt();let a=["R\xE9essayer",()=>Y(s,o,G)],l=t?ye(s).filter(m=>m!==t).map(m=>[`\xC9couter : ${P[m]}`,()=>Y(s,o,m)]):[];I(t&&t!=="dvd"?`${P[t]} : ${n}`:n,...r==="network"?[a,...l]:[...l,a])}else y(n),S=null,_()}var w=null,O=g("profile")==="anime90s"?"anime90s":"puriste",Ie=new Set,c=null,p=null,G="fr_vf",x=new Q(null),d=new me(u);d.setTrim(g("trim")??0);d.onError=r=>ve("content",r);d.onStarved=()=>{c?.state==="playing"&&(c.rebuffers++,c.buffer())};var W=0,H=0,Dt=4/3,f=null,R=!0,C=!1,k=0,be=!1,Ce=null,fe=[],he=[],ne=[],oe=[],Ue=[],Rt=0,xt=0,de=0,ge=1e3/60,_e=0,vt=0,bt=0,Le=0,Me=0,v={shown:0,lost:0,rebuffers:0},Oe="";async function Z(r){try{if(!r){await Ce?.release(),Ce=null;return}Ce=await navigator.wakeLock.request("screen")}catch(e){u(`\xE9cran allum\xE9 non garanti : ${e.message}`)}}var ye=r=>[...ht.filter(e=>r.flacs[e]),...r.dvd!==null?["dvd"]:[]];function fr(r){h("track",r)}function $t(){U=null,h("token",null),I("Ton acc\xE8s Google a expir\xE9.",["Se reconnecter",Ct])}function Y(r,e,t=g("track")??"fr_vf"){d.unlock();let n=ye(r);if(!n.length){X(),y(`\xC9pisode ${r.number} : aucun FLAC sur ton Drive, et le son du DVD n'est pas dans un format que la page sait lire.`);return}let o=n.includes(t)?t:t==="jp_broadcast_tv"&&n.includes("dvd")?"dvd":n[0],s=o==="dvd"?null:r.flacs[o].steps;if(!B()){S&&(T={file:S,episode:r,position:e,track:o},h("saved",T)),i("player").hidden?(U=null,y("Ton acc\xE8s Google a expir\xE9."),_()):$t();return}try{w??=Gt()}catch(a){ve("content",a.message);return}p||(v={shown:0,lost:0,rebuffers:0},Oe="",Ue=[],Rt=0,Ie=new Set([O]),u(`LECTURE \xE9pisode ${r.number} depuis ${D(e)}, piste ${P[o]}${s?`, ${s.length} paliers`:""}, filtre ${F[O]}`),h("playing",{episode:r.number,since:Date.now()})),p=r,G=o,x=new Q(s),i("track").textContent=`Piste : ${P[o]}`,i("title").textContent=`\xC9pisode ${r.number}`,i("home").hidden=!0,i("player").hidden=!1,gr(r),Ft(e),Z(!0)}function Ft(r){_t(),W++,C=!1,R=!0,k=performance.now(),f=null,c?.clear(),c=new ce(x.toSound(r),kt),d.reset(W,x.toSound(r)),_e=performance.now(),Le=Me=0,fe=[],he=[],ne=[],oe=[],I(null),Fe=0,xe=r,j(),b(!0),E({type:"play",run:W,episode:p,track:G,from:r})}function hr(r){if(!c||!p||C)return;let e=x.toVideo(c.position);u(`piste ${P[r]} \xE0 ${D(e)}`),fr(r),Y(p,e,r)}var ae=new Map,ke=0,xe=0,ie=r=>r.toUpperCase(),De=r=>ot.filter(e=>r.subtitles[e]),Pt=()=>p?De(p).filter(r=>ae.get(r)!==null):[],Te=()=>Pt().find(r=>r===g("subtitles"))??null;function gr(r){ke!==r.number&&(ae=new Map,ke=r.number,E({type:"subtitles",episode:r.number,files:r.subtitles})),i("panel").hidden=!0,Ve()}function xr(r,e,t){if(r!==ke||!p)return;let n=Te()===e;ae.set(e,t),!t&&n&&Bt(`Sous-titres ${ie(e)} illisibles.`),Ve(),Ge()==="subtitles"&&ze(),j()}function Ve(){let r=Te();i("subtitles").textContent=`ST : ${r?ie(r):"Aucun"}`}function j(){let r=i("subtitle"),e=Te(),t=e&&!se?it(ae.get(e)??[],xe/90):"";r.textContent!==t&&(r.textContent=t)}function Ne(){let r=i("video").getBoundingClientRect(),e=i("subtitle"),t=r.height,n=i("controls").classList.contains("off")?innerHeight:i("bar").getBoundingClientRect().top;e.style.fontSize=`${t*pe[It()][1]}px`,e.style.width=`${r.width*(1-2*gt)}px`,e.style.bottom=`${innerHeight-Math.min(r.bottom-t*gt,n-6)}px`}var It=()=>{let r=g("subtitle-size");return r&&r in pe?r:"medium"},Ge=()=>i("panel").hidden?null:i("panel").dataset.of;function Re(...r){let e=document.createElement("div");for(let[t,n,o]of r){let s=document.createElement("button");s.textContent=t,s.onclick=o,s.ariaPressed=String(n),n&&(s.className="primary"),e.append(s)}i("panel").append(e)}function $e(r){let e=document.createElement("p");e.textContent=r,i("panel").append(e)}function Ut(r){i("panel").replaceChildren(),i("panel").dataset.of=r,i("panel").hidden=!1}function vr(){let r=ye(p);Ut("track"),Re(...r.map(e=>[P[e],e===G,()=>{i("panel").hidden=!0,e===G?b(!0):hr(e)}])),r.length<2&&$e("Pas d'autre piste pour cet \xE9pisode.")}function ze(){let r=Te(),e=Pt(),t=n=>()=>{h("subtitles",n),u(`sous-titres ${n?ie(n):"aucun"}${n&&!ae.has(n)?" (fichier en cours de lecture)":""}`),i("panel").hidden=!0,Ve(),j(),b(!0)};Ut("subtitles"),e.length?(Re(...e.map(n=>[ie(n),n===r,t(n)]),["Aucun",r===null,t(null)]),Re(...Object.keys(pe).map(n=>[pe[n][0],n===It(),()=>{h("subtitle-size",n),Ne(),ze()}]))):$e("Aucun sous-titre pour cet \xE9pisode."),p?.dvdSubtitles.length&&$e(`Sur le DVD : ${p.dvdSubtitles.join(", ")} (pas encore lisible ici).`)}function _t(){c&&(v.shown+=c.shown,v.lost+=c.lost,v.rebuffers+=c.rebuffers,c.shown=c.lost=c.rebuffers=0)}function z(){!c||!p||!S||(T=c.position>10*9e4&&c.state!=="ended"?{file:S,episode:p,position:Math.round(x.toVideo(c.position)),track:G}:null,h("saved",T))}function yt(){C=!0,d.pause(),E({type:"stop"}),c?.pause(),Z(!1)}function Ot(){p&&(z(),_t(),u(`BILAN \xE9pisode ${p.number} : ${v.shown} images affich\xE9es, ${v.lost} perdues (${Nt(v.lost,v.shown+v.lost)}), ${v.rebuffers} mises en m\xE9moire, filtre ${[...Ie].map(r=>F[r]).join(" puis ")}${Vt(V(Ue))}`),d.pause(),c?.clear(),c=null,p=null)}function X(){Be(),Ot(),E({type:"stop"}),I(null),W++,h("playing",null),Z(!1),M(),i("player").hidden=!0,_()}var Vt=r=>r.max?`, \xE9cart image/son m\xE9d ${r.median.toFixed(1)} p95 ${r.p95.toFixed(1)} max ${r.max.toFixed(0)} ms`:"",Nt=(r,e)=>`${e?(100*r/e).toFixed(2).replace(".",","):"0"} %`;function Gt(){let r=new ue(i("video"));return r.onRefused=e=>{u(`ERREUR filtre Anime 90s refus\xE9 : ${e}`),zt("puriste",!1),(p?Bt:y)("Anime 90s indisponible ici : image en Puriste.")},r.setProfile(O),r}function zt(r,e){O=r,Ie.add(r),e&&h("profile",r),i("profile").textContent=`Filtre : ${F[r]}`,u(`filtre ${F[r]}`),w&&w.profile!==r&&w.setProfile(r)}var Tt;function Bt(r){i("caption").textContent=r,i("caption").hidden=!1,clearTimeout(Tt),Tt=setTimeout(()=>{i("caption").hidden=!0},5e3)}var wt="";function I(r,...e){let t=JSON.stringify([r,e.map(o=>o[0])]),n=i("message");t!==wt&&(wt=t,n.hidden=r===null,n.querySelector("p").textContent=r??"",n.querySelector("div").replaceChildren(...e.map(([o,s],a)=>{let l=document.createElement("button");return l.textContent=o,l.onclick=s,a||(l.className="primary"),l})))}var se;function Be(){clearInterval(se),se=void 0}function br(){R=!1,C=!0,z(),u(`fin de l'\xE9pisode ${p.number}`),Z(!0);let r=Et.find(s=>s.number===p.number+1),e=G;if(!r){X();return}let t=performance.now()+pr*1e3,n=()=>{Be(),u(`encha\xEEnement : \xE9pisode ${r.number}`),Ot(),Y(r,0,e)},o=()=>{let s=Math.ceil((t-performance.now())/1e3);s<=0?n():I(`\xC9pisode ${r.number} dans ${s} s`,["Lire maintenant",n],["Annuler",()=>{u("encha\xEEnement annul\xE9"),X()}])};b(!1),o(),se=setInterval(o,250),j()}function qt(){c&&(w?.fit(innerWidth,innerHeight,Dt),Ne())}addEventListener("resize",qt);function qe(r){c&&!C&&(u(`saut vers ${D(r)}`),Ft(Math.min(Math.max(r,0),Math.max(0,H-9e4))))}function Wt(){c&&!C&&R&&(R=!1,c.pause(),d.pause(),z(),M(),b(!0),Z(!1))}function yr(){if(!(!c||C)){if(d.unlock(),R){Wt();return}R=!0,k=performance.now(),c.buffer(),Z(!0),b(!0)}}var We=0;function b(r){i("controls").classList.toggle("off",!r),r||(i("panel").hidden=!0),We=r&&i("panel").hidden?performance.now()+3500:1/0,c&&Ne(),i("toggle").textContent=R?"Pause":"Lecture"}var Tr=()=>f!==null&&f.activeMs>0&&f.bytes*8/f.activeMs/1e3>=dr,Fe=0;function Ht(r){requestAnimationFrame(Ht),de&&!document.hidden&&ne.push(r-de),de=r;let e=c;if(!e)return;if(e.state==="buffering"&&!C){let s=e.still();s&&(w.draw(s),xe=x.toVideo(s.pts)+s.duration/2,j());let a=e.complete||e.queued>=ur&&f!==null&&(f.complete||f.ahead>=(e.rebuffers?cr:Tr()?ar:lr))&&d.ahead(e.position)>=mr;a&&e.queued&&!d.running?r-k>1500&&I("iOS retient le son.",["Lancer le son",()=>{k=performance.now(),d.unlock()}]):a&&e.queued?(e.start(),d.play(),I(null),k&&(u(`d\xE9marrage en ${Math.round(r-k)} ms \xE0 ${D(x.toVideo(e.position))}`),k=0)):I(e.rebuffers?"Mise en m\xE9moire\u2026":"Chargement\u2026")}let t=performance.now(),n=d.playing?(r+ge-t)*90:0,o=e.tick(d.position(t)+n,ge*45);if(o){let s=performance.now();w.draw(o),he.push(performance.now()-s),xe=x.toVideo(o.pts)+o.duration/2,j(),d.playing&&oe.push((o.pts-d.raw(t)-n)/90)}e.state!=="playing"&&d.playing&&d.pause(),r-xt>250&&(xt=r,E({type:"heard",run:W,sample:Math.round(e.position*48/90)})),e.state==="buffering"&&!C&&!k&&(k=r,u(`mise en m\xE9moire \xE0 ${D(x.toVideo(e.position))}, son ${Math.min(d.ahead(e.position),99).toFixed(1)} s d'avance`)),e.state==="ended"&&R&&br(),r-_e>=1e4&&Sr(r),R&&r>We&&e.state==="playing"&&!be&&b(!1),r-Fe>=250&&(Fe=r,wr(e))}function wr(r){let e=x.toVideo(r.position);i("time").textContent=D(e),i("length").textContent=D(H),!be&&H&&(i("seek").value=String(1e3*e/H));let t=v.lost+r.lost,n=t+v.shown+r.shown;i("stats").textContent=`images perdues ${t} / ${n} (${Nt(t,n)})
en attente     ${r.queued} images, ${(f?.ahead??0).toFixed(1)} s re\xE7ues
coupures       ${v.rebuffers+r.rebuffers}
${Oe}`}function Sr(r){let e=c,t=V(fe),n=V(ne),o=V(he);n.median>4&&(ge=n.median);let s=(f?.bytes??0)-vt,a=(f?.activeMs??0)-bt,l=a>0&&s>0?s*8/a/1e3:0,m=oe.map(Math.abs),$=V(m),le=V(oe).median;Ue.push(...m);let K=ne.filter(jt=>jt>1.5*n.median).length;Oe=`image / son    ${le.toFixed(1)} ms (p95 ${$.p95.toFixed(1)}, max ${$.max.toFixed(0)}), r\xE9glage ${g("trim")??0}
d\xE9codage       ${t.median.toFixed(1)} ms (p95 ${t.p95.toFixed(1)}, max ${t.max.toFixed(0)})
filtre         ${F[O]}, dessin ${o.median.toFixed(1)} ms (p95 ${o.p95.toFixed(1)})
d\xE9bit          ${l.toFixed(0)} Mbit/s, ${f?.retries??0} nouveaux essais
\xE9cran          ${(1e3/(n.median||ge)).toFixed(0)} Hz, ${K} retards, max ${n.max.toFixed(0)} ms
m\xE9moire        ${((f?.memory??0)/1e6).toFixed(0)} Mo`,e.state==="playing"&&u(`10 s \xE0 ${D(x.toVideo(e.position))} : affich\xE9es ${e.shown-Le}, perdues ${e.lost-Me}, d\xE9codage m\xE9d ${t.median.toFixed(2)} p95 ${t.p95.toFixed(2)} max ${t.max.toFixed(1)} ms, filtre ${F[O]}, dessin m\xE9d ${o.median.toFixed(2)} p95 ${o.p95.toFixed(2)} max ${o.max.toFixed(1)} ms, d\xE9bit ${l.toFixed(1)} Mbit/s, avance ${(f?.ahead??0).toFixed(1)} s, \xE9cran m\xE9d ${n.median.toFixed(2)} max ${n.max.toFixed(0)} ms, retards ${K}, m\xE9moire ${((f?.memory??0)/1e6).toFixed(0)} Mo, essais ${f?.retries??0}, images illisibles ${f?.decodeErrors??0}, trames de son illisibles ${f?.soundErrors??0}${Vt($)} sign\xE9 ${le.toFixed(1)}, son ${Math.min(d.ahead(e.position),99).toFixed(1)} s d'avance`),Rt++%6===0&&u(`horloge du son : ${d.describe()}`),_e=r,vt=f?.bytes??0,bt=f?.activeMs??0,Le=e.shown,Me=e.lost,fe=[],he=[],ne=[],oe=[],e.state==="playing"&&z()}i("signin").onclick=Ct;i("filter").oninput=Lt;i("back").onclick=()=>{S=null,y(null),_(),q.length||E({type:"list"})};i("resume-button").onclick=()=>{T&&(d.unlock(),re=T,Mt(T.file))};i("share").onclick=()=>{ct()};i("wipe").onclick=()=>{confirm("Effacer le journal ?")&&lt()};i("forget").onclick=()=>{h("client",null),h("token",null),U=null,S=null,_()};i("quit").onclick=X;i("track").onclick=()=>{Ge()!=="track"&&p&&!C?vr():i("panel").hidden=!0,b(!0)};i("subtitles").onclick=()=>{Ge()!=="subtitles"?ze():i("panel").hidden=!0,b(!0)};i("toggle").onclick=yr;i("minus").onclick=()=>qe(x.toVideo(c?.position??0)-9e5);i("plus").onclick=()=>qe(x.toVideo(c?.position??0)+9e5);i("toggle-stats").onclick=()=>{i("stats").hidden=!i("stats").hidden,b(!0)};function Yt(r){let e=Math.min(400,Math.max(-400,(g("trim")??0)+r));h("trim",e),d.setTrim(e),u(`r\xE9glage du son : ${e} ms`),i("trim").textContent=`${e} ms`,b(!0)}i("profile").onclick=()=>{zt(O==="puriste"?"anime90s":"puriste",!0),b(!0)};i("profile").textContent=`Filtre : ${F[O]}`;i("sooner").onclick=()=>Yt(-10);i("later").onclick=()=>Yt(10);i("trim").textContent=`${g("trim")??0} ms`;i("seek").oninput=()=>{be=!0,We=1/0};i("seek").onchange=()=>{be=!1,qe(Number(i("seek").value)/1e3*H)};i("player").onclick=r=>{r.target.closest("button, input, #bar, #panel")||b(i("controls").classList.contains("off"))};document.addEventListener("visibilitychange",()=>{u(document.hidden?"page en arri\xE8re-plan":"page au premier plan"),document.hidden&&(se&&(Be(),X()),Wt(),d.sleep(),M()),de=0});addEventListener("pagehide",()=>{z(),h("playing",null),M()});i("video").addEventListener("webglcontextlost",()=>{u("ERREUR contexte WebGL perdu"),w=null,ve("content","Safari a retir\xE9 la m\xE9moire de l'image : ferme la page puis rouvre-la.")});addEventListener("error",r=>u(`ERREUR page : ${r.message}`));addEventListener("unhandledrejection",r=>u(`ERREUR page : ${String(r.reason?.message??r.reason)}`));u(`--- page ouverte, version dccb6a9, ${St?"install\xE9e":"dans Safari"}, \xE9cran ${screen.width}x${screen.height} @${devicePixelRatio}, ${navigator.userAgent}`);var Ae=g("playing");Ae&&(u(`RECHARGE pendant l'\xE9pisode ${Ae.episode}, ${Math.round((Date.now()-Ae.since)/6e4)} min apr\xE8s son lancement`),h("playing",null),y("La page a \xE9t\xE9 recharg\xE9e pendant la lecture : c'est not\xE9 dans le journal."));var N=je(location.hash,g("state"),Date.now());N!==null&&(h("state",null),history.replaceState(null,"",location.pathname),typeof N=="string"?(y(N),u(`Google : ${N}`)):(U=N,h("token",N),u(`Google : connect\xE9 pour ${Math.round((N.expiresAt-Date.now())/6e4)} min`)));B()&&(E({type:"token",token:U.value}),E({type:"list"}));_();requestAnimationFrame(Ht);})();
