declare module "*.frag" { const source: string; export default source; }
declare module "*.vert" { const source: string; export default source; }
declare module "*/build/decoder.js" { const create: (o: object) => Promise<unknown>; export default create; }
declare module "*/build/menu.js" { const create: (o: object) => Promise<unknown>; export default create; }
declare const VERSION: string;

// Fil audio (absent des types DOM de TypeScript)
declare const currentFrame: number;
declare class AudioWorkletProcessor { readonly port: MessagePort; }
declare function registerProcessor(name: string, c: new () => AudioWorkletProcessor): void;
